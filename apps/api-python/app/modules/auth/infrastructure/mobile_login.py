"""Transactional SQLite implementation of the mobile authorization port."""

from __future__ import annotations

import secrets
from datetime import UTC, datetime
from typing import cast

from sqlalchemy import delete, exists, select, update
from sqlalchemy.dialects.sqlite import insert
from sqlalchemy.orm import Session
from sqlalchemy.sql.elements import ColumnElement

from app.core.auth import prepare_session, prepare_session_write, write_prepared_session
from app.models.auth import Session as UserSession
from app.models.auth import User
from app.models.mobile_login import FnosBinding, FnosProofUse
from app.models.mobile_login import LoginApplication as Phone
from app.models.mobile_login import LoginInvitation as Invite
from app.modules.auth.application.mobile_login import (
    Actor,
    Application,
    Binding,
    FnosIdentity,
    Invitation,
    Issued,
    JoinedApplication,
    LoginError,
    PairStatus,
    State,
)
from app.modules.mobile.public import SqlAlchemyServerIdentityReader


def _active(now: int) -> ColumnElement[bool]:
    return (UserSession.expires_at > datetime.fromtimestamp(now / 1000, UTC)) & (
        User.status == "active"
    )


def _live_owner(now: int) -> ColumnElement[bool]:
    return exists(
        select(UserSession.id)
        .join(User, User.id == UserSession.user_id)
        .where(UserSession.id == Invite.session_id, _active(now))
    )


