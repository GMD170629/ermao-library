"""Import upload target validation and existing queue integration."""

import hashlib
import os
import stat
from collections import defaultdict
from collections.abc import Callable
from contextlib import AbstractContextManager
from datetime import datetime
from pathlib import Path

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.contracts.automation_upload import (
    UploadActor,
    UploadError,
    UploadOutcome,
    UploadPublication,
    UploadSpec,
    UploadTarget,
)
from app.core.config import Settings
from app.core.exception_diagnostics import capture_exception
from app.infrastructure.file_identity import file_identity
from app.models import (
    Library,
    LibraryBookMetadata,
    LibraryImportTask,
    LibraryReadableResource,
    LibraryResourceAsset,
    LibrarySourceNode,
)
from app.modules.imports.domain.scan_policy import MissingEntryPolicy, ScanScope
from app.modules.imports.infrastructure.readable_resource.task_queue import (
    SqlAlchemyLibraryImportTaskQueue,
)
from app.modules.imports.infrastructure.uploaded_file_publication import (
    AtomicUploadedFilePublisher,
)
from app.modules.imports.public import (
    RequestLibraryScan,
    RequestLibraryScanCommand,
    is_supported_import_filename,
    safe_upload_filename,
)
from app.services.import_preferences import (
    extension_is_allowed,
    load_raw_import_preferences_projection,
    matches_ignore_patterns,
    prepare_import_preferences,
)


