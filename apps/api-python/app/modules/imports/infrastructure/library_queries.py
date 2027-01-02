"""ORM projections used by the import HTTP and composition boundaries.

The import capability owns the library-root commands because enabling a root is
also an import decision.  This module deliberately exposes projections rather
than ORM entities to presentation code and contains no queue compatibility
queries.
"""

from __future__ import annotations

import logging
from datetime import datetime
from pathlib import Path
from typing import cast

from sqlalchemy import ColumnElement, exists, func, or_, select
from sqlalchemy.engine import Row
from sqlalchemy.orm import Session

from app.core.authorization import (
    AuthorizationContext,
    library_visibility_predicate,
    visible_library_ids_statement,
)
from app.core.exception_diagnostics import capture_exception, record_exception
from app.models import (
    Library,
    LibraryBookMetadata,
    LibraryImportTask,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibrarySourceNode,
    UserLibraryAccess,
)


def _library_view(row: Library) -> dict[str, object]:
    return {
        "id": row.id,
        "name": row.name,
        "rootPath": row.root_path,
        "organizationMode": row.organization_mode,
        "enabled": bool(row.enabled),
        "filenameTemplate": row.filename_template,
        "ignorePatterns": row.ignore_patterns,
        "ignoreHidden": bool(row.ignore_hidden),
        "allowEmptyLibraryCleanup": bool(row.allow_empty_library_cleanup),
        "minFileSizeBytes": row.min_file_size_bytes,
        "description": row.description,
        "createdAt": row.created_at,
        "updatedAt": row.updated_at,
    }


def _library_display_order() -> tuple[
    ColumnElement[int], ColumnElement[datetime], ColumnElement[str]
]:
    return (
        Library.sort_order.asc(),
        Library.created_at.desc(),
        Library.id.desc(),
    )


def list_libraries(db: Session) -> list[dict[str, object]]:
    rows = db.scalars(
        select(Library)
        .where(Library.deletion_requested_at.is_(None))
        .order_by(*_library_display_order())
    ).all()
    return [_library_view(row) for row in rows]


def list_enabled_library_rows(db: Session) -> list[dict[str, object]]:
    rows = db.scalars(
        select(Library)
        .where(Library.enabled.is_(True) & Library.deletion_requested_at.is_(None))
        .order_by(*_library_display_order())
    ).all()
    return [_library_view(row) for row in rows]


def list_library_root_paths(db: Session) -> tuple[str, ...]:
    rows = db.scalars(
        select(Library.root_path)
        .where(Library.root_path.is_not(None), Library.deletion_requested_at.is_(None))
        .order_by(*_library_display_order())
    ).all()
    return tuple(str(path) for path in rows if path)


def get_library(db: Session, library_id: str) -> dict[str, object] | None:
    row = db.get(Library, library_id)
    return (
        None
        if row is None or row.deletion_requested_at is not None
        else _library_view(row)
    )


def get_library_by_root_path(
    db: Session,
    root_path: str,
    *,
    exclude_id: str | None = None,
) -> dict[str, object] | None:
    filters = [Library.root_path == root_path]
    if exclude_id is not None:
        filters.append(Library.id != exclude_id)
    row = db.scalar(select(Library).where(*filters).limit(1))
    # Keep the root reserved until cleanup finishes; do not turn a predictable
    # duplicate-root response into a database uniqueness error.
    return None if row is None else _library_view(row)


def library_has_topology(db: Session, library_id: str) -> bool:
    return bool(
        db.scalar(select(exists().where(LibrarySourceNode.library_id == library_id)))
    )


def list_library_access_user_ids(db: Session, library_id: str) -> tuple[str, ...]:
    return tuple(
        str(user_id)
        for user_id in db.scalars(
            select(UserLibraryAccess.user_id).where(
                UserLibraryAccess.library_id == library_id
            )
        ).all()
    )


def library_id_for_path(db: Session, target: Path) -> str | None:
    try:
        resolved_target = target.expanduser().resolve()
    except OSError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.imports.infrastructure.library_queries.library_id_for_path.failed",
            error,
        )
        return None
    for row in db.scalars(
        select(Library).where(
            Library.enabled.is_(True) & Library.deletion_requested_at.is_(None)
        )
    ).all():
        try:
            root = Path(row.root_path).expanduser().resolve()
            resolved_target.relative_to(root)
        except (OSError, ValueError) as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "modules.imports.infrastructure.library_queries.library_id_for_path.failed",
                error,
            )
            continue
        return row.id
    return None


def source_node_library_id(db: Session, source_node_id: str) -> str | None:
    return db.scalar(
        select(LibrarySourceNode.library_id).where(
            LibrarySourceNode.id == source_node_id
        )
    )


def _task_view(
    row: LibraryImportTask,
    *,
    library_name: str,
    source_name: str | None,
    source_relative_path: str | None,
    resource_title: str | None,
    book_title: str | None,
) -> dict[str, object]:
    return {
        "id": row.id,
        "kind": row.kind,
        "libraryId": row.library_id,
        "libraryName": library_name,
        "resourceId": row.resource_id,
        "resourceTitle": resource_title,
        "sourceNodeId": row.source_node_id,
        "sourceName": source_name,
        "sourceRelativePath": source_relative_path,
        "bookTitle": book_title,
        "role": row.role,
        "state": row.state,
        "errorSummary": row.error_summary,
        "waitingFor": None,
        "createdAt": row.created_at,
        "startedAt": row.started_at,
        "finishedAt": row.finished_at,
    }


