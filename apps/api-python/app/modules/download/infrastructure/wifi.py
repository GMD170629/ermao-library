"""Durable WiFi grants and the multipart receive stage of a transfer."""

from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
from secrets import token_urlsafe

from sqlalchemy import select, update
from sqlalchemy.orm import Session, load_only

from app.core.authorization import authorization_context, visible_library_ids_statement
from app.models import DownloadTask, Library, User, WifiSession
from app.models.common import cuid, db_timestamp
from app.modules.download.application.commands import DownloadWriteTransaction
from app.modules.download.application.transfers import TransferSession, TransferTarget
from app.modules.download.infrastructure.transfers import destination


def digest(token: str) -> str:
    return sha256(token.encode()).hexdigest()


@dataclass(frozen=True)
class Receiving:
    id: str
    session: TransferSession
    directory: Path


class WifiGrants:
    def __init__(self, db: Session):
        self.db = db

    def create(self, actor: str, target: TransferTarget, replace: str | None):
        root, path = destination(self.db, actor, target)
        if not path.is_dir():
            raise ValueError("INVALID_TARGET_DIRECTORY")
        token = token_urlsafe(32)
        sid = cuid()
        grant_row = WifiSession(
            id=sid,
            actor_id=actor,
            library_id=target.library_id,
            directory=path.relative_to(root).as_posix(),
            token_hash=digest(token),
        )
        with DownloadWriteTransaction(self.db):
            if replace:
                self._end(actor, replace)
            self.db.add(grant_row)
        return sid, token

    def _end(self, actor: str, sid: str):
        row = self.db.scalar(
            update(WifiSession)
            .where(
                WifiSession.id == sid,
                WifiSession.actor_id == actor,
            )
            .values(ended_at=db_timestamp())
            .returning(WifiSession.id)
        )
        if not row:
            raise LookupError("WIFI_SESSION_NOT_FOUND")

    def end(self, actor: str, sid: str):
        with DownloadWriteTransaction(self.db):
            self._end(actor, sid)

    def open_sessions(self, actor: str):
        user = self.db.get(
            User,
            actor,
            options=(
                load_only(
                    User.id,
                    User.role,
                    User.can_manage_system,
                    User.can_view_manual_imports,
                    User.authz_version,
                ),
            ),
        )
        if not user:
            return []
        visible = visible_library_ids_statement(authorization_context(self.db, user))
        return self.db.execute(
            select(WifiSession.id, Library.name, WifiSession.directory)
            .join(Library, Library.id == WifiSession.library_id)
            .where(
                WifiSession.actor_id == actor,
                WifiSession.ended_at.is_(None),
                WifiSession.library_id.in_(visible),
            )
            .order_by(WifiSession.created_at.desc())
        ).all()

    def owner(self, actor: str, sid: str):
        row = self.db.execute(
            select(
                WifiSession.device,
                WifiSession.last_seen_at,
                WifiSession.ended_at,
                WifiSession.library_id,
                WifiSession.directory,
            ).where(WifiSession.id == sid, WifiSession.actor_id == actor)
        ).one_or_none()
        if not row:
            raise LookupError("WIFI_SESSION_NOT_FOUND")
        destination(self.db, actor, TransferTarget(row.library_id, row.directory))
        return row

    def grant(self, token: str, client: str):
        if not token or not client:
            raise LookupError("WIFI_SESSION_NOT_FOUND")
        row = self.db.execute(
            select(
                WifiSession.id,
                WifiSession.actor_id,
                WifiSession.library_id,
                WifiSession.directory,
                WifiSession.ended_at,
                WifiSession.last_seen_at,
                WifiSession.device,
                Library.name,
            )
            .join(Library, Library.id == WifiSession.library_id)
            .where(WifiSession.token_hash == digest(token))
        ).one_or_none()
        if not row:
            raise LookupError("WIFI_SESSION_NOT_FOUND")
        target = TransferTarget(row.library_id, row.directory)
        root, path = destination(self.db, row.actor_id, target)
        if path.relative_to(root).as_posix() != target.directory:
            raise LookupError("WIFI_SESSION_NOT_FOUND")
        return row, TransferSession(row.id, row.actor_id, target), path

    def visit(self, token: str, client: str, device: str):
        row, session, _ = self.grant(token, client)
        now = db_timestamp()
        if not row.ended_at and (
            not row.last_seen_at
            or row.device != device
            or (now - row.last_seen_at).total_seconds() >= 5
        ):
            statement = (
                update(WifiSession)
                .where(WifiSession.id == row.id, WifiSession.ended_at.is_(None))
                .values(last_seen_at=now, device=device)
            )
            with DownloadWriteTransaction(self.db):
                self.db.execute(statement)
        return row, session

    def receive(
        self, token: str, client: str, size: int | None, name: str
    ) -> Receiving:
        row, session, path = self.grant(token, client)
        tid = cuid()
        statement = (
            update(WifiSession)
            .where(WifiSession.id == row.id, WifiSession.ended_at.is_(None))
            .values(last_seen_at=db_timestamp())
            .returning(WifiSession.id)
        )
        new_task = DownloadTask(
            id=tid,
            actor_id=session.actor_id,
            library_id=row.library_id,
            target_directory=row.directory,
            save_path=str(path),
            origin="WIFI",
            wifi_session_id=row.id,
            request_id=digest(client) + ":" + tid,
            display_name=name,
            task_type="upload",
            status="receiving",
            started_at=db_timestamp(),
            total_bytes=size,
        )
        with DownloadWriteTransaction(self.db):
            # Serialize admission with end/rotation. Admitted requests may finish.
            active = self.db.scalar(statement)
            if not active:
                raise LookupError("WIFI_SESSION_NOT_FOUND")
            self.db.add(new_task)
        return Receiving(tid, session, path)

    def actor(self, received: Receiving) -> User:
        user = self.db.get(
            User,
            received.session.actor_id,
            options=(
                load_only(
                    User.id,
                    User.status,
                    User.role,
                    User.can_manage_system,
                    User.can_view_manual_imports,
                    User.authz_version,
                ),
            ),
        )
        if not user or user.status != "active":
            raise LookupError("WIFI_SESSION_NOT_FOUND")
        return user

    def progress(self, tid: str, count: int) -> None:
        statement = (
            update(DownloadTask)
            .where(DownloadTask.id == tid, DownloadTask.status == "receiving")
            .values(transferred_bytes=count)
        )
        with DownloadWriteTransaction(self.db):
            self.db.execute(statement)

    def failed(self, tid: str) -> None:
        self.db.close()
        statement = (
            update(DownloadTask)
            .where(DownloadTask.id == tid, DownloadTask.status == "receiving")
            .values(status="failed", error_code="UPLOAD_INTERRUPTED")
        )
        with DownloadWriteTransaction(self.db):
            self.db.execute(statement)