class ImportAttachmentUploads:
    def __init__(
        self,
        db: Session,
        settings: Settings,
        open_directory: Callable[[Path, str], AbstractContextManager[int]],
    ) -> None:
        self.db, self.settings, self.directories = db, settings, open_directory
        self.publisher = AtomicUploadedFilePublisher(open_directory=open_directory)

    def target(self, actor: UploadActor, spec: UploadSpec) -> UploadTarget:
        if spec.library_id not in actor.library_ids:
            raise UploadError("RESOURCE_NOT_FOUND")
        library = self.db.scalar(
            select(Library)
            .where(
                Library.id == spec.library_id,
                (Library.enabled.is_(True) & Library.deletion_requested_at.is_(None)),
            )
            .execution_options(populate_existing=True)
        )
        if library is None:
            raise UploadError("RESOURCE_NOT_FOUND")
        parent = ""
        original = None
        if spec.purpose == "replace":
            node = self.db.scalar(
                select(LibrarySourceNode).where(
                    LibrarySourceNode.id == spec.source_node_id,
                    LibrarySourceNode.library_id == library.id,
                    LibrarySourceNode.physical_kind == "REGULAR_FILE",
                )
            )
            if node is None or spec.filename != node.relative_path.rpartition("/")[2]:
                raise UploadError("RESOURCE_NOT_FOUND")
            parent = node.relative_path.rpartition("/")[0]
            with self.directories(Path(library.root_path), parent) as directory:
                observed_source = os.stat(
                    spec.filename, dir_fd=directory, follow_symlinks=False
                )
                original = file_identity(observed_source)
                version = hashlib.sha256(
                    f"{original.size}:{original.mtime_ns}".encode()
                ).hexdigest()
                if (
                    version != spec.expected_source_version
                    or not stat.S_ISREG(original.mode)
                    or original.link_count != 1
                ):
                    raise UploadError("SOURCE_CHANGED")
        elif spec.directory_node_id:
            node = self.db.scalar(
                select(LibrarySourceNode)
                .where(
                    LibrarySourceNode.id == spec.directory_node_id,
                    LibrarySourceNode.library_id == library.id,
                    LibrarySourceNode.physical_kind == "DIRECTORY",
                )
                .execution_options(populate_existing=True)
            )
            if node is None:
                raise UploadError("RESOURCE_NOT_FOUND")
            parent = node.relative_path
        root, library_id = Path(library.root_path), library.id
        preferences = prepare_import_preferences(
            load_raw_import_preferences_projection(self.db)
        )
        if safe_upload_filename(
            spec.filename
        ) != spec.filename or not is_supported_import_filename(spec.filename):
            raise UploadError("UNSUPPORTED_UPLOAD_FILENAME")
        path = root / parent / spec.filename
        if not extension_is_allowed(path, preferences) or matches_ignore_patterns(
            path, preferences.ignore_patterns
        ):
            raise UploadError("UPLOAD_EXCLUDED")
        try:
            with self.directories(root, parent) as descriptor:
                observed = os.fstat(descriptor)
                if not os.access(".", os.W_OK, dir_fd=descriptor):
                    raise UploadError("UPLOAD_TARGET_READ_ONLY")
        except (OSError, ValueError) as error:
            capture_exception(error)
            if isinstance(error, UploadError):
                raise
            raise UploadError("UPLOAD_TARGET_UNAVAILABLE") from error
        return UploadTarget(
            library_id,
            root,
            f"{parent}/{spec.filename}" if parent else spec.filename,
            observed.st_dev,
            observed.st_ino,
            original,
        )

    def prepare(
        self, upload_id: str, spec: UploadSpec, target: UploadTarget, source: Path
    ) -> UploadPublication:
        return self.publisher.prepare_strict(upload_id, target, source, spec.size_bytes)

    def publish(self, publication: UploadPublication) -> None:
        target = publication.target
        library = self.db.get(Library, target.library_id, populate_existing=True)
        if (
            library is None
            or not library.enabled
            or Path(library.root_path) != target.root
        ):
            raise UploadError("UPLOAD_TARGET_CHANGED")
        if target.original is not None:
            node = self.db.scalar(
                select(LibrarySourceNode)
                .where(
                    LibrarySourceNode.library_id == target.library_id,
                    LibrarySourceNode.relative_path == target.relative_path,
                )
                .execution_options(populate_existing=True)
            )
            if node is None:
                raise UploadError("SOURCE_CHANGED")
        self.publisher.publish_strict(publication)

    def discard(
        self,
        upload_id: str,
        target: UploadTarget,
        publication: UploadPublication | None,
    ) -> None:
        try:
            parent = target.relative_path.rpartition("/")[0]
            with self.directories(target.root, parent) as directory:
                info = os.fstat(directory)
                if (info.st_dev, info.st_ino) != (
                    target.parent_device,
                    target.parent_inode,
                ):
                    raise UploadError("UPLOAD_TARGET_CHANGED")
                try:
                    os.unlink(f".upload-{upload_id}.part", dir_fd=directory)
                except FileNotFoundError as _caught_error:
                    # diagnostics-control-flow: staging cleanup is idempotent after publication or earlier cleanup.
                    capture_exception(_caught_error, level="debug")
        except ValueError as error:
            capture_exception(error)
            if isinstance(error, UploadError):
                raise
            raise UploadError("UPLOAD_TARGET_UNAVAILABLE") from error

    def register(
        self, actor: UploadActor, spec: UploadSpec, publication: UploadPublication
    ) -> UploadOutcome:
        target = publication.target
        if target.library_id not in actor.library_ids:
            raise UploadError("RESOURCE_NOT_FOUND")
        parent = target.relative_path.rpartition("/")[0]
        task, _ = RequestLibraryScan.register_in_transaction(
            SqlAlchemyLibraryImportTaskQueue(self.db),
            RequestLibraryScanCommand(
                library_id=target.library_id,
                trigger="UPLOAD",
                scan_scopes=(ScanScope(relative_path=parent, recursive=False),),
            ),
            missing_entry_policy=MissingEntryPolicy.PRESERVE,
        )
        return UploadOutcome("QUEUED", task_id=task.id)

    def progress(
        self, spec: UploadSpec, target: UploadTarget, outcome: UploadOutcome
    ) -> UploadOutcome:
        return published_progress(
            self.db, target.library_id, target.relative_path, outcome.task_id
        )


def published_progress(
    db: Session, library_id: str, relative_path: str, task_id: str | None
) -> UploadOutcome:
    task = (
        db.execute(
            select(LibraryImportTask.state, LibraryImportTask.created_at).where(
                LibraryImportTask.id == task_id
            )
        ).one_or_none()
        if task_id
        else None
    )
    return published_outcomes(
        db,
        library_id,
        {
            relative_path: (
                task_id,
                task.state if task else None,
                task.created_at if task else None,
            )
        },
    )[relative_path]


