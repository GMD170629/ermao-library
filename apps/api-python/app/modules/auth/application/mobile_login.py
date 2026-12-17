"""Phone pairing and fnOS authorization. Only the approved proof may mint a session."""

from __future__ import annotations

import base64
import hashlib
import secrets
from dataclasses import dataclass
from datetime import datetime
from typing import Literal, Protocol

from app.modules.auth.application.commands import AuthUnitOfWork, AuthWriteTransaction

State = Literal["waiting", "approved", "rejected", "cancelled", "consumed", "expired"]
INVITATION_DURATION_MS = 5 * 60 * 1000
POLL_INTERVAL_MS = 2000


class LoginError(Exception):
    """Machine-readable outcome of a pairing or fnOS request."""


@dataclass(frozen=True)
class Actor:
    user_id: str
    session_id: str


@dataclass(frozen=True)
class Invitation:
    invitation_id: str
    server: str
    expires: int


@dataclass(frozen=True)
class Application:
    application_id: str
    device: str
    code: str


@dataclass(frozen=True)
class JoinedApplication(Application):
    remaining_ms: int


@dataclass(frozen=True)
class PairStatus:
    state: State
    applications: tuple[Application, ...] = ()


@dataclass(frozen=True)
class Issued:
    token: str
    expires: datetime
    session_id: str
    user_id: str


@dataclass(frozen=True)
class FnosIdentity:
    installation: str
    uid: str
    username: str
    nonce: str
    expires: int

    @property
    def subject(self) -> str:
        return hashlib.sha256(f"{self.installation}/{self.uid}".encode()).hexdigest()


@dataclass(frozen=True)
class Binding:
    id: str
    username: str


def challenge_for(verifier: str) -> str:
    return (
        base64.urlsafe_b64encode(hashlib.sha256(verifier.encode("ascii")).digest())
        .decode("ascii")
        .rstrip("=")
    )


class LoginStore(Protocol):
    def actor(self, session_hash: str, now: int) -> Actor | None: ...
    def server_identity(self) -> str: ...
    def open_invitation(
        self, invitation: Invitation, actor: Actor, now: int
    ) -> None: ...
    def join(
        self, invitation: str, server: str, device: str, challenge: str, now: int
    ) -> JoinedApplication: ...
    def status(
        self, invitation: str, owner: Actor | None, application: str | None, now: int
    ) -> PairStatus: ...
    def decide(
        self, invitation: str, application: str, owner: Actor, approve: bool, now: int
    ) -> None: ...
    def cancel_invitation(self, invitation: str, owner: Actor) -> None: ...
    def cancel_application(
        self, invitation: str, application: str, challenge: str
    ) -> None: ...
    def consume(
        self, invitation: str, application: str, challenge: str, now: int
    ) -> str: ...
    def record_delivery(self, invitation: str, session_id: str) -> None: ...
    def issue(self, user_id: str) -> Issued: ...
    def use_proof(self, identity: FnosIdentity, now: int) -> None: ...
    def binding_user(self, identity: FnosIdentity) -> str | None: ...
    def bind(self, identity: FnosIdentity, actor: Actor) -> None: ...
    def bindings(self, actor: Actor) -> tuple[Binding, ...]: ...
    def unbind(self, binding_id: str, actor: Actor) -> None: ...


class MobileLogin:
    def __init__(
        self,
        store: LoginStore,
        transaction: AuthUnitOfWork,
        session_hash: str,
        now: int,
    ):
        self.store = store
        self.transaction = transaction
        self.session_hash = session_hash
        self.now = now

    def owner(self) -> Actor:
        session = (
            self.store.actor(self.session_hash, self.now) if self.session_hash else None
        )
        if not session:
            raise LoginError("UNAUTHORIZED")
        return session

    def start(self) -> Invitation:
        actor = self.owner()
        invitation = Invitation(
            secrets.token_urlsafe(32),
            self.store.server_identity(),
            self.now + INVITATION_DURATION_MS,
        )
        with AuthWriteTransaction(self.transaction):
            self.store.open_invitation(invitation, actor, self.now)
        return invitation

    def join(
        self, invitation: str, server: str, device: str, challenge: str
    ) -> JoinedApplication:
        if self.store.server_identity() != server:
            raise LoginError("PAIR_WRONG_SERVER")
        with AuthWriteTransaction(self.transaction):
            return self.store.join(invitation, server, device, challenge, self.now)

    def status(self, invitation: str, application: str | None) -> PairStatus:
        owner = self.owner() if application is None else None
        return self.store.status(invitation, owner, application, self.now)

    def decide(self, invitation: str, application: str, approve: bool) -> None:
        actor = self.owner()
        with AuthWriteTransaction(self.transaction):
            self.store.decide(invitation, application, actor, approve, self.now)

    def cancel(
        self, invitation: str, application: str | None, verifier: str | None
    ) -> None:
        with AuthWriteTransaction(self.transaction):
            if application is not None and verifier is not None:
                self.store.cancel_application(
                    invitation, application, challenge_for(verifier)
                )
            elif application is None and verifier is None:
                self.store.cancel_invitation(invitation, self.owner())
            else:
                raise LoginError("PAIR_INVALID")

    def exchange(self, invitation: str, application: str, verifier: str) -> Issued:
        with AuthWriteTransaction(self.transaction):
            user_id = self.store.consume(
                invitation, application, challenge_for(verifier), self.now
            )
            issued = self.store.issue(user_id)
            self.store.record_delivery(invitation, issued.session_id)
            return issued

    def bound(self, identity: FnosIdentity) -> bool:
        return self.store.binding_user(identity) is not None

    def bind(self, identity: FnosIdentity, subject: str, user_id: str) -> None:
        if not secrets.compare_digest(identity.subject, subject):
            raise LoginError("FNOS_USER_CHANGED")
        with AuthWriteTransaction(self.transaction):
            self.store.use_proof(identity, self.now)
            actor = self.owner()
            if actor.user_id != user_id:
                raise LoginError("FNOS_USER_CHANGED")
            existing = self.store.binding_user(identity)
            if existing and existing != actor.user_id:
                raise LoginError("FNOS_ALREADY_BOUND")
            if not existing:
                self.store.bind(identity, actor)

    def login(self, identity: FnosIdentity, subject: str) -> Issued:
        if not secrets.compare_digest(identity.subject, subject):
            raise LoginError("FNOS_USER_CHANGED")
        with AuthWriteTransaction(self.transaction):
            self.store.use_proof(identity, self.now)
            user_id = self.store.binding_user(identity)
            if not user_id:
                raise LoginError("FNOS_BINDING_REQUIRED")
            return self.store.issue(user_id)

    def bindings(self) -> tuple[Binding, ...]:
        return self.store.bindings(self.owner())

    def unbind(self, binding_id: str) -> None:
        with AuthWriteTransaction(self.transaction):
            self.store.unbind(binding_id, self.owner())
