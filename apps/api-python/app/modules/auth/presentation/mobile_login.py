"""Web approval and phone exchange use separate, independently revocable sessions."""

from __future__ import annotations

import time
from collections.abc import Iterator
from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Header, Request, Response
from pydantic import Field, StrictBool, StringConstraints
from sqlalchemy.orm import Session

from app.api.typed_route import TypedContractRoute
from app.bootstrap.auth import build_mobile_login, verify_fnos_identity
from app.contracts.http import HttpContractModel, MessageError, SuccessEnvelope
from app.contracts.http_errors import (
    BasicConflictError,
    BasicForbiddenError,
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.auth import COOKIE_NAME, hash_token, set_session_cookie
from app.core.config import Settings, get_settings
from app.core.exception_diagnostics import capture_exception
from app.db.session import get_db
from app.modules.auth.application.mobile_login import (
    POLL_INTERVAL_MS,
    FnosIdentity,
    Issued,
    LoginError,
    MobileLogin,
    State,
)

router = APIRouter(route_class=TypedContractRoute)
Token = Annotated[str, StringConstraints(pattern=r"^[A-Za-z0-9_-]{43}$")]
Subject = Annotated[str, StringConstraints(pattern=r"^[0-9a-f]{64}$")]
Required = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1)]
Errors = ErrorResponses(BasicUnauthorizedError, BasicConflictError, BasicForbiddenError)


class PairInvitation(HttpContractModel):
    invitation_id: Token = Field(alias="invitationId")


class PairStart(PairInvitation):
    server: str = Field(alias="serverIdentity")
    expires: int = Field(alias="expiresAt")
    poll: int = Field(alias="pollIntervalMs")
    gateway: str = Field(alias="fnosGateway")


class PairJoin(PairInvitation):
    server: Required = Field(alias="serverIdentity")
    device: Required
    challenge: Token


class PairApplicant(HttpContractModel):
    application_id: Token = Field(alias="applicationId")
    device: str
    code: str


class PairJoined(PairApplicant):
    poll: int = Field(alias="pollIntervalMs")
    remaining_ms: int = Field(alias="remainingMs")


class PairState(HttpContractModel):
    state: State
    applications: list[PairApplicant] | None = Field(
        default=None, exclude_if=lambda value: value is None
    )


class PairDecision(PairInvitation):
    application_id: Token = Field(alias="applicationId")
    approve: StrictBool


class PairExchange(PairInvitation):
    application_id: Token = Field(alias="applicationId")
    verifier: Token


class FnosStatus(HttpContractModel):
    supported: bool
    bound: bool = False
    username: str | None = None
    subject: Subject | None = None


class FnosLogin(HttpContractModel):
    subject: Subject


class FnosBind(FnosLogin):
    user_id: Required = Field(alias="userId")


class FnosUnbind(HttpContractModel):
    binding_id: Token = Field(alias="bindingId")


class FnosLink(FnosUnbind):
    username: str


class FnosLinks(HttpContractModel):
    bindings: list[FnosLink]


class Accepted(HttpContractModel):
    accepted: Literal[True] = True


class SessionReceipt(HttpContractModel):
    user_id: str = Field(alias="userId")


def _login(
    request: Request, db: Annotated[Session, Depends(get_db)]
) -> Iterator[MobileLogin]:
    token = request.cookies.get(COOKIE_NAME)
    try:
        yield build_mobile_login(
            db, hash_token(token) if token else "", time.time_ns() // 1_000_000
        )
    except LoginError as error:
        capture_exception(error, persist=False)
        code = str(error)
        body = MessageError(message=code, code=code)
        if code == "UNAUTHORIZED":
            raise BasicUnauthorizedError(body) from error
        if code in {"ACCOUNT_DISABLED", "FNOS_INVALID_PROOF", "FNOS_IDENTITY_REQUIRED"}:
            raise BasicForbiddenError(body) from error
        raise BasicConflictError(body) from error


Login = Annotated[MobileLogin, Depends(_login)]
Configuration = Annotated[Settings, Depends(get_settings)]
AcceptedResponse = Annotated[SuccessEnvelope[Accepted], Errors]
SessionResponse = Annotated[SuccessEnvelope[SessionReceipt], Errors]


def _identity(
    request: Request, login: Login, settings: Configuration
) -> FnosIdentity | None:
    proofs = request.headers.getlist("x-ermao-fnos")
    if len(proofs) > 1:
        raise LoginError("FNOS_INVALID_PROOF")
    return verify_fnos_identity(
        settings.fnos_identity_dir,
        proofs[0] if proofs else None,
        request.method,
        request.url.path,
        login.session_hash,
        login.now,
    )


