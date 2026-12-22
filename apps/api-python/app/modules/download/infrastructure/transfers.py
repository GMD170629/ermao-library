"""Durable file publication and transfer projections."""

from __future__ import annotations

import json
import logging
from collections.abc import Callable
from pathlib import Path

from sqlalchemy import case, or_, select, update
from sqlalchemy.dialects.sqlite import insert
from sqlalchemy.orm import Session, load_only

from app.bootstrap.imports import (
    continue_library_import,
    published_outcomes,
    save_uploaded_files,
)
from app.contracts.source_relocation import SourceRelocation
from app.core.authorization import (
    authorization_context,
    can_access_library,
    visible_library_ids_statement,
)
from app.core.exception_diagnostics import capture_exception, record_exception
from app.models import DownloadTask as Task
from app.models import Library, LibraryBookMetadata, LibraryImportTask, User
from app.models import TransferFile as File
from app.models import TransferImportLink as Link
from app.models.common import cuid, db_timestamp
from app.modules.download.application.commands import DownloadWriteTransaction
from app.modules.download.application.transfers import (
    DownloadDescriptor,
    FileResult,
    TransferFile,
    TransferPublisher,
    TransferTarget,
    TransferTask,
    transition,
)
from app.modules.imports.public import (
    SavedUploadFile,
    SaveUploadedFilesCommand,
    ScanScope,
    UploadPublicationError,
    UploadSource,
    merge_scan_scopes,
)


def batch_import_status(files: list[FileResult]) -> str | None:
    if not files:
        return None
    if any(f.errorCode or f.importStatus == "FAILED" for f in files):
        return (
            "PARTIAL" if any(f.importStatus == "SUCCEEDED" for f in files) else "FAILED"
        )
    if all(f.importStatus == "SUCCEEDED" and f.bookIds for f in files):
        return "SUCCEEDED"
    if any(f.importStatus == "RUNNING" for f in files):
        return "RUNNING"
    return "QUEUED" if any(f.scanTaskId for f in files) else None


class Interrupted(Exception):
    """A concurrent pause or cancellation owns the task."""


def destination(db: Session, actor: str, target: TransferTarget) -> tuple[Path, Path]:
    user = db.get(User, actor, options=(load_only(User.id, User.status, User.role),))
    root = db.scalar(
        select(Library.root_path).where(
            Library.id == target.library_id, Library.enabled.is_(True)
        )
    )
    if (
        not root
        or not user
        or user.status != "active"
        or not can_access_library(db, user, target.library_id)
    ):
        db.close()
        raise LookupError("LIBRARY_NOT_FOUND")
    db.close()
    base = Path(root).expanduser().resolve()
    path = (base / target.directory).resolve()
    if Path(target.directory).is_absolute() or not path.is_relative_to(base):
        raise ValueError("INVALID_TARGET_DIRECTORY")
    return base, path


def _publication_proof(
    device: int, inode: int, size: int, mtime_ns: int
) -> dict[str, object]:
    return {"device": device, "inode": inode, "size": size, "mtime": mtime_ns}


def proof(path: Path) -> dict[str, object]:
    info = path.stat()
    return _publication_proof(info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns)


def relocate_published_files(db: Session, change: SourceRelocation) -> None:
    """Follow an in-library move in the same transaction as the source index.

    The upload name and grant destination are historical. Only the path used
    to resolve the published file and to rescan it follows its proven identity.
    """
    if (
        change.reimport
        or change.source_library_id != change.destination_library_id
        or not change.file_identities
    ):
        return
    source = change.source_relative_path
    identities = dict(change.file_identities)
    rows = db.execute(
        select(File.id, File.published_path, File.publication_proof)
        .join(Task, File.task_id == Task.id)
        .where(
            Task.library_id == change.source_library_id,
            File.status == "PUBLISHED",
            or_(
                File.published_path == source,
                File.published_path.startswith(source + "/", autoescape=True),
            ),
        )
    )
    updates = []
    for transfer_file_id, path, evidence in rows:
        if not path:
            continue
        identity = identities.get(path)
        if identity is None or evidence != _publication_proof(
            identity.device, identity.inode, identity.size, identity.mtime_ns
        ):
            continue
        updates.append(
            {
                "id": transfer_file_id,
                "published_path": change.destination_relative_path
                + path[len(source) :],
            }
        )
    if updates:
        db.execute(update(File), updates)


