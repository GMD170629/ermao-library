"""Single-consumer LibraryImportTask queue for ADR 0018 ContinueImport."""

from __future__ import annotations

import logging
from collections.abc import Sequence
from datetime import UTC, datetime
from functools import cache
from typing import cast

from sqlalchemy import (
    ColumnElement,
    Row,
    Select,
    bindparam,
    delete,
    exists,
    or_,
    select,
    update,
)
from sqlalchemy.orm import Session, load_only
from sqlalchemy.sql.dml import ReturningUpdate

from app.contracts.library_file_activity import LibraryFileActivityBusy
from app.contracts.source_relocation import SourceRelocation
from app.core.exception_diagnostics import record_exception
from app.core.library_lifecycle import (
    active_library,
    library_is_active,
    lock_active_library,
)
from app.core.time import TimestampMilliseconds
from app.infrastructure.file_operation_conflicts import file_operation_blocks_library
from app.models import (
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryResourceAsset,
    LibrarySourceNode,
)
from app.models.common import import_row_id
from app.modules.imports.application.readable_resource.book_work import (
    BookWork,
    decode_book_work,
    encode_book_work,
)
from app.modules.imports.application.readable_resource.ports import (
    WORKER_INTERRUPTED,
    BookImportTaskQueuePort,
    BookImportTaskRecord,
    ImportTaskKind,
    ImportTaskState,
    LibraryImportTaskQueuePort,
    LibraryImportTaskRecord,
    MissingEntryPolicy,
)
from app.modules.imports.domain.scan_policy import (
    ScanScope,
    decode_scan_scopes,
    encode_scan_scopes,
    merge_scan_scopes,
    path_contains,
    scope_covers_path,
)
from app.modules.imports.infrastructure.readable_resource.book_completion import (
    BookImportCompletion,
)
from app.modules.imports.infrastructure.readable_resource.scan_gating import (
    clear_scan_gaps,
    record_scan_gaps,
)
from app.modules.imports.infrastructure.readable_resource_import_schema import (
    LibraryImportScanGap,
    LibraryImportTask,
)
from app.modules.library.public import AssetRole


class ImportTaskInterrupted(RuntimeError):
    """Startup observed a task still running from the previous worker lifetime."""


@cache
def _claimable_library() -> ColumnElement[bool]:
    # Reuse the SQL expression, never a lease timestamp or a query result.
    # Both queue selection and the conditional UPDATE check current conflicts.
    now = bindparam(
        "lease_check_at",
        callable_=lambda: datetime.now(UTC),
        type_=TimestampMilliseconds(),
    )
    library_id = LibraryImportTask.library_id
    return active_library(library_id.expression) & ~file_operation_blocks_library(
        library_id, now
    )


@cache
def _next_queued() -> Select[tuple[LibraryImportTask]]:
    task = LibraryImportTask
    return (
        select(task)
        .options(
            load_only(
                task.id,
                task.kind,
                task.library_id,
                task.state,
                task.resource_id,
                task.source_node_id,
                task.role,
                task.error_summary,
                task.missing_entry_policy,
                task.scan_scopes,
            )
        )
        .where(
            task.kind.in_(("SCAN_LIBRARY", "CONTINUE_SOURCE", "IMPORT_BOOK")),
            task.state == "QUEUED",
            task.superseded_by_task_id.is_(None),
            _claimable_library(),
        )
        .order_by(task.created_at, task.id)
        .limit(1)
        .execution_options(populate_existing=True)
    )


# Keep the primary key first and label projected expressions. Otherwise the
# ORM may reorder supplemental RETURNING columns by table position and then
# read them in request order after an interrupted first execution.
_BOOK_FIELDS = (
    LibraryImportTask.id,
    *(
        field.label(field.key)
        for field in (
            LibraryImportTask.book_id,
            LibraryImportTask.library_id,
            LibraryImportTask.source_node_id,
            LibraryImportTask.state,
            LibraryImportTask.phase,
            LibraryImportTask.request_version,
            LibraryImportTask.execution_version,
            LibraryImportTask.book_work,
            LibraryImportTask.resource_cursor,
            LibraryImportTask.directory_resource_id,
            LibraryImportTask.directory_member_cursor,
            LibraryImportTask.directory_cover_cursor,
            LibraryImportTask.error_summary,
        )
    ),
)


