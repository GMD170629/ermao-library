"""Authenticated release downloads and administrator-only server updates."""

from __future__ import annotations

import logging
import re
from itertools import chain
from typing import Annotated

from fastapi import APIRouter, Depends, Path, Request
from fastapi.responses import Response, StreamingResponse
from pydantic import Field
from sqlalchemy.orm import Session

from app.api.deps import require_system_manager, require_user
from app.api.typed_route import TypedContractRoute
from app.contracts.http import HttpContractModel, SuccessEnvelope
from app.contracts.http_errors import (
    BasicBadRequestError,
    BasicConflictError,
    BasicForbiddenError,
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.authorization import can_manage_system
from app.core.config import Settings, get_settings
from app.core.exception_diagnostics import capture_exception, record_exception
from app.db.session import get_db, release_read_transaction
from app.schemas.responses import fail, ok

from ..application.android import AndroidPart, AndroidRelease, AndroidUpdates
from ..application.mobile import IosRelease, MobilePart, MobilePlan, MobileUpdates
from ..application.models import (
    PreparationState,
    ReleaseFeed,
    ReleaseNotes,
    UpdateCheck,
    UpdateError,
)
from ..application.preparation import UpdatePreparation

router = APIRouter(tags=["updates"], route_class=TypedContractRoute)
LOGGER = logging.getLogger(__name__)


class AndroidPackageResponse(StreamingResponse):
    media_type = "application/vnd.android.package-archive"


class MobilePayloadResponse(StreamingResponse):
    media_type = "application/octet-stream"


class RuntimeInfo(HttpContractModel):
    current_version: str
    supported: bool
    install_protocol: int = 0


class PrepareRequest(HttpContractModel):
    version: str = Field(
        pattern=r"^(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})$"
    )


class InstallRequest(PrepareRequest):
    plan_sha256: str | None = None
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")


def use_cases(request: Request) -> UpdatePreparation:
    return request.app.state.update_runtime.use_cases


def update_error(error: UpdateError) -> Response:
    record_exception(
        LOGGER,
        "application_update.request_failed",
        error,
        source="updates",
    )
    response = fail(
        "应用更新请求失败，请查看错误码。 / Application update request failed; see the error code.",
        status_code=409 if error.code == "UPDATE_BUSY" else 400,
        code=error.code,
    )

    return response


@router.get("/updates/releases", response_model=SuccessEnvelope[ReleaseFeed])
def release_feed(
    request: Request,
    response: Response,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Annotated[
    SuccessEnvelope[ReleaseFeed] | Response,
    ErrorResponses(BasicBadRequestError, BasicUnauthorizedError),
]:
    _, error = require_user(db, request, settings)
    if error is not None:
        return error
    release_read_transaction(db)
    try:
        response.headers["Cache-Control"] = "no-store"
        return SuccessEnvelope(data=request.app.state.update_runtime.releases.feed())
    except UpdateError as rejected:
        return update_error(rejected)


@router.get(
    "/updates/releases/{version}/notes", response_model=SuccessEnvelope[ReleaseNotes]
)
def release_notes(
    version: Annotated[
        str, Path(pattern=r"^(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})$")
    ],
    request: Request,
    response: Response,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Annotated[
    SuccessEnvelope[ReleaseNotes] | Response,
    ErrorResponses(BasicBadRequestError, BasicUnauthorizedError),
]:
    _, error = require_user(db, request, settings)
    if error is not None:
        return error
    release_read_transaction(db)
    try:
        response.headers["Cache-Control"] = "no-store"
        return SuccessEnvelope(
            data=request.app.state.update_runtime.releases.notes(version)
        )
    except UpdateError as rejected:
        return update_error(rejected)


def android_updates(request: Request) -> AndroidUpdates:
    return request.app.state.update_runtime.android


_ANDROID_VERSION = r"(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})"


@router.get(
    "/updates/android/{version}", response_model=SuccessEnvelope[AndroidRelease]
)
def android_release(
    version: Annotated[str, Path(pattern=rf"^(latest|{_ANDROID_VERSION})$")],
    request: Request,
    response: Response,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: AndroidUpdates = Depends(android_updates),
) -> Annotated[
    SuccessEnvelope[AndroidRelease] | Response,
    ErrorResponses(BasicBadRequestError, BasicUnauthorizedError),
]:
    user, error = require_user(db, request, settings)
    if error is not None:
        return error
    assert user is not None
    actor = user.id
    release_read_transaction(db)
    try:
        response.headers["Cache-Control"] = "no-store"
        return SuccessEnvelope(data=updates.release(actor, version))
    except UpdateError as rejected:
        return update_error(rejected)


@router.get("/updates/android/{version}/{part}", response_class=AndroidPackageResponse)
def android_download(
    version: Annotated[str, Path(pattern=rf"^{_ANDROID_VERSION}$")],
    part: AndroidPart,
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: AndroidUpdates = Depends(android_updates),
) -> Annotated[Response, ErrorResponses(BasicBadRequestError, BasicUnauthorizedError)]:
    user, error = require_user(db, request, settings)
    if error is not None:
        return error
    assert user is not None
    actor = user.id
    release_read_transaction(db)
    try:
        size, chunks = updates.download(actor, version, part)
        # Resolve proxy and origin errors before committing the HTTP success headers.
        first = next(chunks)
        return AndroidPackageResponse(
            chain((first,), chunks),
            headers={"Cache-Control": "private, no-store", "Content-Length": str(size)},
        )
    except UpdateError as rejected:
        return update_error(rejected)


def mobile_updates(request: Request) -> MobileUpdates:
    return request.app.state.update_runtime.mobile


@router.get("/updates/ios/latest", response_model=SuccessEnvelope[IosRelease])
def ios_release(
    request: Request,
    response: Response,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: MobileUpdates = Depends(mobile_updates),
) -> Annotated[
    SuccessEnvelope[IosRelease] | Response,
    ErrorResponses(BasicBadRequestError, BasicUnauthorizedError),
]:
    user, error = require_user(db, request, settings)
    if error is not None:
        return error
    assert user is not None
    actor = user.id
    release_read_transaction(db)
    try:
        response.headers["Cache-Control"] = "no-store"
        return SuccessEnvelope(data=updates.latest_ios(actor))
    except UpdateError as rejected:
        return update_error(rejected)


_MOBILE_PATH = "/updates/mobile/{version}/{part}/{source}"
MobileVersion = Annotated[str, Path(pattern=rf"^{_ANDROID_VERSION}$")]
MobileSourceDigest = Annotated[str, Path(pattern=r"^(full|[a-f0-9]{64})$")]


@router.get(_MOBILE_PATH + "/plan", response_model=SuccessEnvelope[MobilePlan])
def mobile_plan(
    version: MobileVersion,
    part: MobilePart,
    source: MobileSourceDigest,
    request: Request,
    response: Response,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: MobileUpdates = Depends(mobile_updates),
) -> Annotated[
    SuccessEnvelope[MobilePlan] | Response,
    ErrorResponses(BasicBadRequestError, BasicUnauthorizedError),
]:
    user, error = require_user(db, request, settings)
    if error is not None:
        return error
    assert user is not None
    actor = user.id
    release_read_transaction(db)
    try:
        response.headers["Cache-Control"] = "no-store"
        return SuccessEnvelope(data=updates.prepare(actor, version, part, source).plan)
    except UpdateError as rejected:
        return update_error(rejected)


@router.get(_MOBILE_PATH + "/data/{recipe}", response_class=MobilePayloadResponse)
def mobile_payload(
    version: MobileVersion,
    part: MobilePart,
    source: MobileSourceDigest,
    recipe: Annotated[str, Path(pattern=r"^[a-f0-9]{64}$")],
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: MobileUpdates = Depends(mobile_updates),
) -> Annotated[Response, ErrorResponses(BasicBadRequestError, BasicUnauthorizedError)]:
    user, error = require_user(db, request, settings)
    if error is not None:
        return error
    assert user is not None
    actor = user.id
    release_read_transaction(db)
    try:
        delivery = updates.prepare(actor, version, part, source)
        if delivery.plan.id != recipe:
            raise UpdateError("UPDATE_PLAN_CHANGED")
        total = delivery.plan.download_size
        headers = {
            "Accept-Ranges": "bytes",
            "Cache-Control": "private, no-store",
            "ETag": f'"{recipe}"',
        }
        requested = request.headers.get("range")
        if request.headers.get("if-range", headers["ETag"]) != headers["ETag"]:
            requested = None
        start = 0
        if requested is not None:
            match = re.fullmatch(r"bytes=([0-9]{1,19})-", requested)
            if not match or (start := int(match[1])) >= total:
                return Response(
                    status_code=416, headers={"Content-Range": f"bytes */{total}"}
                )
            headers["Content-Range"] = f"bytes {start}-{total - 1}/{total}"
        headers["Content-Length"] = str(total - start)
        if not total:
            return Response(
                headers=headers, media_type=MobilePayloadResponse.media_type
            )
        chunks = delivery.payload(updates.source, start)
        first = next(chunks)
        return MobilePayloadResponse(
            chain((first,), chunks),
            headers=headers,
            status_code=206 if requested is not None else 200,
        )
    except UpdateError as rejected:
        return update_error(rejected)


@router.get("/updates/check", response_model=SuccessEnvelope[UpdateCheck])
def check_updates(
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: UpdatePreparation = Depends(use_cases),
) -> Annotated[
    SuccessEnvelope[UpdateCheck] | Response,
    ErrorResponses(BasicBadRequestError, BasicUnauthorizedError, BasicForbiddenError),
]:
    actor, error = require_system_manager(db, request, settings)
    if error is not None:
        return error
    allowed = actor is not None and can_manage_system(actor)
    release_read_transaction(db)
    try:
        return ok(updates.check(allowed))
    except UpdateError as rejected:
        capture_exception(rejected)
        return update_error(rejected)


@router.post(
    "/updates/prepare",
    status_code=202,
    response_model=SuccessEnvelope[PreparationState],
)
def prepare_update(
    payload: PrepareRequest,
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: UpdatePreparation = Depends(use_cases),
) -> Annotated[
    SuccessEnvelope[PreparationState] | Response,
    ErrorResponses(
        BasicBadRequestError,
        BasicUnauthorizedError,
        BasicForbiddenError,
        BasicConflictError,
    ),
]:
    actor, error = require_system_manager(db, request, settings)
    if error is not None:
        return error
    # Existing sessions retain SameSite=Lax; this JSON-only mutation also rejects
    # cross-site browser fetches. No GET endpoint can start a preparation.
    if request.headers.get("sec-fetch-site") == "cross-site":
        return fail(
            "禁止跨站请求 / Cross-site request forbidden",
            status_code=403,
            code="CROSS_SITE_REQUEST",
        )
    allowed = actor is not None and can_manage_system(actor)
    release_read_transaction(db)
    try:
        return ok(
            updates.prepare(allowed, payload.version),
            status_code=202,
        )
    except UpdateError as rejected:
        capture_exception(rejected)
        return update_error(rejected)


@router.post(
    "/updates/install",
    status_code=202,
    response_model=SuccessEnvelope[PreparationState],
)
def install_update(
    payload: InstallRequest,
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: UpdatePreparation = Depends(use_cases),
) -> Annotated[
    SuccessEnvelope[PreparationState] | Response,
    ErrorResponses(
        BasicBadRequestError,
        BasicUnauthorizedError,
        BasicForbiddenError,
        BasicConflictError,
    ),
]:
    actor, error = require_system_manager(db, request, settings)
    if error is not None:
        return error
    # Existing sessions retain SameSite=Lax; this JSON-only mutation also rejects
    # cross-site browser fetches. No GET endpoint can start a preparation.
    if request.headers.get("sec-fetch-site") == "cross-site":
        return fail(
            "禁止跨站请求 / Cross-site request forbidden",
            status_code=403,
            code="CROSS_SITE_REQUEST",
        )
    allowed = actor is not None and can_manage_system(actor)
    release_read_transaction(db)
    try:
        return ok(
            updates.install(
                allowed,
                payload.version,
                payload.sha256,
                payload.plan_sha256,
            ),
            status_code=202,
        )
    except UpdateError as rejected:
        capture_exception(rejected)
        return update_error(rejected)


@router.get("/updates/status", response_model=SuccessEnvelope[PreparationState])
def update_status(
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: UpdatePreparation = Depends(use_cases),
) -> Annotated[
    SuccessEnvelope[PreparationState] | Response,
    ErrorResponses(
        BasicBadRequestError,
        BasicUnauthorizedError,
        BasicForbiddenError,
        BasicConflictError,
    ),
]:
    actor, error = require_system_manager(db, request, settings)
    if error is not None:
        return error
    allowed = actor is not None and can_manage_system(actor)
    release_read_transaction(db)
    try:
        return ok(updates.status(allowed))
    except UpdateError as rejected:
        capture_exception(rejected)
        return update_error(rejected)


@router.get("/updates/runtime", response_model=SuccessEnvelope[RuntimeInfo])
def runtime_info(
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    updates: UpdatePreparation = Depends(use_cases),
) -> Annotated[
    SuccessEnvelope[RuntimeInfo] | Response,
    ErrorResponses(BasicUnauthorizedError),
]:
    _, error = require_user(db, request, settings)
    if error is not None:
        return error
    release_read_transaction(db)
    return ok(
        RuntimeInfo(
            current_version=updates.current,
            supported=updates.environment is not None,
            install_protocol=updates.install_protocol
            if updates.environment is not None
            else 0,
        )
    )