def _task_projection_statement():
    return (
        select(
            LibraryImportTask,
            Library.name.label("library_name"),
            LibrarySourceNode.name.label("source_name"),
            LibrarySourceNode.relative_path.label("source_relative_path"),
            LibraryReadableResourceMetadata.title.label("resource_title"),
            LibraryBookMetadata.title.label("book_title"),
        )
        .join(Library, Library.id == LibraryImportTask.library_id)
        .where(Library.deletion_requested_at.is_(None))
        .outerjoin(
            LibrarySourceNode,
            LibrarySourceNode.id == LibraryImportTask.source_node_id,
        )
        .outerjoin(
            LibraryReadableResource,
            LibraryReadableResource.id == LibraryImportTask.resource_id,
        )
        .outerjoin(
            LibraryReadableResourceMetadata,
            LibraryReadableResourceMetadata.resource_id == LibraryReadableResource.id,
        )
        .outerjoin(
            LibraryBookMetadata,
            LibraryBookMetadata.book_id
            == func.coalesce(
                LibraryImportTask.book_id, LibraryReadableResource.book_id
            ),
        )
    )


def _project_task_row(
    row: Row[
        tuple[
            LibraryImportTask,
            str,
            str | None,
            str | None,
            str | None,
            str | None,
        ]
    ],
) -> dict[str, object]:
    (
        task,
        library_name,
        source_name,
        source_relative_path,
        resource_title,
        book_title,
    ) = row
    return _task_view(
        task,
        library_name=library_name,
        source_name=source_name,
        source_relative_path=source_relative_path,
        resource_title=resource_title,
        book_title=book_title,
    )


def get_import_task(
    db: Session,
    task_id: str,
    context: AuthorizationContext | None = None,
) -> dict[str, object] | None:
    filters = [LibraryImportTask.id == task_id]
    if context is not None:
        filters.append(
            library_visibility_predicate(
                context,
                cast(ColumnElement[str], LibraryImportTask.library_id),
            )
        )
    row = db.execute(_task_projection_statement().where(*filters)).one_or_none()
    if row is None:
        return None
    return _project_task_row(row)


def list_import_tasks_page(
    db: Session,
    context: AuthorizationContext,
    *,
    page: int,
    page_size: int,
    library_id: str | None = None,
    state: str | None = None,
    keyword: str | None = None,
) -> tuple[list[dict[str, object]], int, dict[str, int]]:
    # Evaluate authorization/lifecycle once per library, rather than running a
    # correlated live-library lookup for every historical task in aggregates.
    scope = LibraryImportTask.library_id.in_(visible_library_ids_statement(context))
    scope_filters: list[ColumnElement[bool]] = [scope]
    if library_id is not None:
        scope_filters.append(LibraryImportTask.library_id == library_id)
    filters = list(scope_filters)
    normalized_state = str(state or "").strip().upper()
    if normalized_state and normalized_state != "ALL":
        filters.append(LibraryImportTask.state == normalized_state)
    normalized_keyword = (keyword or "").strip()
    if normalized_keyword:
        matching_task_ids = (
            _task_projection_statement()
            .with_only_columns(LibraryImportTask.id)
            .where(
                or_(
                    LibrarySourceNode.name.icontains(
                        normalized_keyword, autoescape=True
                    ),
                    LibrarySourceNode.relative_path.icontains(
                        normalized_keyword, autoescape=True
                    ),
                    LibraryReadableResourceMetadata.title.icontains(
                        normalized_keyword, autoescape=True
                    ),
                    LibraryBookMetadata.title.icontains(
                        normalized_keyword, autoescape=True
                    ),
                )
            )
        )
        filters.append(LibraryImportTask.id.in_(matching_task_ids))
    summary = {"queued": 0, "running": 0, "completed": 0, "failed": 0}
    summary_keys = {
        "QUEUED": "queued",
        "RUNNING": "running",
        "SUCCEEDED": "completed",
        "FAILED": "failed",
    }
    summary_rows = db.execute(
        select(
            LibraryImportTask.state,
            func.count().label("task_count"),
        )
        .where(*scope_filters)
        .group_by(LibraryImportTask.library_id, LibraryImportTask.state)
    ).all()
    for summary_row in summary_rows:
        key = summary_keys.get(str(summary_row.state))
        if key is not None:
            summary[key] += int(summary_row.task_count or 0)
    if normalized_keyword:
        total = int(
            db.scalar(
                select(func.count()).select_from(LibraryImportTask).where(*filters)
            )
            or 0
        )
    else:
        total = sum(
            int(row.task_count or 0)
            for row in summary_rows
            if not normalized_state
            or normalized_state == "ALL"
            or row.state == normalized_state
        )
    total_pages = max(1, (total + page_size - 1) // page_size)
    normalized_page = min(max(1, page), total_pages)
    page_task_ids = (
        select(LibraryImportTask.id.label("task_id"))
        .where(*filters)
        .order_by(LibraryImportTask.created_at.desc(), LibraryImportTask.id.desc())
        .limit(page_size)
        .offset((normalized_page - 1) * page_size)
        .subquery()
    )
    rows = db.execute(
        _task_projection_statement()
        .join(page_task_ids, page_task_ids.c.task_id == LibraryImportTask.id)
        .order_by(LibraryImportTask.created_at.desc(), LibraryImportTask.id.desc())
    ).all()
    views = [_project_task_row(row) for row in rows]
    return (
        views,
        total,
        summary,
    )


__all__ = [
    "get_import_task",
    "get_library",
    "get_library_by_root_path",
    "library_has_topology",
    "library_id_for_path",
    "list_enabled_library_rows",
    "list_import_tasks_page",
    "list_libraries",
    "list_library_access_user_ids",
    "list_library_root_paths",
    "source_node_library_id",
]