@cache
def _claim_book() -> ReturningUpdate[tuple[object, ...]]:
    task = LibraryImportTask
    return (
        update(task)
        .where(
            task.id == bindparam("claimed_id"),
            task.kind == "IMPORT_BOOK",
            task.state == "QUEUED",
            task.started_at.is_(None),
            task.execution_version.is_(None),
            _claimable_library(),
        )
        .values(
            state="RUNNING",
            phase=bindparam("claimed_phase"),
            execution_version=task.request_version,
            started_at=bindparam("claimed_at"),
        )
        .returning(*_BOOK_FIELDS)
    )


@cache
def _running_book() -> ColumnElement[bool]:
    task = LibraryImportTask
    return (
        active_library(task.library_id.expression)
        & (task.id == bindparam("task_id"))
        & (task.kind == "IMPORT_BOOK")
        & (task.state == "RUNNING")
        & (task.execution_version == bindparam("expected_version"))
    )


@cache
def _check_book_run(
    require_latest: bool, for_update: bool
) -> Select[tuple[str]] | ReturningUpdate[tuple[str]]:
    task = LibraryImportTask
    current = _running_book()
    if require_latest:
        current &= task.request_version == task.execution_version
    if not for_update:
        return select(task.id).where(current)
    return (
        update(task)
        .where(current)
        .values(execution_version=task.execution_version)
        .returning(task.id)
        .execution_options(synchronize_session=False)
    )


@cache
def _finish_book() -> ReturningUpdate[tuple[object, ...]]:
    task = LibraryImportTask
    pending = exists(
        select(LibraryBookMetadata.book_id).where(
            LibraryBookMetadata.book_id == task.book_id,
            LibraryBookMetadata.metadata_pending.is_(True),
        )
    )
    return (
        update(task)
        .where(_running_book(), ~pending)
        .values(
            state="SUCCEEDED",
            phase="FINALIZE",
            finished_at=bindparam("completed_at"),
            error_summary=None,
        )
        .returning(*_BOOK_FIELDS)
    )