def _required_identity(
    identity: Annotated[FnosIdentity | None, Depends(_identity)],
) -> FnosIdentity:
    if not identity:
        raise LoginError("FNOS_IDENTITY_REQUIRED")
    return identity


def _issue(
    issued: Issued, response: Response, settings: Settings
) -> SuccessEnvelope[SessionReceipt]:
    set_session_cookie(response, issued.token, issued.expires, settings)
    return SuccessEnvelope(data=SessionReceipt(userId=issued.user_id))


@router.post("/pair/start")
def start_pair(
    login: Login, settings: Configuration
) -> Annotated[SuccessEnvelope[PairStart], Errors]:
    invite = login.start()
    return SuccessEnvelope(
        data=PairStart(
            invitationId=invite.invitation_id,
            serverIdentity=invite.server,
            expiresAt=invite.expires,
            pollIntervalMs=POLL_INTERVAL_MS,
            fnosGateway=f"/app/{settings.fnos_app_id}",
        )
    )


@router.post("/pair/join")
def join_pair(
    payload: PairJoin, login: Login
) -> Annotated[SuccessEnvelope[PairJoined], Errors]:
    phone = login.join(
        payload.invitation_id, payload.server, payload.device, payload.challenge
    )
    return SuccessEnvelope(
        data=PairJoined(
            applicationId=phone.application_id,
            device=phone.device,
            code=phone.code,
            pollIntervalMs=POLL_INTERVAL_MS,
            remainingMs=phone.remaining_ms,
        )
    )


@router.get("/pair/status")
def pair_status(
    login: Login,
    invitation: Annotated[Token, Header(alias="X-Ermao-Invitation")],
    application: Annotated[Token | None, Header(alias="X-Ermao-Application")] = None,
) -> Annotated[SuccessEnvelope[PairState], Errors]:
    result = login.status(invitation, application)
    phones = (
        None
        if application
        else [
            PairApplicant(
                applicationId=phone.application_id,
                device=phone.device,
                code=phone.code,
            )
            for phone in result.applications
        ]
    )
    return SuccessEnvelope(data=PairState(state=result.state, applications=phones))


@router.post("/pair/approve")
def decide_pair(payload: PairDecision, login: Login) -> AcceptedResponse:
    login.decide(payload.invitation_id, payload.application_id, payload.approve)
    return SuccessEnvelope(data=Accepted())


@router.post("/pair/cancel")
def cancel_pair(
    payload: PairExchange | PairInvitation, login: Login
) -> AcceptedResponse:
    if isinstance(payload, PairExchange):
        login.cancel(payload.invitation_id, payload.application_id, payload.verifier)
    else:
        login.cancel(payload.invitation_id, None, None)
    return SuccessEnvelope(data=Accepted())


@router.post("/pair/exchange")
def exchange_pair(
    payload: PairExchange, login: Login, response: Response, settings: Configuration
) -> SessionResponse:
    return _issue(
        login.exchange(payload.invitation_id, payload.application_id, payload.verifier),
        response,
        settings,
    )


@router.get("/fnos/status")
def fnos_status(
    login: Login, identity: Annotated[FnosIdentity | None, Depends(_identity)]
) -> Annotated[SuccessEnvelope[FnosStatus], Errors]:
    status = (
        FnosStatus(
            supported=True,
            username=identity.username,
            subject=identity.subject,
            bound=login.bound(identity),
        )
        if identity
        else FnosStatus(supported=False)
    )
    return SuccessEnvelope(data=status)


@router.post("/fnos/login")
def fnos_login(
    payload: FnosLogin,
    login: Login,
    identity: Annotated[FnosIdentity, Depends(_required_identity)],
    response: Response,
    settings: Configuration,
) -> SessionResponse:
    return _issue(login.login(identity, payload.subject), response, settings)


@router.post("/fnos/bind")
def bind_fnos(
    payload: FnosBind,
    login: Login,
    identity: Annotated[FnosIdentity, Depends(_required_identity)],
) -> AcceptedResponse:
    login.bind(identity, payload.subject, payload.user_id)
    return SuccessEnvelope(data=Accepted())


@router.get("/fnos/bindings")
def fnos_bindings(login: Login) -> Annotated[SuccessEnvelope[FnosLinks], Errors]:
    return SuccessEnvelope(
        data=FnosLinks(
            bindings=[
                FnosLink(bindingId=binding.id, username=binding.username)
                for binding in login.bindings()
            ]
        )
    )


@router.post("/fnos/unbind")
def unbind_fnos(payload: FnosUnbind, login: Login) -> AcceptedResponse:
    login.unbind(payload.binding_id)
    return SuccessEnvelope(data=Accepted())