class SqlLoginStore:
    def __init__(self, db: Session):
        self.db = db
        self._server: str | None = None

    def actor(self, session_hash: str, now: int) -> Actor | None:
        row = self.db.execute(
            select(UserSession.user_id, UserSession.id)
            .join(User, User.id == UserSession.user_id)
            .where(UserSession.token_hash == session_hash, _active(now))
        ).one_or_none()
        return Actor(row[0], row[1]) if row else None

    def server_identity(self) -> str:
        if self._server:
            return self._server
        server = SqlAlchemyServerIdentityReader(self.db).read_server_identity()
        if not server:
            raise LoginError("SERVER_IDENTITY_UNAVAILABLE")
        self._server = server
        return server

    def open_invitation(self, invitation: Invitation, actor: Actor, now: int) -> None:
        self.db.execute(delete(Invite).where(Invite.expires <= now))
        self.db.execute(
            insert(Invite).values(
                id=invitation.invitation_id,
                session_id=actor.session_id,
                server=invitation.server,
                expires=invitation.expires,
                state="waiting",
            )
        )

    def join(
        self, invitation: str, server: str, device: str, challenge: str, now: int
    ) -> JoinedApplication:
        # A conditional write serializes a join with approval and cancellation.
        expires = self.db.scalar(
            update(Invite)
            .where(
                Invite.id == invitation,
                Invite.expires > now,
                Invite.server == server,
                Invite.state == "waiting",
                _live_owner(now),
            )
            .values(state="waiting")
            .returning(Invite.expires)
            .execution_options(synchronize_session=False)
        )
        if expires is None:
            raise LoginError("PAIR_CLOSED")
        while True:
            app = JoinedApplication(
                secrets.token_urlsafe(32),
                device,
                f"{secrets.randbelow(1_000_000):06d}",
                expires - now,
            )
            result = self.db.scalar(
                insert(Phone)
                .values(
                    id=app.application_id,
                    invitation_id=invitation,
                    challenge=challenge,
                    device=device,
                    code=app.code,
                    state="waiting",
                )
                .on_conflict_do_nothing()
                .returning(Phone.id)
            )
            if result:
                return app
            # An interrupted join may be repeated with the same phone proof.
            previous = self.db.execute(
                select(Phone.id, Phone.device, Phone.code, Phone.state).where(
                    Phone.invitation_id == invitation, Phone.challenge == challenge
                )
            ).one_or_none()
            if previous:
                if previous.state != "waiting":
                    raise LoginError("PAIR_CLOSED")
                return JoinedApplication(
                    previous.id, previous.device, previous.code, expires - now
                )

    def status(
        self, invitation: str, owner: Actor | None, application: str | None, now: int
    ) -> PairStatus:
        if owner is not None:
            item = self.db.execute(
                select(Invite.state, Invite.expires).where(
                    Invite.id == invitation, Invite.session_id == owner.session_id
                )
            ).one_or_none()
            if not item:
                raise LoginError("PAIR_INVALID")
            if item.expires <= now:
                return PairStatus("expired")
            if item.state != "waiting":
                return PairStatus(cast(State, item.state))
            requests = self.db.execute(
                select(Phone.id, Phone.device, Phone.code)
                .where(Phone.invitation_id == invitation, Phone.state == "waiting")
                .order_by(Phone.id)
            )
            return PairStatus("waiting", tuple(Application(*row) for row in requests))
        row = self.db.execute(
            select(Invite.state, Invite.expires, Invite.chosen, Phone.state)
            .join(Phone, Phone.invitation_id == Invite.id)
            .where(Invite.id == invitation, Phone.id == application, _live_owner(now))
        ).one_or_none()
        if not row:
            raise LoginError("PAIR_INVALID")
        state, expires, chosen, phone_state = row
        if expires <= now:
            return PairStatus("expired")
        if phone_state != "waiting":
            return PairStatus(cast(State, phone_state))
        if chosen and chosen != application:
            return PairStatus("rejected")
        return PairStatus(cast(State, state))

    def decide(
        self, invitation: str, application: str, owner: Actor, approve: bool, now: int
    ) -> None:
        pending = (
            Phone.id == application,
            Phone.invitation_id == invitation,
            Phone.state == "waiting",
        )
        source = (
            Invite.id == invitation,
            Invite.session_id == owner.session_id,
            Invite.expires > now,
            Invite.state == "waiting",
            _live_owner(now),
        )
        if approve:
            result = self.db.scalar(
                update(Invite)
                .where(*source, exists(select(Phone.id).where(*pending)))
                .values(state="approved", chosen=application)
                .returning(Invite.id)
            )
        else:
            result = self.db.scalar(
                update(Phone)
                .where(*pending, exists(select(Invite.id).where(*source)))
                .values(state="rejected")
                .returning(Phone.id)
            )
        if not result:
            raise LoginError("PAIR_CLOSED")

    def cancel_invitation(self, invitation: str, owner: Actor) -> None:
        self.db.execute(
            update(Invite)
            .where(
                Invite.id == invitation,
                Invite.session_id == owner.session_id,
                Invite.state.in_(("waiting", "approved")),
            )
            .values(state="cancelled")
        )

    def cancel_application(
        self, invitation: str, application: str, challenge: str
    ) -> None:
        if not self.db.scalar(
            update(Phone)
            .where(
                Phone.id == application,
                Phone.invitation_id == invitation,
                Phone.challenge == challenge,
                Phone.state == "waiting",
            )
            .values(state="cancelled")
            .returning(Phone.id)
        ):
            raise LoginError("PAIR_INVALID")
        # A phone cancelling an exchange after a dropped response revokes only its own issued session.
        issued = self.db.scalar(
            update(Invite)
            .where(
                Invite.id == invitation,
                Invite.chosen == application,
                Invite.state.in_(("approved", "consumed")),
            )
            .values(state="cancelled")
            .returning(Invite.issued)
        )
        if issued:
            self.db.execute(delete(UserSession).where(UserSession.id == issued))

    def consume(
        self, invitation: str, application: str, challenge: str, now: int
    ) -> str:
        result = self.db.scalar(
            update(Invite)
            .where(
                Invite.id == invitation,
                Invite.expires > now,
                Invite.state == "approved",
                Invite.chosen == application,
                Invite.server == self.server_identity(),
                exists(
                    select(Phone.id).where(
                        Phone.invitation_id == invitation,
                        Phone.id == application,
                        Phone.challenge == challenge,
                        Phone.state == "waiting",
                    )
                ),
                _live_owner(now),
            )
            .values(state="consumed")
            # No invitations are loaded into this session. ORM synchronization
            # can prepend the invitation ID to the scalar RETURNING result.
            .returning(Invite.session_id)
            .execution_options(synchronize_session=False)
        )
        if not result:
            raise LoginError("PAIR_CLOSED")
        return self.db.scalars(
            select(UserSession.user_id).where(UserSession.id == result)
        ).one()

    def record_delivery(self, invitation: str, session_id: str) -> None:
        self.db.execute(
            update(Invite).where(Invite.id == invitation).values(issued=session_id)
        )

    def issue(self, user_id: str) -> Issued:
        if self.db.scalar(select(User.status).where(User.id == user_id)) != "active":
            raise LoginError("ACCOUNT_DISABLED")
        session, token = prepare_session(user_id)
        write_prepared_session(
            self.db, prepare_session_write(session, current_time=session.created_at)
        )
        return Issued(token, session.expires_at, session.id, user_id)

    def use_proof(self, identity: FnosIdentity, now: int) -> None:
        self.db.execute(delete(FnosProofUse).where(FnosProofUse.expires <= now))
        if identity.expires <= now or not self.db.scalar(
            insert(FnosProofUse)
            .values(nonce=identity.nonce, expires=identity.expires)
            .on_conflict_do_nothing()
            .returning(FnosProofUse.nonce)
        ):
            raise LoginError("FNOS_INVALID_PROOF")

    def binding_user(self, identity: FnosIdentity) -> str | None:
        return self.db.scalar(
            select(FnosBinding.user_id).where(
                FnosBinding.server == self.server_identity(),
                FnosBinding.installation == identity.installation,
                FnosBinding.uid == identity.uid,
            )
        )

    def bind(self, identity: FnosIdentity, actor: Actor) -> None:
        self.db.execute(
            insert(FnosBinding).values(
                id=secrets.token_urlsafe(32),
                server=self.server_identity(),
                installation=identity.installation,
                uid=identity.uid,
                username=identity.username,
                user_id=actor.user_id,
            )
        )

    def bindings(self, actor: Actor) -> tuple[Binding, ...]:
        rows = self.db.execute(
            select(FnosBinding.id, FnosBinding.username).where(
                FnosBinding.user_id == actor.user_id
            )
        )
        return tuple(Binding(*row) for row in rows)

    def unbind(self, binding_id: str, actor: Actor) -> None:
        self.db.execute(
            delete(FnosBinding).where(
                FnosBinding.user_id == actor.user_id, FnosBinding.id == binding_id
            )
        )