def checked_update(db: Session, task_id: str, expected: str, **values: object) -> None:
    if (
        db.scalar(
            update(Task)
            .where(Task.id == task_id, Task.status == expected)
            .values(**values)
            .returning(Task.id)
        )
        is None
    ):
        raise Interrupted()


class Transfers:
    def __init__(
        self,
        db: Session,
        *,
        scan=None,
        publisher: TransferPublisher = save_uploaded_files,
        on_failure: Callable[[UploadPublicationError], None] | None = None,
    ):
        self.on_failure = on_failure
        self.publisher = publisher
        self.scan = scan or continue_library_import
        self.db = db

    def enqueue(
        self,
        actor_id: str,
        target: TransferTarget,
        descriptor: DownloadDescriptor,
        request_id: str | None,
    ) -> str:
        base, path = destination(self.db, actor_id, target)
        task_id = cuid()
        ref = json.dumps(
            {"downloadUrl": descriptor.url, "filename": descriptor.filename}
        )
        save_path = str(path)
        stmt = insert(Task).values(
            id=task_id,
            actor_id=actor_id,
            origin="SOURCE" if descriptor.source_id else "HTTP",
            source_id=descriptor.source_id,
            search_record_id=descriptor.record_id,
            library_id=target.library_id,
            target_directory=path.relative_to(base).as_posix(),
            task_type="http",
            status="queued",
            remote_ref=ref,
            display_name=descriptor.filename or "HTTP",
            save_path=save_path,
            request_id=request_id,
        )
        insert_task = stmt.on_conflict_do_nothing(
            index_elements=[Task.actor_id, Task.request_id]
        ).returning(Task.id)
        prior_query = select(
            Task.id, Task.library_id, Task.save_path, Task.remote_ref
        ).where(Task.actor_id == actor_id, Task.request_id == request_id)
        with DownloadWriteTransaction(self.db):
            created = self.db.scalar(insert_task)
            if created:
                return created
            prior = self.db.execute(prior_query).one()
            if (prior.library_id, prior.save_path, prior.remote_ref) != (
                target.library_id,
                save_path,
                ref,
            ):
                raise ValueError("TRANSFER_REQUEST_CONFLICT")
            return prior.id

    def upload(
        self,
        actor: str,
        library: str,
        root: Path,
        directory: Path,
        sources: tuple[UploadSource, ...],
        *,
        transfer_id: str,
        wifi: bool = False,
    ):
        db = self.db
        db.close()
        base = root.expanduser().resolve()
        tid = transfer_id
        size = (
            sum(s.size_bytes or 0 for s in sources)
            if all(s.size_bytes is not None for s in sources)
            else None
        )
        values = {
            "display_name": sources[0].filename.split("/")[0],
            "status": "publishing",
            "total_bytes": size,
            "transferred_bytes": size or 0,
            "target_directory": directory.relative_to(base).as_posix(),
            "save_path": str(directory),
        }
        ids = tuple(cuid() for _ in sources)
        new_files = [
            File(
                id=i,
                task_id=tid,
                relative_path=s.filename,
                size_bytes=s.size_bytes,
                status="PENDING",
            )
            for i, s in zip(ids, sources, strict=True)
        ]
        new_task = (
            None
            if wifi
            else Task(
                id=tid,
                actor_id=actor,
                library_id=library,
                origin="WEB",
                task_type="upload",
                started_at=db_timestamp(),
                **values,
            )
        )
        with DownloadWriteTransaction(db):
            if new_task is None:
                checked_update(db, tid, "receiving", **values)
            else:
                db.add(new_task)
            db.flush()
            db.add_all(new_files)
        return self.publish(tid, library, base, directory, sources, ids)

    def publish(
        self,
        tid: str,
        library: str,
        base: Path,
        directory: Path,
        sources: tuple[UploadSource, ...],
        ids: tuple[str, ...],
    ):
        db = self.db
        files: list[TransferFile] = []

        def before(index: int, staged: Path, target: Path) -> None:
            evidence = proof(staged)
            relative = target.relative_to(base).as_posix()
            file_update = (
                update(File)
                .where(File.id == ids[index])
                .values(
                    status="PUBLISHING",
                    published_path=relative,
                    publication_proof=evidence,
                )
            )
            timestamp = db_timestamp()
            with DownloadWriteTransaction(db):
                checked_update(db, tid, "publishing", updated_at=timestamp)
                db.execute(file_update)

        def after(index: int, saved: SavedUploadFile) -> None:
            file_update = (
                update(File)
                .where(File.id == ids[index])
                .values(
                    status="PUBLISHED",
                    size_bytes=saved.size_bytes,
                    published_at=db_timestamp(),
                )
            )
            with DownloadWriteTransaction(db):
                db.execute(file_update)
            files.append(
                TransferFile(ids[index], saved.path.relative_to(base).as_posix())
            )

        try:
            saved = self.publisher(
                SaveUploadedFilesCommand(directory, sources, before, after)
            )
        except UploadPublicationError as exc:
            capture_exception(exc, persist=False)
            if self.on_failure:
                self.on_failure(exc)
            file_update = (
                update(File)
                .where(File.task_id == tid, File.status != "PUBLISHED")
                .values(
                    status="FAILED",
                    error_code=getattr(exc, "code", "PUBLICATION_FAILED"),
                )
            )
            task_update = (
                update(Task)
                .where(Task.id == tid)
                .values(
                    status="failed",
                    error_code=getattr(exc, "code", "PUBLICATION_FAILED"),
                    error_message=str(exc),
                    transferred_bytes=sum(f.size_bytes for f in exc.saved_files),
                )
            )
            with DownloadWriteTransaction(db):
                db.execute(file_update)
                db.execute(task_update)
            if files:
                try:
                    self.register(tid, library, tuple(files), partial=True)
                except Exception as secondary:  # noqa: BLE001 - keep original upload failure
                    capture_exception(secondary, persist=False)
                    record_exception(
                        logging.getLogger(__name__),
                        "upload.partial_batch_scan_failed",
                        secondary,
                    )
            raise
        timestamp = db_timestamp()
        byte_count = sum(f.size_bytes for f in saved)
        published_path = str(saved[0].path)
        with DownloadWriteTransaction(db):
            checked_update(
                db,
                tid,
                "publishing",
                status="downloaded",
                progress=100,
                completed_at=timestamp,
                transferred_bytes=byte_count,
                file_path=published_path,
                error_code=None,
                error_message=None,
            )
        try:
            scan_id = self.register(tid, library, tuple(files))
        except Exception as exc:
            # The upload has already been published. Report its ID and allow rescan.
            capture_exception(exc, persist=False)
            if (
                self.db.scalar(select(Task.error_code).where(Task.id == tid))
                != "SCAN_REGISTRATION_FAILED"
            ):
                raise
            self.db.close()
            scan_id = None
        return saved, scan_id

    def register(
        self,
        task_id: str,
        library_id: str,
        files: tuple[TransferFile, ...],
        *,
        partial: bool = False,
    ) -> str:
        if not files:
            raise ValueError("NO_PUBLISHED_FILES")
        request = cuid()
        scopes = merge_scan_scopes(
            (),
            tuple(
                ScanScope(file.relative_path, True)
                if file.directory
                else ScanScope(file.relative_path.rpartition("/")[0])
                for file in files
            ),
        )

        def link(scan: str) -> None:
            self.db.add_all(
                [
                    Link(
                        transfer_file_id=file.id,
                        import_task_id=scan,
                        request_id=request,
                    )
                    for file in files
                ]
            )
            self.db.execute(
                update(Task)
                .where(Task.id == task_id)
                .values(
                    status=case(
                        (Task.status == "downloaded", "importing"), else_=Task.status
                    ),
                    error_code=case(
                        (Task.error_code == "SCAN_REGISTRATION_FAILED", None),
                        else_=Task.error_code,
                    ),
                    error_message=case(
                        (Task.error_code == "SCAN_REGISTRATION_FAILED", None),
                        else_=Task.error_message,
                    ),
                )
            )

        try:
            result = self.scan(
                self.db,
                library_id,
                trigger="UPLOAD",
                scan_scopes=scopes,
                on_registered=link,
            )
        except Exception as exc:
            capture_exception(exc, persist=False)
            if not partial:
                record_exception(
                    logging.getLogger(__name__),
                    "transfer.scan_registration_failed",
                    exc,
                )
            task_update = (
                update(Task)
                .where(Task.id == task_id, Task.error_code.is_(None))
                .values(error_code="SCAN_REGISTRATION_FAILED", error_message=str(exc))
            )
            with DownloadWriteTransaction(self.db):
                self.db.execute(task_update)
            raise
        assert result.task_id
        return result.task_id

    def rescan(self, tid: str, library_id: str) -> str:
        files = tuple(
            TransferFile(r.id, r.published_path)
            for r in self.db.execute(
                select(File.id, File.published_path).where(
                    File.task_id == tid, File.status == "PUBLISHED"
                )
            )
        )
        self.db.close()
        return self.register(tid, library_id, files)

    def book_titles(self, files: list[FileResult]) -> dict[str, str]:
        ids = {
            book
            for file in files
            for book in file.bookIds
            if file.importStatus == "SUCCEEDED"
        }
        if not ids:
            return {}
        return {
            book: title
            for book, title in self.db.execute(
                select(LibraryBookMetadata.book_id, LibraryBookMetadata.title).where(
                    LibraryBookMetadata.book_id.in_(ids)
                )
            )
            if title
        }

    def files(self, task_id: str, library_id: str) -> list[FileResult]:
        return self._results([task_id], library_id)[task_id]

    def _results(
        self, task_ids: list[str], library_id: str
    ) -> dict[str, list[FileResult]]:
        latest = (
            select(Link.import_task_id)
            .where(Link.transfer_file_id == File.id)
            .order_by(Link.created_at.desc(), Link.id.desc())
            .limit(1)
            .correlate(File)
            .scalar_subquery()
        )
        rows = self.db.execute(
            select(
                File.task_id,
                File.size_bytes,
                File.relative_path,
                File.published_path,
                File.status,
                File.error_code,
                LibraryImportTask.id,
                LibraryImportTask.state,
                LibraryImportTask.created_at,
            )
            .outerjoin(LibraryImportTask, LibraryImportTask.id == latest)
            .where(File.task_id.in_(task_ids))
            .order_by(File.created_at, File.id)
        ).all()
        results: dict[str, list[FileResult]] = {tid: [] for tid in task_ids}
        outcomes = published_outcomes(
            self.db,
            library_id,
            {r.published_path: (r.id, r.state, r.created_at) for r in rows if r.id},
        )
        for row in rows:
            path = row.published_path or row.relative_path
            outcome = outcomes.get(path) if row.id else None
            state = (
                {"COMPLETED": "SUCCEEDED", "IMPORTING": "RUNNING"}.get(
                    outcome.status, outcome.status
                )
                if outcome
                else None
            )
            results[row.task_id].append(
                FileResult(
                    path,
                    row.status,
                    row.id,
                    row.state,
                    state,
                    outcome.book_ids if outcome else (),
                    outcome.error_code if outcome else row.error_code,
                    row.relative_path,
                    row.size_bytes,
                )
            )
        return results

    def summaries(
        self,
        actor: str,
        task_id: str | None = None,
        page: int = 1,
        size: int | None = 1,
        *,
        session_id: str | None = None,
        client_prefix: str | None = None,
        details: dict[str, list[FileResult]] | None = None,
        resolve_results: bool = True,
    ) -> list[TransferTask]:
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
            raise LookupError("TRANSFER_NOT_FOUND")
        visible = visible_library_ids_statement(authorization_context(self.db, user))
        query = (
            select(
                Task.id,
                Task.origin,
                Task.display_name.label("displayName"),
                Task.target_directory,
                Library.name.label("library_name"),
                Task.wifi_session_id,
                Task.library_id.label("libraryId"),
                Task.status,
                Task.total_bytes.label("totalBytes"),
                Task.transferred_bytes.label("transferredBytes"),
                Task.error_code.label("errorCode"),
            )
            .join(Library, Library.id == Task.library_id)
            .where(Task.actor_id == actor, Task.library_id.in_(visible))
        )
        if session_id and client_prefix:
            query = query.where(
                Task.wifi_session_id == session_id,
                Task.request_id.startswith(client_prefix),
            )
        if task_id:
            query = query.where(Task.id == task_id)
        rows = (
            self.db.execute(
                query.order_by(Task.created_at.desc(), Task.id.desc())
                .offset((page - 1) * (size or 0))
                .limit(size)
            )
            .mappings()
            .all()
        )
        grouped: dict[str, list[str]] = {}
        for row in rows:
            grouped.setdefault(row.libraryId, []).append(row.id)
        resolved = details if details is not None else {}
        for library, ids in grouped.items():
            if resolve_results:
                resolved.update(self._results(ids, library))
            else:
                resolved.update({tid: [] for tid in ids})
        states = {
            "receiving": "TRANSFERRING",
            "downloading": "TRANSFERRING",
            "downloaded": "PUBLISHED",
            "importing": "PUBLISHED",
            "completed": "PUBLISHED",
        }
        return [
            {
                "id": r.id,
                "origin": r.origin,
                "displayName": r.displayName,
                "targetDirectory": ""
                if r.target_directory == "."
                else r.target_directory or "",
                "libraryName": r.library_name,
                "fileCount": len(resolved[r.id]),
                "sessionId": r.wifi_session_id,
                "importStatus": batch_import_status(resolved[r.id]),
                "libraryId": r.libraryId,
                "totalBytes": r.totalBytes,
                "transferredBytes": r.transferredBytes,
                "errorCode": r.errorCode,
                "transferStatus": states.get(r.status, r.status.upper()),
            }
            for r in rows
        ]

    def one(self, actor: str, tid: str) -> TransferTask:
        rows = self.summaries(actor, tid, resolve_results=False)
        if not rows:
            raise LookupError("TRANSFER_NOT_FOUND")
        return rows[0]

    def change(self, actor: str, tid: str, action: str, storage: Path) -> None:
        row = self.one(actor, tid)
        self.db.close()
        if action == "rescan":
            self.rescan(tid, row["libraryId"])
            return
        valid, status = transition(row, action)
        task_update = (
            update(Task)
            .where(Task.id == tid, Task.status.in_(valid), Task.actor_id == actor)
            .values(status=status, error_code=None, error_message=None)
            .returning(Task.id)
        )
        file_update = (
            update(File)
            .where(File.task_id == tid, File.status != "PUBLISHED")
            .values(status=status.upper(), error_code=None)
        )
        with DownloadWriteTransaction(self.db):
            updated = self.db.scalar(task_update)
            if not updated:
                raise ValueError("INVALID_TRANSFER_STATE")
            self.db.execute(file_update)
        if status == "cancelled" and row["transferStatus"] != "TRANSFERRING":
            (storage / "transfers" / "downloads" / (tid + ".part")).unlink(
                missing_ok=True
            )