def published_outcomes(
    db: Session,
    library_id: str,
    scans: dict[str, tuple[str | None, str | None, datetime | None]],
) -> dict[str, UploadOutcome]:
    """Resolve all files in a response together. A scan can spawn later Book tasks."""
    results = {}
    pending_paths = []
    for path, (task_id, state, _) in scans.items():
        if state in ("QUEUED", "RUNNING"):
            results[path] = UploadOutcome(
                "QUEUED" if state == "QUEUED" else "IMPORTING", task_id=task_id
            )
        else:
            pending_paths.append(path)
    if not pending_paths:
        return results
    grouped = defaultdict(list)
    rows = db.execute(
        select(
            LibrarySourceNode.relative_path,
            LibraryReadableResource.id,
            LibraryReadableResource.book_id,
            LibraryReadableResource.import_state,
            LibraryResourceAsset.import_state.label("asset_state"),
            LibraryBookMetadata.metadata_pending,
            LibraryBookMetadata.metadata_state,
        )
        .select_from(LibraryReadableResource)
        .join(
            LibraryResourceAsset,
            LibraryResourceAsset.resource_id == LibraryReadableResource.id,
        )
        .join(
            LibrarySourceNode,
            LibrarySourceNode.id == LibraryResourceAsset.source_node_id,
        )
        .outerjoin(
            LibraryBookMetadata,
            LibraryBookMetadata.book_id == LibraryReadableResource.book_id,
        )
        .where(
            LibrarySourceNode.library_id == library_id,
            LibrarySourceNode.relative_path.in_(pending_paths),
        )
    )
    books = set()
    for row in rows:
        grouped[row.relative_path].append(row)
        books.add(row.book_id)
    active: dict[str, datetime] = (
        {
            book_id: created
            for book_id, created in db.execute(
                select(
                    LibraryImportTask.book_id, func.max(LibraryImportTask.created_at)
                )
                .where(
                    LibraryImportTask.book_id.in_(books),
                    LibraryImportTask.kind == "IMPORT_BOOK",
                    LibraryImportTask.state.in_(("QUEUED", "RUNNING")),
                )
                .group_by(LibraryImportTask.book_id)
            ).all()
            if book_id
        }
        if books
        else {}
    )
    missing = {path.rpartition("/")[0] for path in pending_paths if path not in grouped}
    continuations = (
        set(
            db.scalars(
                select(LibrarySourceNode.relative_path)
                .join(
                    LibraryImportTask,
                    LibrarySourceNode.id == LibraryImportTask.source_node_id,
                )
                .where(
                    LibraryImportTask.library_id == library_id,
                    LibraryImportTask.kind == "CONTINUE_SOURCE",
                    LibraryImportTask.state.in_(("QUEUED", "RUNNING")),
                    LibrarySourceNode.relative_path.in_(missing),
                )
            )
        )
        if missing
        else set()
    )
    for path in pending_paths:
        task_id, state, started = scans[path]
        resources = grouped[path]
        if not resources:
            results[path] = (
                UploadOutcome("IMPORTING", task_id=task_id)
                if path.rpartition("/")[0] in continuations
                else UploadOutcome(
                    "FAILED", task_id=task_id, error_code="UPLOAD_NOT_RECOGNIZED"
                )
            )
            continue
        running = any(
            started and r.book_id in active and active[r.book_id] >= started
            for r in resources
        )
        failed = any(
            "FAILED" in (r.asset_state, r.import_state)
            or (not running and r.metadata_state == "FAILED")
            for r in resources
        )
        complete = not running and all(
            not r.metadata_pending and r.import_state == r.asset_state == "READY"
            for r in resources
        )
        if failed or (not complete and state == "FAILED"):
            results[path] = UploadOutcome(
                "FAILED", task_id=task_id, error_code="UPLOAD_IMPORT_FAILED"
            )
        else:
            results[path] = UploadOutcome(
                "COMPLETED" if complete else "IMPORTING",
                task_id=task_id,
                book_ids=tuple(sorted({r.book_id for r in resources})),
                resource_ids=tuple(sorted({r.id for r in resources})),
            )
    return results