class SqlAlchemyLibraryImportTaskQueue(
    LibraryImportTaskQueuePort, BookImportTaskQueuePort
):
    def __init__(self, session: Session) -> None:
        self._session = session
        self._completion = BookImportCompletion(session)
        self._discovery_owner: str | None = None
        self._discovery_book: str | None = None
        self._discovered_books: set[str] = set()
        self._discovery_depth = 0

    def begin_discovery(self, task_id: str, *, book_id: str | None = None) -> None:
        if self._discovery_owner is not None:
            self._discovery_depth += 1
            return
        self._discovery_owner = task_id
        owner = self._session.get(LibraryImportTask, task_id)
        self._discovery_book = book_id or (owner.book_id if owner else None)
        self._discovered_books.clear()
        self._discovery_depth = 1

    def end_discovery(self) -> None:
        self._discovery_depth -= 1
        if self._discovery_depth > 0:
            return
        self._discovery_owner = None
        self._discovery_book = None
        self._discovered_books.clear()

    @staticmethod
    def _book_phase(work: BookWork) -> str:
        if work.scan_scopes != ():
            return "SCAN"
        if work.resource_ids != ():
            return "RESOURCES"
        return "IDENTIFY"

    @staticmethod
    def _book_record(
        row: LibraryImportTask | Row[tuple[object, ...]],
    ) -> BookImportTaskRecord:
        if (
            row.book_id is None
            or row.source_node_id is None
            or row.phase is None
            or row.book_work is None
        ):
            raise ValueError("INVALID_BOOK_TASK")
        return BookImportTaskRecord(
            id=row.id,
            book_id=row.book_id,
            library_id=row.library_id,
            source_node_id=row.source_node_id,
            state=cast("ImportTaskState", row.state),
            phase=row.phase,
            request_version=row.request_version,
            execution_version=row.execution_version,
            work=decode_book_work(row.book_work),
            resource_cursor=row.resource_cursor,
            directory_resource_id=row.directory_resource_id,
            directory_member_cursor=row.directory_member_cursor,
            directory_cover_cursor=row.directory_cover_cursor,
            error_summary=row.error_summary,
        )

    def request_book_work(
        self, *, book_id: str, work: BookWork, requested_at: datetime
    ) -> BookImportTaskRecord:
        if work.is_empty:
            raise ValueError("EMPTY_BOOK_WORK")
        book = self._session.get(LibraryBook, book_id)
        if book is None or not lock_active_library(self._session, book.library_id):
            raise LookupError(book_id)
        anchor = self._session.get(LibrarySourceNode, book.source_node_id)
        if anchor is None or anchor.library_id != book.library_id:
            raise ValueError("INVALID_BOOK_ANCHOR")
        if work.scan_scopes is not None and any(
            not path_contains(anchor.relative_path, scope.relative_path)
            or (
                anchor.physical_kind == "REGULAR_FILE"
                and scope.relative_path != anchor.relative_path
            )
            for scope in work.scan_scopes
        ):
            raise ValueError("SCAN_SCOPE_OUTSIDE_BOOK")
        if work.resource_ids not in (None, ()):
            owned = set(
                self._session.scalars(
                    select(LibraryReadableResource.id).where(
                        LibraryReadableResource.id.in_(work.resource_ids),
                        LibraryReadableResource.book_id == book_id,
                        LibraryReadableResource.library_id == book.library_id,
                    )
                ).all()
            )
            if owned != set(work.resource_ids):
                raise ValueError("RESOURCE_OUTSIDE_BOOK")

        row = LibraryImportTask(
            id=import_row_id(),
            kind="IMPORT_BOOK",
            book_id=book_id,
            library_id=book.library_id,
            source_node_id=book.source_node_id,
            state="QUEUED",
            phase=self._book_phase(work),
            book_work=encode_book_work(work),
            request_version=1,
            created_at=requested_at,
        )
        self._session.add(row)
        self._session.flush()
        return self._book_record(row)

    def claim_next_book(self, *, started_at: datetime) -> BookImportTaskRecord | None:
        task_id = self._session.scalar(
            select(LibraryImportTask.id)
            .where(
                LibraryImportTask.kind == "IMPORT_BOOK",
                LibraryImportTask.state == "QUEUED",
                active_library(LibraryImportTask.library_id.expression),
            )
            .order_by(LibraryImportTask.created_at, LibraryImportTask.id)
            .limit(1)
        )
        return self.claim_book_task(task_id, started_at=started_at) if task_id else None

    def claim_book_task(
        self, task_id: str, *, started_at: datetime
    ) -> BookImportTaskRecord | None:
        task = LibraryImportTask
        inputs = self._session.execute(
            select(task.book_work, task.started_at, task.execution_version).where(
                task.id == task_id, task.kind == "IMPORT_BOOK", task.state == "QUEUED"
            )
        ).one_or_none()
        if inputs is None:
            return None
        work = decode_book_work(inputs.book_work or "")
        if (
            work.is_empty
            or inputs.started_at is not None
            or inputs.execution_version is not None
        ):
            raise ValueError("BOOK_TASK_ALREADY_ATTEMPTED")
        row = self._session.execute(
            _claim_book(),
            {
                "claimed_id": task_id,
                "claimed_phase": self._book_phase(work),
                "claimed_at": started_at,
            },
        ).one_or_none()
        if row is None:
            return None
        claimed = self._book_record(row)
        self._completion.dirty(claimed)
        return claimed

    def get_book_task(self, task_id: str) -> BookImportTaskRecord | None:
        row = self._session.execute(
            select(*_BOOK_FIELDS).where(
                LibraryImportTask.id == task_id, LibraryImportTask.kind == "IMPORT_BOOK"
            )
        ).one_or_none()
        return self._book_record(row) if row is not None else None

    def book_requires_scan(self, book_id: str) -> bool:
        row = self._session.execute(
            select(LibrarySourceNode.relative_path, LibraryImportScanGap.scopes)
            .select_from(LibraryBook)
            .join(LibrarySourceNode, LibrarySourceNode.id == LibraryBook.source_node_id)
            .outerjoin(
                LibraryImportScanGap,
                LibraryImportScanGap.library_id == LibraryBook.library_id,
            )
            .where(
                LibraryBook.id == book_id,
                active_library(LibraryBook.library_id.expression),
            )
        ).one_or_none()
        if row is None:
            return True
        path, scopes = row
        return any(
            scope_covers_path(scope, path)
            for scope in (decode_scan_scopes(scopes) or ())
        )

    def book_identification_complete(self, book_id: str) -> bool:
        return (
            self._session.scalar(
                select(LibraryBookMetadata.book_id).where(
                    LibraryBookMetadata.book_id == book_id,
                    LibraryBookMetadata.metadata_pending.is_(False),
                    LibraryBookMetadata.metadata_state == "COMPLETED",
                    LibraryBookMetadata.processed_revision
                    == LibraryBookMetadata.import_revision,
                )
            )
            is not None
        )

    def book_run_is_current(
        self,
        task_id: str,
        *,
        execution_version: int,
        require_latest_request: bool = False,
        for_update: bool = True,
    ) -> bool:
        return (
            self._session.scalar(
                _check_book_run(require_latest_request, for_update),
                {"task_id": task_id, "expected_version": execution_version},
            )
            is not None
        )

    def advance_book_resource_cursor(
        self, task_id: str, *, execution_version: int, resource_id: str
    ) -> bool:
        row = self._session.get(LibraryImportTask, task_id, populate_existing=True)
        if (
            row is None
            or row.kind != "IMPORT_BOOK"
            or row.state != "RUNNING"
            or row.execution_version != execution_version
        ):
            return False
        work = decode_book_work(row.book_work or "")
        if work.resource_ids is None:
            next_resource_id = self._session.scalar(
                select(LibraryReadableResource.id)
                .where(
                    LibraryReadableResource.book_id == row.book_id,
                    LibraryReadableResource.library_id == row.library_id,
                    LibraryReadableResource.id > (row.resource_cursor or ""),
                )
                .order_by(LibraryReadableResource.id)
                .limit(1)
            )
        else:
            next_resource_id = next(
                (
                    candidate
                    for candidate in sorted(work.resource_ids)
                    if row.resource_cursor is None or candidate > row.resource_cursor
                ),
                None,
            )
        if next_resource_id != resource_id:
            raise ValueError("BOOK_RESOURCE_CURSOR_OUT_OF_ORDER")
        advanced = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id,
                LibraryImportTask.kind == "IMPORT_BOOK",
                LibraryImportTask.state == "RUNNING",
                LibraryImportTask.execution_version == execution_version,
                LibraryImportTask.resource_cursor == row.resource_cursor,
            )
            .values(
                resource_cursor=resource_id,
                directory_resource_id=None,
                directory_member_cursor=None,
                directory_cover_cursor=None,
            )
            .returning(LibraryImportTask.id)
        )
        return advanced is not None

    def advance_directory_member_cursor(
        self,
        task_id: str,
        *,
        execution_version: int,
        resource_id: str,
        member_id: str,
    ) -> bool:
        row = self._session.get(LibraryImportTask, task_id, populate_existing=True)
        if (
            row is None
            or row.kind != "IMPORT_BOOK"
            or row.state != "RUNNING"
            or row.phase != "RESOURCES"
            or row.execution_version != execution_version
            or (row.directory_resource_id not in (None, resource_id))
            or (
                row.directory_member_cursor is not None
                and member_id <= row.directory_member_cursor
            )
        ):
            return False
        advanced = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id,
                LibraryImportTask.state == "RUNNING",
                LibraryImportTask.execution_version == execution_version,
                LibraryImportTask.directory_member_cursor
                == row.directory_member_cursor,
            )
            .values(
                directory_resource_id=resource_id, directory_member_cursor=member_id
            )
            .returning(LibraryImportTask.id)
        )
        return advanced is not None

    def advance_directory_cover_cursor(
        self,
        task_id: str,
        *,
        execution_version: int,
        resource_id: str,
        asset_id: str,
    ) -> bool:
        row = self._session.get(LibraryImportTask, task_id, populate_existing=True)
        if (
            row is None
            or row.kind != "IMPORT_BOOK"
            or row.state != "RUNNING"
            or row.phase != "RESOURCES"
            or row.execution_version != execution_version
            or row.directory_resource_id != resource_id
        ):
            return False
        changed = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id,
                LibraryImportTask.state == "RUNNING",
                LibraryImportTask.execution_version == execution_version,
                LibraryImportTask.directory_cover_cursor == row.directory_cover_cursor,
            )
            .values(directory_cover_cursor=asset_id)
            .returning(LibraryImportTask.id)
        )
        return changed is not None

    def advance_book_phase(
        self, task_id: str, *, execution_version: int, phase: str
    ) -> bool:
        if phase not in {"RESOURCES", "IDENTIFY"}:
            raise ValueError("INVALID_BOOK_PHASE")
        advanced = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id,
                LibraryImportTask.kind == "IMPORT_BOOK",
                LibraryImportTask.state == "RUNNING",
                LibraryImportTask.execution_version == execution_version,
                LibraryImportTask.phase.in_(
                    ("SCAN", "RESOURCES")
                    if phase == "RESOURCES"
                    else ("SCAN", "RESOURCES", "IDENTIFY")
                ),
            )
            .values(phase=phase)
            .returning(LibraryImportTask.id)
        )
        return advanced is not None

    def finish_book_run(
        self, task_id: str, *, execution_version: int, finished_at: datetime
    ) -> BookImportTaskRecord | None:
        params = {"task_id": task_id, "expected_version": execution_version}
        row = self._session.execute(
            _finish_book(), {**params, "completed_at": finished_at}
        ).one_or_none()
        if row is not None:
            return self._book_record(row)
        # Only a rejected transition needs to distinguish stale work from a
        # current task whose metadata is still pending.
        if self._session.scalar(
            select(LibraryBookMetadata.metadata_pending)
            .select_from(LibraryImportTask)
            .join(
                LibraryBookMetadata,
                LibraryBookMetadata.book_id == LibraryImportTask.book_id,
            )
            .where(_running_book()),
            params,
        ):
            raise ValueError("BOOK_IDENTIFICATION_PENDING")
        return None

    def fail_book_run(
        self,
        task_id: str,
        *,
        execution_version: int,
        error_summary: str,
        failed_at: datetime,
        partial_failure: bool = False,
    ) -> BookImportTaskRecord | None:
        if not error_summary:
            raise ValueError("EMPTY_BOOK_FAILURE")
        row = self._session.get(LibraryImportTask, task_id)
        if (
            row is None
            or row.kind != "IMPORT_BOOK"
            or row.state != "RUNNING"
            or row.execution_version != execution_version
        ):
            return None
        if row.phase == "SCAN":
            work = decode_book_work(row.book_work or "")
            scan_scopes = work.scan_scopes
            if scan_scopes is None:
                node = self._session.get(LibrarySourceNode, row.source_node_id)
                scan_scopes = (ScanScope(node.relative_path, True),) if node else ()
            if scan_scopes:
                record_scan_gaps(self._session, row.library_id, scan_scopes)
        failed = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id,
                LibraryImportTask.kind == "IMPORT_BOOK",
                LibraryImportTask.state == "RUNNING",
                LibraryImportTask.execution_version == execution_version,
            )
            .values(state="FAILED", finished_at=failed_at, error_summary=error_summary)
            .returning(LibraryImportTask.id)
        )
        if failed is None:
            return None
        if not partial_failure:
            self._session.execute(
                update(LibraryBookMetadata)
                .where(LibraryBookMetadata.book_id == row.book_id)
                .values(metadata_pending=False, metadata_state="FAILED")
            )
        self._session.refresh(row)
        return self._book_record(row)

    def continue_book_task(
        self, task_id: str, *, continued_at: datetime, force: bool = False
    ) -> tuple[BookImportTaskRecord, bool] | None:
        previous = self._session.get(LibraryImportTask, task_id)
        if previous is None:
            raise LookupError(task_id)
        book_id = previous.book_id
        if book_id is None and previous.resource_id is not None:
            resource = self._session.get(LibraryReadableResource, previous.resource_id)
            if resource is None or resource.library_id != previous.library_id:
                raise LookupError(task_id)
            book_id = resource.book_id
        if book_id is None and previous.superseded_by_task_id is not None:
            historical = self._session.get(
                LibraryImportTask, previous.superseded_by_task_id
            )
            book_id = None if historical is None else historical.book_id
        if book_id is None:
            return None
        book = self._session.get(LibraryBook, book_id)
        if book is None or book.library_id != previous.library_id:
            raise LookupError(task_id)
        if force:
            if previous.resource_id is None:
                raise ValueError("FORCE_REQUIRES_RESOURCE_TASK")
            work = BookWork(
                resource_ids=(previous.resource_id,),
                reasons=("FORCE_REIMPORT",),
            )
        elif previous.kind == "IMPORT_BOOK":
            work = decode_book_work(previous.book_work or "")
            if work.is_empty:
                work = BookWork(scan_scopes=None, resource_ids=None, identify=True)
        elif previous.resource_id is not None:
            work = BookWork(resource_ids=(previous.resource_id,), identify=True)
        else:
            work = BookWork(identify=True)
        task = self.request_book_work(
            book_id=book_id,
            work=work,
            requested_at=continued_at,
        )
        return task, True

    def replace_with_fresh_library_scan(self, library_id: str) -> None:
        """Discard work invalidated by the mode change, retaining task history."""
        self._session.execute(
            delete(LibraryImportTask).where(
                LibraryImportTask.library_id == library_id,
                LibraryImportTask.state.in_(("QUEUED", "RUNNING")),
            )
        )
        self._session.flush()
        self.enqueue(
            kind="SCAN_LIBRARY",
            library_id=library_id,
            missing_entry_policy=MissingEntryPolicy.PRESERVE,
        )

    def delete_tasks_for_source_nodes(self, source_node_ids: Sequence[str]) -> None:
        if not source_node_ids:
            return
        for task in self._session.scalars(
            select(LibraryImportTask).where(
                LibraryImportTask.source_node_id.in_(tuple(source_node_ids))
            )
        ):
            self._completion.cancel(task)
        self._session.execute(
            delete(LibraryImportTask).where(
                LibraryImportTask.source_node_id.in_(tuple(source_node_ids))
            )
        )
        self._session.flush()

    def enqueue(
        self,
        *,
        kind: ImportTaskKind,
        library_id: str,
        resource_id: str | None = None,
        source_node_id: str | None = None,
        role: AssetRole | None = None,
        missing_entry_policy: MissingEntryPolicy = MissingEntryPolicy.PRESERVE,
    ) -> LibraryImportTaskRecord:
        if not lock_active_library(self._session, library_id):
            raise LookupError(library_id)
        row = LibraryImportTask(
            id=import_row_id(),
            kind=kind,
            library_id=library_id,
            resource_id=resource_id,
            source_node_id=source_node_id,
            role=None if role is None else role.value,
            resource_anchor_node_id=source_node_id
            if kind == "IMPORT_RESOURCE"
            else None,
            state="QUEUED",
            missing_entry_policy=missing_entry_policy.value,
        )
        self._session.add(row)
        self._session.flush()
        self._completion.dirty(row)
        return self._to_record(row)

    def has_active_tasks(self, library_id: str) -> bool:
        return bool(
            self._session.scalar(
                select(
                    exists().where(
                        LibraryImportTask.library_id == library_id,
                        LibraryImportTask.state.in_(("QUEUED", "RUNNING")),
                    )
                )
            )
        )

    def request_library_scan(
        self,
        library_id: str,
        *,
        missing_entry_policy: MissingEntryPolicy,
        scan_scopes: tuple[ScanScope, ...] | None = None,
    ) -> tuple[LibraryImportTaskRecord, bool]:
        if not lock_active_library(self._session, library_id):
            raise LookupError(library_id)
        # A scan request owns its scope; historical and running scans are immutable.
        row = LibraryImportTask(
            id=import_row_id(),
            kind="SCAN_LIBRARY",
            library_id=library_id,
            state="QUEUED",
            missing_entry_policy=missing_entry_policy.value,
            scan_scopes=encode_scan_scopes(scan_scopes),
        )
        self._session.add(row)
        self._session.flush()
        return self._to_record(row), True

    def request_source_scan(
        self,
        *,
        library_id: str,
        source_node_id: str,
        missing_entry_policy: MissingEntryPolicy,
    ) -> tuple[LibraryImportTaskRecord, bool]:
        node = self._session.get(LibrarySourceNode, source_node_id)
        if node is None or node.library_id != library_id:
            raise LookupError(source_node_id)
        task = self.enqueue(
            kind="CONTINUE_SOURCE",
            library_id=library_id,
            source_node_id=source_node_id,
            missing_entry_policy=missing_entry_policy,
        )
        return task, True

    def request_import_resource(
        self,
        *,
        library_id: str,
        resource_id: str,
        source_node_id: str,
        changed: bool = False,
        force: bool = False,
        filename_only: bool = False,
    ) -> LibraryImportTaskRecord | None:
        resource = self._session.get(LibraryReadableResource, resource_id)
        if (
            resource is None
            or resource.library_id != library_id
            or resource.source_node_id != source_node_id
        ):
            raise ValueError("INVALID_RESOURCE_TASK_TARGET")
        if self._discovery_owner is not None:
            if resource.book_id == self._discovery_book:
                # This Book execution already owns the newly enumerated input.
                return None
            if resource.book_id in self._discovered_books:
                return None
        if force:
            changed = True
        if not changed and resource.import_state == "READY":
            any_asset = exists(
                select(LibraryResourceAsset.id).where(
                    LibraryResourceAsset.resource_id == resource_id
                )
            )
            incomplete_asset = exists(
                select(LibraryResourceAsset.id).where(
                    LibraryResourceAsset.resource_id == resource_id,
                    or_(
                        LibraryResourceAsset.import_state != "READY",
                        LibraryResourceAsset.processed_source_version.is_(None),
                    ),
                )
            )
            has_asset, has_incomplete = self._session.execute(
                select(any_asset, incomplete_asset)
            ).one()
            if (
                has_asset
                and not has_incomplete
                and self.book_identification_complete(resource.book_id)
            ):
                return None
        book_task = self.request_book_work(
            book_id=resource.book_id,
            work=BookWork(
                resource_ids=None
                if self._discovery_owner is not None
                else (resource_id,),
                identify=self._discovery_owner is not None,
                reasons=("FORCE_REIMPORT",)
                if force
                else (("FILENAME_TEMPLATE",) if filename_only else ()),
            ),
            requested_at=datetime.now(UTC),
        )
        if self._discovery_owner is not None:
            self._discovered_books.add(resource.book_id)
        row = self._session.get(LibraryImportTask, book_task.id)
        if row is None:
            raise RuntimeError("BOOK_TASK_DISAPPEARED")
        return self._to_record(row)

    def next_queued(
        self, *, started_at: datetime | None = None
    ) -> LibraryImportTaskRecord | None:
        """Select the oldest not-yet-started import, regardless of kind."""
        row = self._session.scalar(_next_queued())
        return self._to_record(row) if row is not None else None

    def get_task(self, task_id: str) -> LibraryImportTaskRecord | None:
        row = self._session.get(LibraryImportTask, task_id, populate_existing=True)
        return (
            None
            if row is None or not library_is_active(self._session, row.library_id)
            else self._to_record(row)
        )

    def lock_task_if_current(self, task_id: str) -> bool:
        # Result transactions serialize with removal before changing the graph.
        return (
            self._session.scalar(
                update(LibraryImportTask)
                .where(
                    LibraryImportTask.id == task_id,
                    active_library(LibraryImportTask.library_id.expression),
                )
                .values(state=LibraryImportTask.state)
                .returning(LibraryImportTask.id)
            )
            is not None
        )

    def mark_running(self, task_id: str, *, started_at: datetime) -> None:
        row = self._session.get(LibraryImportTask, task_id)
        if row is None:
            raise LookupError(task_id)
        claimed = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id,
                LibraryImportTask.state == "QUEUED",
                LibraryImportTask.superseded_by_task_id.is_(None),
                _claimable_library(),
            )
            .values(state="RUNNING")
            .returning(LibraryImportTask.id)
        )
        if claimed is None:
            current = self._session.get(
                LibraryImportTask, task_id, populate_existing=True
            )
            if current is None:
                raise LookupError(task_id)
            if current.state != "QUEUED":
                raise ValueError("IMPORT_TASK_NOT_QUEUED")
            raise LibraryFileActivityBusy("LIBRARY_FILE_ACTIVITY_BUSY")
        row.state = "RUNNING"
        row.started_at = started_at
        row.error_summary = None
        self._session.flush()

    def mark_succeeded(self, task_id: str, *, finished_at: datetime) -> None:
        changed = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id, LibraryImportTask.state == "RUNNING"
            )
            .values(state="SUCCEEDED", finished_at=finished_at, error_summary=None)
            .returning(LibraryImportTask.id)
        )
        if changed is None:
            raise ValueError("IMPORT_TASK_NOT_RUNNING")

    def mark_failed(
        self,
        task_id: str,
        *,
        error_summary: str,
        finished_at: datetime,
    ) -> None:
        row = self._session.get(LibraryImportTask, task_id)
        if row is None or row.state != "RUNNING":
            raise ValueError("IMPORT_TASK_NOT_RUNNING")
        if (
            row.kind in {"SCAN_LIBRARY", "CONTINUE_SOURCE"}
            and not row.scan_round_started
        ):
            self._record_gaps_for_task(row)
        changed = self._session.scalar(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.id == task_id, LibraryImportTask.state == "RUNNING"
            )
            .values(
                state="FAILED", finished_at=finished_at, error_summary=error_summary
            )
            .returning(LibraryImportTask.id)
        )
        if changed is None:
            raise ValueError("IMPORT_TASK_NOT_RUNNING")
        self._completion.finished(row)

    def fail_interrupted_tasks_on_startup(self, *, finished_at: datetime) -> int:
        running = self._session.scalars(
            select(LibraryImportTask).where(
                LibraryImportTask.state == "RUNNING",
                active_library(LibraryImportTask.library_id.expression),
            )
        ).all()
        for task in running:
            record_exception(
                logging.getLogger(__name__),
                "import.task_interrupted",
                ImportTaskInterrupted(
                    "Startup observed a persisted RUNNING task without its executor"
                ),
            )
            if (
                task.kind in {"SCAN_LIBRARY", "CONTINUE_SOURCE"}
                and not task.scan_round_started
            ):
                self._record_gaps_for_task(task)
        result = self._session.execute(
            update(LibraryImportTask)
            .where(
                LibraryImportTask.state == "RUNNING",
                active_library(LibraryImportTask.library_id.expression),
            )
            .values(
                state="FAILED",
                error_summary=WORKER_INTERRUPTED,
                finished_at=finished_at,
            )
        )
        return int(getattr(result, "rowcount", 0) or 0)

    def reconcile_relocation(self, change: SourceRelocation) -> None:
        """Relocate scoped checkpoints and reconcile only the moved publication."""
        source_scope = ScanScope(change.source_relative_path, True)
        destination_scope = ScanScope(change.destination_relative_path, True)
        # Composite node/resource foreign keys already move node-bound task scope.
        # Keep unrelated and broad source gaps; only the removed subtree is cleared.
        clear_scan_gaps(self._session, change.source_library_id, (source_scope,))
        if change.reimport:
            self.request_library_scan(
                change.source_library_id,
                missing_entry_policy=MissingEntryPolicy.PRUNE_MISSING,
                scan_scopes=(
                    ScanScope(change.source_relative_path.rpartition("/")[0], False),
                ),
            )
        record_scan_gaps(
            self._session, change.destination_library_id, (destination_scope,)
        )
        self.request_library_scan(
            change.destination_library_id,
            missing_entry_policy=MissingEntryPolicy.PRUNE_MISSING,
            scan_scopes=(destination_scope,),
        )

    def has_incomplete_ranges(self, library_id: str) -> bool:
        row = self._session.get(LibraryImportScanGap, library_id)
        return row is not None and bool(row.scopes)

    def apply_scan_round(
        self,
        task_id: str | None,
        library_id: str,
        *,
        resolved: tuple[ScanScope, ...],
        incomplete: tuple[ScanScope, ...],
    ) -> None:
        resolved_scopes = merge_scan_scopes((), resolved) or ()
        incomplete_scopes = merge_scan_scopes((), incomplete) or ()
        if task_id is not None:
            task = self._session.get(LibraryImportTask, task_id)
            if (
                task is not None
                and task.kind in {"SCAN_LIBRARY", "CONTINUE_SOURCE"}
                and task.state == "RUNNING"
            ):
                task.scan_round_started = True
        if resolved_scopes:
            clear_scan_gaps(self._session, library_id, resolved_scopes)
        if incomplete_scopes:
            record_scan_gaps(self._session, library_id, incomplete_scopes)

    def _record_gaps_for_task(self, task: LibraryImportTask) -> None:
        if task.kind == "SCAN_LIBRARY":
            scopes = decode_scan_scopes(task.scan_scopes)
            if scopes is None:
                scopes = (ScanScope("", True),)
        elif task.source_node_id is not None:
            node = self._session.get(LibrarySourceNode, task.source_node_id)
            scopes = (ScanScope(node.relative_path, True),) if node is not None else ()
        else:
            return
        record_scan_gaps(self._session, task.library_id, scopes)

    def _to_record(self, row: LibraryImportTask) -> LibraryImportTaskRecord:
        role: AssetRole | None = None
        if row.role is not None:
            role = AssetRole(row.role)
        return LibraryImportTaskRecord(
            id=row.id,
            kind=cast(ImportTaskKind, row.kind),
            library_id=row.library_id,
            state=cast(ImportTaskState, row.state),
            resource_id=row.resource_id,
            source_node_id=row.source_node_id,
            role=role,
            error_summary=row.error_summary,
            missing_entry_policy=MissingEntryPolicy(row.missing_entry_policy),
            scan_scopes=decode_scan_scopes(row.scan_scopes),
        )


__all__ = ["SqlAlchemyLibraryImportTaskQueue"]
