"""ORM persistence for recoverable metadata file writeback operations."""

from __future__ import annotations

import hashlib
import json
import logging
import os
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any, cast
from uuid import uuid4

from sqlalchemy import case, delete, func, insert, or_, select, update
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.engine import CursorResult
from sqlalchemy.orm import Session, aliased
from sqlalchemy.sql.base import Executable
from sqlalchemy.sql.elements import ColumnElement

from app.contracts.source_relocation import SourceRelocation
from app.core.exception_diagnostics import capture_exception, record_exception
from app.core.library_lifecycle import active_book, active_library, library_is_active
from app.core.sql_batches import sqlite_parameter_chunks
from app.infrastructure.file_operation_conflicts import (
    file_operation_blocks_library,
    writeback_has_live_lease,
)
from app.models import (
    Library,
    LibraryBook,
    LibraryBookMetadata,
    LibraryImportTask,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibrarySourceNode,
    MetadataStandardWriteTarget,
)
from app.models.common import db_timestamp
from app.models.organize import (
    MetadataOpfQueueState,
    MetadataWritebackOperation,
    MetadataWritebackPreparation,
    MetadataWritebackTarget,
    OrganizePolicy,
)
from app.modules.library.public import (
    SourceNodeRelativePath,
    parse_source_node_relative_path,
)
from app.modules.metadata.application.writeback import (
    NULL_SOURCE_REVISION,
    MetadataWritebackAssetProjection,
    MetadataWritebackImportProjection,
    MetadataWritebackProjection,
    MetadataWritebackResourceProjection,
    PreparedWritebackIntent,
    prepare_metadata_writeback_intents,
)

DEFAULT_MAX_PENDING_TARGETS = 50_000
QUEUE_STATE_ID = "default"
WRITEBACK_LEASE_SECONDS = 60
PREPARATION_DEFER_SECONDS = 5
WRITEBACK_CLEANUP_PATH_LIMIT = 512


@dataclass(frozen=True, slots=True)
class EnqueueWritebackResult:
    operation_id: str | None
    requested_targets: int
    outcome: str


@dataclass(frozen=True, slots=True)
class PreparedTargetInsert:
    id: str
    operation_id: str
    asset_id: str | None
    target_key: str
    source_path: str
    format: str
    payload_json: str


@dataclass(frozen=True, slots=True)
class WritebackCleanupProjection:
    sources: tuple[tuple[str, str], ...]
    next_cursor: str | None


@dataclass(frozen=True, slots=True)
class PreparedTerminalHistoryCleanup:
    statements: tuple[Executable, ...]
    cleaned: int


@dataclass(frozen=True, slots=True)
class PreparedPreparationFinalization:
    owned_query: Executable
    no_target_statements: tuple[Executable, ...]
    reserve_statement: Executable | None
    deferred_statements: tuple[Executable, ...]
    expanded_statements: tuple[Executable, ...]
    delete_preparation_statement: Executable | None
    finish_statements: tuple[Executable, ...]


def load_writeback_cleanup_projection(
    db: Session,
    *,
    limit: int = WRITEBACK_CLEANUP_PATH_LIMIT,
    after_id: str | None = None,
) -> WritebackCleanupProjection:
    """Walk source nodes by stable primary key, without an asset join/sort."""
    bounded = min(max(limit, 1), WRITEBACK_CLEANUP_PATH_LIMIT)
    # Bound the ordered node walk before joining root paths. Otherwise SQLite
    # may drive the join from active libraries and sort their entire node trees.
    candidates = (
        select(
            LibrarySourceNode.id.label("node_id"),
            LibrarySourceNode.library_id.label("library_id"),
            LibrarySourceNode.relative_path.label("relative_path"),
        )
        .where(active_library(LibrarySourceNode.library_id))
        .order_by(LibrarySourceNode.id)
        .limit(bounded)
    )
    if after_id is not None:
        candidates = candidates.where(LibrarySourceNode.id > after_id)
    page = candidates.subquery()
    statement = (
        select(page.c.node_id, page.c.relative_path, Library.root_path)
        .join(Library, Library.id == page.c.library_id)
        .order_by(page.c.node_id)
    )
    rows = db.execute(statement).all()
    return WritebackCleanupProjection(
        sources=tuple((str(relative), str(root)) for _, relative, root in rows),
        next_cursor=str(rows[-1][0]) if len(rows) == bounded else None,
    )


def prepared_file_is_unowned(db: Session, candidate: Path) -> bool:
    """Confirm protection at deletion time, including the pre-registration window.

    Any unfinished target in this directory conservatively protects its files.
    Legacy relative task paths cannot prove ownership and defer deletion.
    """
    parent = str(candidate.parent)
    source = MetadataWritebackTarget.source_path
    active = (
        select(MetadataWritebackTarget.id)
        .where(
            MetadataWritebackTarget.status.in_(("PENDING", "RUNNING", "PREPARED")),
            or_(
                MetadataWritebackTarget.prepared_path == str(candidate),
                source == parent,
                source.startswith(parent + os.sep, autoescape=True),
                (~source.startswith("/")) & (func.substr(source, 2, 1) != ":"),
            ),
        )
        .limit(1)
    )
    return db.scalar(active) is None


def write_metadata_to_files_enabled(db: Session) -> bool:
    value = db.scalar(
        select(OrganizePolicy.write_metadata_to_files).where(
            OrganizePolicy.id == "default"
        )
    )
    return bool(value)


def _resource_order() -> tuple[ColumnElement[Any], ...]:
    return (
        LibraryReadableResource.created_at.asc(),
        LibraryReadableResource.id.asc(),
    )


def _visible_resources_for_book(
    db: Session,
    *,
    book_id: str,
    resource_id: str | None = None,
) -> tuple[LibraryReadableResource, ...]:
    query = select(LibraryReadableResource).where(
        LibraryReadableResource.book_id == book_id,
        LibraryReadableResource.enablement_state == "ENABLED",
    )
    if resource_id is not None:
        query = query.where(LibraryReadableResource.id == resource_id)
    return tuple(db.scalars(query.order_by(*_resource_order())).all())


def load_metadata_writeback_projection(
    db: Session,
    *,
    book_id: str,
    resource_id: str | None = None,
) -> MetadataWritebackProjection:
    """Load an explicit projection; callers prepare intents before their write UoW."""

    book = db.get(LibraryBook, book_id)
    book_metadata = db.get(LibraryBookMetadata, book_id)
    if book is None or book_metadata is None:
        raise ValueError("图书不存在")
    library = db.get(Library, book.library_id)
    if library is None or not library_is_active(db, library.id):
        raise ValueError("书库不存在")
    if resource_id is not None:
        selected_resource = db.scalar(
            select(LibraryReadableResource.id).where(
                LibraryReadableResource.id == resource_id,
                LibraryReadableResource.book_id == book_id,
            )
        )
        if selected_resource is None:
            raise ValueError("资源不存在")
    resource_rows = _visible_resources_for_book(
        db,
        book_id=book_id,
        resource_id=resource_id,
    )
    resource_ids = tuple(resource.id for resource in resource_rows)
    resource_metadata_by_id = {
        row.resource_id: row
        for row in db.scalars(
            select(LibraryReadableResourceMetadata).where(
                LibraryReadableResourceMetadata.resource_id.in_(resource_ids)
            )
        ).all()
    }
    asset_rows = (
        tuple(
            db.execute(
                select(LibraryResourceAsset, LibrarySourceNode)
                .join(
                    LibrarySourceNode,
                    LibrarySourceNode.id == LibraryResourceAsset.source_node_id,
                )
                .where(
                    LibraryResourceAsset.resource_id.in_(resource_ids),
                    LibraryResourceAsset.import_state == "READY",
                )
                .order_by(
                    LibraryResourceAsset.resource_id.asc(),
                    LibraryResourceAsset.sequence_index.asc(),
                    LibraryResourceAsset.id.asc(),
                )
            ).all()
        )
        if resource_ids
        else ()
    )
    import_rows = (
        tuple(
            db.execute(
                select(LibraryImportTask, LibrarySourceNode)
                .join(
                    LibrarySourceNode,
                    LibrarySourceNode.id == LibraryImportTask.source_node_id,
                )
                .where(
                    LibraryImportTask.resource_id.in_(resource_ids),
                    LibraryImportTask.state == "SUCCEEDED",
                )
                .order_by(
                    LibraryImportTask.created_at.asc(), LibraryImportTask.id.asc()
                )
            ).all()
        )
        if resource_ids
        else ()
    )
    assets_by_resource: dict[str, list[MetadataWritebackAssetProjection]] = {}
    for asset, source_node in asset_rows:
        assets_by_resource.setdefault(asset.resource_id, []).append(
            MetadataWritebackAssetProjection(
                id=asset.id,
                resource_id=asset.resource_id,
                relative_path=source_node.relative_path,
                size_bytes=int(source_node.observed_size_bytes or 0),
                mtime_ms=int(source_node.observed_mtime_ns // 1_000_000),
            )
        )
    return MetadataWritebackProjection(
        book_id=book.id,
        root_path=library.root_path,
        title=book_metadata.title,
        author=book_metadata.author,
        description=book_metadata.description,
        tags_json="[]",
        series_name=book_metadata.series_name,
        series_index=book_metadata.series_index,
        cover_path=book_metadata.cover_path,
        source_revision=book.updated_at or NULL_SOURCE_REVISION,
        resource_ids=resource_ids,
        resources=tuple(
            MetadataWritebackResourceProjection(
                id=resource.id,
                resource_id=resource.id,
                source_node_id=resource.source_node_id,
                title=resource_metadata_by_id[resource.id].title,
                description=resource_metadata_by_id[resource.id].description,
                resource_index=resource_metadata_by_id[resource.id].resource_index,
                narrator=resource_metadata_by_id[resource.id].narrator,
                abridged=resource_metadata_by_id[resource.id].abridged,
                language=resource_metadata_by_id[resource.id].language,
                publisher=resource_metadata_by_id[resource.id].publisher,
                subtitle=resource_metadata_by_id[resource.id].subtitle,
                published_partial=resource_metadata_by_id[
                    resource.id
                ].published_partial,
                published_at=resource_metadata_by_id[resource.id].published_at,
                identifier=resource_metadata_by_id[resource.id].identifier,
                isbn=resource_metadata_by_id[resource.id].isbn,
                cover_path=resource_metadata_by_id[resource.id].cover_path,
            )
            for resource in resource_rows
        ),
        assets=tuple(
            asset
            for resource_id in resource_ids
            for asset in assets_by_resource.get(resource_id, ())
        ),
        imports=tuple(
            MetadataWritebackImportProjection(
                resource_id=str(task.resource_id),
                source_path=str(source_node.relative_path),
                asset_paths=(str(source_node.relative_path),),
            )
            for task, source_node in import_rows
        ),
    )


def reserve_direct_writeback_targets(
    db: Session, count: int, capacity: int, now: datetime
) -> bool:
    """Use the existing queue counter for already-expanded explicit targets."""
    db.execute(
        sqlite_insert(MetadataOpfQueueState)
        .values(
            id=QUEUE_STATE_ID,
            pending_targets=0,
            pending_preparations=0,
            updated_at=now,
        )
        .on_conflict_do_nothing(index_elements=[MetadataOpfQueueState.id])
    )
    result = db.execute(_target_capacity_reservation(count, capacity, now))
    return bool(cast(CursorResult[Any], result).rowcount)


def _target_capacity_reservation(count: int, capacity: int, now: datetime):
    return (
        update(MetadataOpfQueueState)
        .where(
            MetadataOpfQueueState.id == QUEUE_STATE_ID,
            MetadataOpfQueueState.pending_targets <= capacity - count,
        )
        .values(
            pending_targets=MetadataOpfQueueState.pending_targets + count,
            updated_at=now,
        )
    )


def enqueue_prepared_writeback_intents(
    db: Session,
    intents: tuple[PreparedWritebackIntent, ...],
    *,
    max_pending_preparations: int = DEFAULT_MAX_PENDING_TARGETS,
) -> tuple[str, ...]:
    """Persist prepared intents with one short set-based write boundary."""

    if not intents:
        return ()
    now = db_timestamp()
    keys = tuple(intent.idempotency_key for intent in intents)
    existing_keys: set[str] = set()
    for key_chunk in sqlite_parameter_chunks(keys, parameters_per_row=1):
        existing_keys.update(
            str(key)
            for key in db.scalars(
                select(MetadataWritebackPreparation.idempotency_key).where(
                    MetadataWritebackPreparation.idempotency_key.in_(key_chunk)
                )
            ).all()
        )
    pending = tuple(
        intent for intent in intents if intent.idempotency_key not in existing_keys
    )
    operation_rows = tuple(
        {
            "id": intent.operation_id,
            "book_id": intent.book_id,
            "source_node_id": intent.source_node_id,
            "resource_id": intent.resource_id,
            "lookup_task_id": intent.lookup_task_id,
            "source": intent.source,
            "status": "PENDING",
            "total_targets": 0,
            "completed_targets": 0,
            "warning_targets": 0,
            "created_at": now,
            "updated_at": now,
        }
        for intent in pending
    )
    preparation_rows = tuple(
        {
            "id": intent.preparation_id,
            "operation_id": intent.operation_id,
            "book_id": intent.book_id,
            "source_node_id": intent.source_node_id,
            "resource_id": intent.resource_id,
            "lookup_task_id": intent.lookup_task_id,
            "source": intent.source,
            "idempotency_key": intent.idempotency_key,
            "source_revision": intent.source_revision,
            "snapshot_json": intent.snapshot_json,
            "status": "PENDING",
            "attempts": 0,
            "created_at": now,
            "updated_at": now,
        }
        for intent in pending
    )
    db.execute(
        sqlite_insert(MetadataOpfQueueState)
        .values(
            id=QUEUE_STATE_ID,
            pending_targets=0,
            pending_preparations=0,
            updated_at=now,
        )
        .on_conflict_do_nothing(index_elements=[MetadataOpfQueueState.id])
    )
    if pending:
        reserved = cast(
            CursorResult[Any],
            db.execute(
                update(MetadataOpfQueueState)
                .where(
                    MetadataOpfQueueState.id == QUEUE_STATE_ID,
                    MetadataOpfQueueState.pending_preparations
                    <= max_pending_preparations - len(pending),
                )
                .values(
                    pending_preparations=(
                        MetadataOpfQueueState.pending_preparations + len(pending)
                    ),
                    updated_at=now,
                )
            ),
        )
        if not reserved.rowcount:
            return tuple(
                intent.operation_id
                for intent in intents
                if intent.idempotency_key in existing_keys
            )
        for chunk in sqlite_parameter_chunks(operation_rows, parameters_per_row=12):
            db.execute(
                sqlite_insert(MetadataWritebackOperation)
                .values(list(chunk))
                .on_conflict_do_nothing(index_elements=[MetadataWritebackOperation.id])
            )
        inserted_preparations = 0
        for chunk in sqlite_parameter_chunks(preparation_rows, parameters_per_row=15):
            result = cast(
                CursorResult[Any],
                db.execute(
                    sqlite_insert(MetadataWritebackPreparation)
                    .values(list(chunk))
                    .on_conflict_do_nothing(
                        index_elements=[MetadataWritebackPreparation.idempotency_key]
                    )
                ),
            )
            inserted_preparations += int(result.rowcount or 0)
        duplicate_reservations = len(pending) - inserted_preparations
        if duplicate_reservations:
            db.execute(
                update(MetadataOpfQueueState)
                .where(MetadataOpfQueueState.id == QUEUE_STATE_ID)
                .values(
                    pending_preparations=func.max(
                        0,
                        MetadataOpfQueueState.pending_preparations
                        - duplicate_reservations,
                    ),
                    updated_at=now,
                )
            )
    return tuple(intent.operation_id for intent in intents)


def enqueue_writeback(
    db: Session,
    *,
    book_id: str,
    resource_id: str,
    source: str,
    lookup_task_id: str | None = None,
    max_pending_targets: int = DEFAULT_MAX_PENDING_TARGETS,
) -> EnqueueWritebackResult:
    del max_pending_targets  # Capacity is checked when preparation becomes targets.
    projection = load_metadata_writeback_projection(
        db,
        book_id=book_id,
        resource_id=resource_id,
    )
    intents = prepare_metadata_writeback_intents(
        projection,
        source=source,
        lookup_task_id=lookup_task_id,
        resource_id=resource_id,
    )
    operation_ids = enqueue_prepared_writeback_intents(db, intents)
    if not operation_ids:
        return EnqueueWritebackResult(None, 0, "NO_TARGETS")
    return EnqueueWritebackResult(operation_ids[0], 0, "QUEUED")


def operation_view(db: Session, operation_id: str) -> dict[str, Any] | None:
    operation = db.scalar(
        select(MetadataWritebackOperation).where(
            MetadataWritebackOperation.id == operation_id
        )
    )
    if operation is None:
        return None
    targets = db.scalars(
        select(MetadataWritebackTarget)
        .where(MetadataWritebackTarget.operation_id == operation_id)
        .order_by(MetadataWritebackTarget.created_at.asc())
    ).all()
    return {
        "id": operation.id,
        "status": operation.status,
        "totalTargets": operation.total_targets,
        "completedTargets": operation.completed_targets,
        "warningTargets": operation.warning_targets,
        "targets": [
            {
                "format": target.format,
                "status": target.status,
                "writtenFields": json.loads(target.written_fields_json or "[]"),
                "warningCode": target.warning_code,
                "errorSummary": _public_target_summary(target),
            }
            for target in targets
        ],
        "createdAt": operation.created_at,
        "updatedAt": operation.updated_at,
        "finishedAt": operation.finished_at,
    }


def _public_target_summary(target: MetadataWritebackTarget) -> str | None:
    if target.warning_code == "SIDECAR_FALLBACK":
        return "已生成旁车 OPF"
    if target.warning_code:
        return "旁车 OPF 保存失败"
    return None


def operation_view_for_lookup_task(
    db: Session, lookup_task_id: str | None
) -> dict[str, Any] | None:
    if not lookup_task_id:
        return None
    operation_id = db.scalar(
        select(MetadataWritebackOperation.id)
        .where(MetadataWritebackOperation.lookup_task_id == lookup_task_id)
        .order_by(MetadataWritebackOperation.created_at.desc())
        .limit(1)
    )
    return operation_view(db, operation_id) if operation_id else None


def operation_book_id(db: Session, operation_id: str) -> str | None:
    return db.scalar(
        select(MetadataWritebackOperation.book_id).where(
            MetadataWritebackOperation.id == operation_id
        )
    )


def discard_operations(db: Session, operation_ids: tuple[str, ...]) -> int:
    """Atomically discard a newly admitted batch when a later scope cannot fit."""
    if not operation_ids:
        return 0
    target_count = int(
        db.scalar(
            select(func.count())
            .select_from(MetadataWritebackTarget)
            .where(MetadataWritebackTarget.operation_id.in_(operation_ids))
        )
        or 0
    )
    db.execute(
        delete(MetadataWritebackTarget).where(
            MetadataWritebackTarget.operation_id.in_(operation_ids)
        )
    )
    db.execute(
        delete(MetadataWritebackOperation).where(
            MetadataWritebackOperation.id.in_(operation_ids)
        )
    )
    if target_count:
        db.execute(
            update(MetadataOpfQueueState)
            .where(MetadataOpfQueueState.id == QUEUE_STATE_ID)
            .values(
                pending_targets=func.max(
                    0, MetadataOpfQueueState.pending_targets - target_count
                ),
                updated_at=db_timestamp(),
            )
        )
    return target_count


def discard_relocated_writebacks(db: Session, change: SourceRelocation) -> int:
    """Discard legacy intents; frozen standard tasks validate their own source."""
    ids = tuple(
        db.scalars(
            select(MetadataWritebackOperation.id).where(
                MetadataWritebackOperation.book_id.in_(change.book_ids),
                ~select(MetadataStandardWriteTarget.operation_id)
                .join(
                    MetadataWritebackTarget,
                    MetadataWritebackTarget.id
                    == MetadataStandardWriteTarget.queue_target_id,
                )
                .where(
                    MetadataWritebackTarget.operation_id
                    == MetadataWritebackOperation.id
                )
                .exists(),
            )
        )
    )
    if (
        db.scalar(
            select(MetadataWritebackTarget.id)
            .where(
                MetadataWritebackTarget.operation_id.in_(ids),
                writeback_has_live_lease(
                    MetadataWritebackTarget.status,
                    MetadataWritebackTarget.lease_expires_at,
                    datetime.now(UTC),
                ),
            )
            .limit(1)
        )
        is not None
    ):
        raise RuntimeError("WRITEBACK_STILL_RUNNING")
    return discard_operations(db, ids)


def claim_next_preparation(
    db: Session,
    *,
    owner_id: str,
    now: datetime,
    lease_seconds: int = WRITEBACK_LEASE_SECONDS,
) -> dict[str, Any] | None:
    candidate_id = (
        select(MetadataWritebackPreparation.id)
        .where(
            active_book(MetadataWritebackPreparation.book_id),
            or_(
                (
                    (MetadataWritebackPreparation.status == "PENDING")
                    & or_(
                        MetadataWritebackPreparation.next_attempt_at.is_(None),
                        MetadataWritebackPreparation.next_attempt_at <= now,
                    )
                ),
                (
                    (MetadataWritebackPreparation.status == "RUNNING")
                    & (MetadataWritebackPreparation.lease_expires_at <= now)
                ),
            ),
        )
        .order_by(
            MetadataWritebackPreparation.created_at.asc(),
            MetadataWritebackPreparation.id.asc(),
        )
        .limit(1)
        .scalar_subquery()
    )
    row = db.execute(
        update(MetadataWritebackPreparation)
        .where(MetadataWritebackPreparation.id == candidate_id)
        .values(
            status="RUNNING",
            attempts=MetadataWritebackPreparation.attempts + 1,
            lease_owner_id=owner_id,
            lease_expires_at=now + timedelta(seconds=lease_seconds),
            updated_at=now,
        )
        .returning(
            MetadataWritebackPreparation.id,
            MetadataWritebackPreparation.operation_id,
            MetadataWritebackPreparation.book_id,
            MetadataWritebackPreparation.source_node_id,
            MetadataWritebackPreparation.resource_id,
            MetadataWritebackPreparation.source_revision,
            MetadataWritebackPreparation.snapshot_json,
            MetadataWritebackPreparation.attempts,
        )
    ).one_or_none()
    if row is None:
        return None
    library_root = db.scalar(
        select(Library.root_path)
        .join(LibraryBook, LibraryBook.library_id == Library.id)
        .where(LibraryBook.id == row.book_id)
    )
    if row.operation_id:
        db.execute(
            update(MetadataWritebackOperation)
            .where(MetadataWritebackOperation.id == row.operation_id)
            .values(status="RUNNING", updated_at=now)
        )
    return {
        "id": row.id,
        "operationId": row.operation_id,
        "bookId": row.book_id,
        "sourceNodeId": row.source_node_id,
        "resourceId": row.resource_id,
        "rootPath": library_root,
        "sourceRevision": row.source_revision,
        "snapshotJson": row.snapshot_json,
        "attempts": row.attempts,
        "leaseOwnerId": owner_id,
    }


def prepare_targets_from_snapshot(
    preparation: dict[str, Any],
) -> tuple[PreparedTargetInsert, ...]:
    """Perform path resolution and filesystem inspection without a transaction."""

    source_node_form = preparation.get("resourceId") is None
    parsed = json.loads(str(preparation["snapshotJson"]))
    resources = parsed.get("resources") if isinstance(parsed, dict) else None
    if not isinstance(resources, list):
        # This is an invalid persisted business snapshot, not a caller type error.
        raise ValueError("invalid writeback preparation snapshot")  # noqa: TRY004
    snapshot_has_root = bool(parsed.get("rootPath"))
    root_value = parsed.get("rootPath") or preparation.get("rootPath")
    root = (
        Path(root_value).expanduser().resolve()
        if isinstance(root_value, str) and root_value
        else None
    )

    def source_path(value: str) -> Path:
        path = Path(value).expanduser()
        if path.is_absolute() and not snapshot_has_root:
            return path.resolve()
        if root is None:
            raise ValueError("writeback source path has no library root")
        relative = parse_source_node_relative_path(value)
        if not isinstance(relative, SourceNodeRelativePath):
            raise ValueError("invalid library-relative writeback path")  # noqa: TRY004
        candidate = root / relative.value
        candidate.resolve().relative_to(root)
        return candidate

    operation_id = str(preparation["operationId"])
    targets: list[PreparedTargetInsert] = []
    seen: set[Path] = set()
    for raw_resource in resources:
        if not isinstance(raw_resource, dict):
            continue
        raw_payload = raw_resource.get("payload")
        payload_base = dict(raw_payload) if isinstance(raw_payload, dict) else {}
        raw_assets = raw_resource.get("assets")
        asset_values = raw_assets if isinstance(raw_assets, list) else []
        assets_by_path: dict[Path, dict[str, object]] = {}
        for raw_asset in asset_values:
            if not isinstance(raw_asset, dict) or not raw_asset.get("relativePath"):
                continue
            assets_by_path[source_path(str(raw_asset["relativePath"]))] = raw_asset
        sources: list[Path] = []
        raw_tasks = raw_resource.get("importTasks")
        tasks = raw_tasks if isinstance(raw_tasks, list) else []
        for raw_task in tasks:
            if not isinstance(raw_task, dict) or not raw_task.get("sourcePath"):
                continue
            task_path = source_path(str(raw_task["sourcePath"]))
            assets = raw_task.get("assetPaths")
            if task_path.is_dir() and isinstance(assets, list):
                sources.extend(source_path(str(path)) for path in assets)
            else:
                sources.append(task_path)
        if not sources:
            sources = list(assets_by_path)
        for target_path in sources:
            if source_node_form and not target_path.is_dir():
                raise ValueError(
                    "source-node OPF writeback requires a directory target"
                )
            if target_path in seen:
                continue
            seen.add(target_path)
            matching_asset = assets_by_path.get(target_path)
            try:
                target_stat = target_path.stat() if target_path.is_file() else None
            except OSError as error:
                capture_exception(error, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "modules.metadata.infrastructure.writeback_queue.prepare_targets_from_snapshot.failed",
                    error,
                )
                target_stat = None
            payload = {
                **payload_base,
                "sourceSize": (
                    matching_asset.get("size")
                    if matching_asset is not None
                    else target_stat.st_size
                    if target_stat
                    else None
                ),
                "sourceMtimeMs": (
                    matching_asset.get("mtimeMs")
                    if matching_asset is not None
                    else int(target_stat.st_mtime * 1000)
                    if target_stat
                    else None
                ),
            }
            targets.append(
                PreparedTargetInsert(
                    id=f"metadata_writeback_target_{uuid4().hex}",
                    operation_id=operation_id,
                    asset_id=(
                        str(matching_asset["id"])
                        if matching_asset is not None and matching_asset.get("id")
                        else None
                    ),
                    target_key=hashlib.sha256(
                        str(target_path).encode("utf-8")
                    ).hexdigest(),
                    source_path=str(target_path),
                    format=(
                        "DIRECTORY"
                        if source_node_form
                        else target_path.suffix.removeprefix(".") or "DIRECTORY"
                    ).upper(),
                    payload_json=json.dumps(payload, ensure_ascii=False),
                )
            )
    return tuple(targets)


def prepare_preparation_finalization(
    *,
    preparation_id: str,
    operation_id: str,
    owner_id: str,
    targets: tuple[PreparedTargetInsert, ...],
    max_pending_targets: int,
    now: datetime,
) -> PreparedPreparationFinalization:
    target_rows = tuple(
        {
            "id": target.id,
            "operation_id": target.operation_id,
            "asset_id": target.asset_id,
            "target_key": target.target_key,
            "source_path": target.source_path,
            "format": target.format,
            "payload_json": target.payload_json,
            "status": "PENDING",
            "attempts": 0,
            "written_fields_json": "[]",
            "created_at": now,
            "updated_at": now,
        }
        for target in targets
    )
    owned_query = select(MetadataWritebackPreparation.id).where(
        active_book(MetadataWritebackPreparation.book_id),
        MetadataWritebackPreparation.id == preparation_id,
        MetadataWritebackPreparation.operation_id == operation_id,
        MetadataWritebackPreparation.status == "RUNNING",
        MetadataWritebackPreparation.lease_owner_id == owner_id,
    )
    no_target_statements = (
        delete(MetadataWritebackPreparation).where(
            MetadataWritebackPreparation.id == preparation_id,
            MetadataWritebackPreparation.lease_owner_id == owner_id,
        ),
        delete(MetadataWritebackOperation).where(
            MetadataWritebackOperation.id == operation_id
        ),
        update(MetadataOpfQueueState)
        .where(MetadataOpfQueueState.id == QUEUE_STATE_ID)
        .values(
            pending_preparations=func.max(
                0, MetadataOpfQueueState.pending_preparations - 1
            ),
            updated_at=now,
        ),
    )
    reserve_statement = (
        _target_capacity_reservation(len(targets), max_pending_targets, now)
        if targets
        else None
    )
    deferred_statements = (
        update(MetadataWritebackPreparation)
        .where(
            MetadataWritebackPreparation.id == preparation_id,
            MetadataWritebackPreparation.status == "RUNNING",
            MetadataWritebackPreparation.lease_owner_id == owner_id,
        )
        .values(
            status="PENDING",
            next_attempt_at=now + timedelta(seconds=PREPARATION_DEFER_SECONDS),
            lease_owner_id=None,
            lease_expires_at=None,
            error_code="QUEUE_CAPACITY_DEFERRED",
            error_summary=None,
            updated_at=now,
        ),
        update(MetadataWritebackOperation)
        .where(MetadataWritebackOperation.id == operation_id)
        .values(status="PENDING", updated_at=now),
    )
    expanded_statements = tuple(
        insert(MetadataWritebackTarget).values(list(chunk))
        for chunk in sqlite_parameter_chunks(target_rows, parameters_per_row=12)
    ) + (
        update(MetadataWritebackOperation)
        .where(MetadataWritebackOperation.id == operation_id)
        .values(status="PENDING", total_targets=len(targets), updated_at=now),
    )
    delete_preparation_statement = (
        delete(MetadataWritebackPreparation).where(
            MetadataWritebackPreparation.id == preparation_id,
            MetadataWritebackPreparation.status == "RUNNING",
            MetadataWritebackPreparation.lease_owner_id == owner_id,
        )
        if targets
        else None
    )
    finish_statements = (
        update(MetadataOpfQueueState)
        .where(MetadataOpfQueueState.id == QUEUE_STATE_ID)
        .values(
            pending_preparations=func.max(
                0, MetadataOpfQueueState.pending_preparations - 1
            ),
            updated_at=now,
        ),
    )
    return PreparedPreparationFinalization(
        owned_query=owned_query,
        no_target_statements=no_target_statements,
        reserve_statement=reserve_statement,
        deferred_statements=deferred_statements,
        expanded_statements=expanded_statements,
        delete_preparation_statement=delete_preparation_statement,
        finish_statements=finish_statements,
    )


def finalize_preparation(
    db: Session,
    prepared: PreparedPreparationFinalization,
) -> str:
    """CAS-admit all targets, or defer without losing the durable intent."""

    if db.scalar(prepared.owned_query) is None:
        return "LEASE_LOST"
    if prepared.reserve_statement is None:
        for statement in prepared.no_target_statements:
            db.execute(statement)
        return "NO_TARGETS"
    reserved = cast(CursorResult[Any], db.execute(prepared.reserve_statement))
    if not reserved.rowcount:
        for statement in prepared.deferred_statements:
            db.execute(statement)
        return "DEFERRED"
    for statement in prepared.expanded_statements:
        db.execute(statement)
    if prepared.delete_preparation_statement is None:
        raise RuntimeError("writeback preparation delete statement missing")
    deleted = cast(CursorResult[Any], db.execute(prepared.delete_preparation_statement))
    if not deleted.rowcount:
        raise RuntimeError("writeback preparation lease was lost")
    for statement in prepared.finish_statements:
        db.execute(statement)
    return "EXPANDED"


def claim_next_target(
    db: Session,
    *,
    owner_id: str,
    now: datetime,
    lease_seconds: int = WRITEBACK_LEASE_SECONDS,
) -> dict[str, Any] | None:
    competing_queue = aliased(MetadataWritebackTarget)
    competing_operation = aliased(MetadataWritebackOperation)
    competing_book = aliased(LibraryBook)
    standard_busy = (
        select(MetadataStandardWriteTarget.queue_target_id)
        .where(
            MetadataStandardWriteTarget.queue_target_id == MetadataWritebackTarget.id,
            or_(
                select(LibraryImportTask.id)
                .where(
                    LibraryImportTask.library_id
                    == MetadataStandardWriteTarget.library_id,
                    LibraryImportTask.state == "RUNNING",
                )
                .exists(),
                select(competing_queue.id)
                .join(
                    competing_operation,
                    competing_operation.id == competing_queue.operation_id,
                )
                .join(competing_book, competing_book.id == competing_operation.book_id)
                .where(
                    competing_book.library_id == MetadataStandardWriteTarget.library_id,
                    competing_queue.id != MetadataWritebackTarget.id,
                    writeback_has_live_lease(
                        competing_queue.status, competing_queue.lease_expires_at, now
                    ),
                )
                .correlate(MetadataStandardWriteTarget, MetadataWritebackTarget)
                .exists(),
            ),
        )
        .exists()
    )
    candidate_id = (
        select(MetadataWritebackTarget.id)
        .where(
            select(MetadataWritebackOperation.id)
            .where(
                MetadataWritebackOperation.id == MetadataWritebackTarget.operation_id,
                active_book(MetadataWritebackOperation.book_id),
            )
            .exists(),
            ~standard_busy,
            or_(
                MetadataWritebackTarget.status.in_(("RUNNING", "PREPARED")),
                ~select(MetadataWritebackOperation.id)
                .join(LibraryBook, LibraryBook.id == MetadataWritebackOperation.book_id)
                .where(
                    MetadataWritebackOperation.id
                    == MetadataWritebackTarget.operation_id,
                    file_operation_blocks_library(LibraryBook.library_id, now),
                )
                .exists(),
            ),
            or_(
                (
                    (MetadataWritebackTarget.status == "PREPARED")
                    & or_(
                        MetadataWritebackTarget.lease_owner_id == owner_id,
                        MetadataWritebackTarget.lease_expires_at <= now,
                    )
                ),
                (
                    (MetadataWritebackTarget.status == "PENDING")
                    & or_(
                        MetadataWritebackTarget.next_attempt_at.is_(None),
                        MetadataWritebackTarget.next_attempt_at <= now,
                    )
                ),
                (
                    (MetadataWritebackTarget.status == "RUNNING")
                    & (MetadataWritebackTarget.lease_expires_at <= now)
                ),
            ),
        )
        .order_by(
            MetadataWritebackTarget.created_at.asc(),
            MetadataWritebackTarget.id.asc(),
        )
        .limit(1)
        .scalar_subquery()
    )
    row = db.execute(
        update(MetadataWritebackTarget)
        .where(MetadataWritebackTarget.id == candidate_id)
        .values(
            status=case(
                (MetadataWritebackTarget.status == "PENDING", "RUNNING"),
                else_=MetadataWritebackTarget.status,
            ),
            attempts=case(
                (
                    MetadataWritebackTarget.status.in_(("PENDING", "RUNNING")),
                    MetadataWritebackTarget.attempts + 1,
                ),
                else_=MetadataWritebackTarget.attempts,
            ),
            lease_owner_id=owner_id,
            lease_expires_at=now + timedelta(seconds=lease_seconds),
            updated_at=now,
        )
        .returning(
            MetadataWritebackTarget.id,
            MetadataWritebackTarget.operation_id,
            MetadataWritebackTarget.asset_id,
            MetadataWritebackTarget.source_path,
            MetadataWritebackTarget.format,
            MetadataWritebackTarget.payload_json,
            MetadataWritebackTarget.status,
            MetadataWritebackTarget.attempts,
            MetadataWritebackTarget.prepared_path,
            MetadataWritebackTarget.warning_code,
        )
    ).one_or_none()
    if row is None:
        return None
    db.execute(
        update(MetadataWritebackOperation)
        .where(MetadataWritebackOperation.id == row.operation_id)
        .values(status="RUNNING", updated_at=now)
    )
    return {
        "id": row.id,
        "operationId": row.operation_id,
        "assetId": row.asset_id,
        "sourcePath": row.source_path,
        "format": row.format,
        "payloadJson": row.payload_json,
        "status": row.status,
        "attempts": row.attempts,
        "preparedPath": row.prepared_path,
        "warningCode": row.warning_code,
        "leaseOwnerId": owner_id,
    }


def decode_claimed_target(target: dict[str, Any]) -> dict[str, Any]:
    payload = json.loads(str(target.get("payloadJson") or "{}"))
    return {key: value for key, value in target.items() if key != "payloadJson"} | {
        "payload": payload if isinstance(payload, dict) else {}
    }


def recover_interrupted_targets(db: Session, *, now: datetime) -> int:
    recovered_count = int(
        db.scalar(
            select(func.count()).where(
                MetadataWritebackTarget.status == "RUNNING",
                MetadataWritebackTarget.lease_expires_at <= now,
            )
        )
        or 0
    )
    db.execute(
        update(MetadataWritebackTarget)
        .where(
            MetadataWritebackTarget.status == "RUNNING",
            MetadataWritebackTarget.lease_expires_at <= now,
        )
        .values(
            status="PENDING",
            next_attempt_at=None,
            lease_owner_id=None,
            lease_expires_at=None,
            updated_at=now,
        )
    )
    db.execute(
        update(MetadataWritebackOperation)
        .where(
            MetadataWritebackOperation.status == "RUNNING",
            MetadataWritebackOperation.id.in_(
                select(MetadataWritebackTarget.operation_id).where(
                    MetadataWritebackTarget.status == "PENDING"
                )
            ),
        )
        .values(status="PENDING", updated_at=now)
    )
    reconcile_queue_state(db, now=now)
    return recovered_count


def mark_prepared(
    db: Session,
    target_id: str,
    *,
    owner_id: str,
    prepared_path: str,
    warning_code: str | None,
    now: datetime,
) -> bool:
    result = cast(
        CursorResult[Any],
        db.execute(
            update(MetadataWritebackTarget)
            .where(
                MetadataWritebackTarget.id == target_id,
                MetadataWritebackTarget.status == "RUNNING",
                MetadataWritebackTarget.lease_owner_id == owner_id,
                select(MetadataWritebackOperation.id)
                .where(
                    MetadataWritebackOperation.id
                    == MetadataWritebackTarget.operation_id,
                    active_book(MetadataWritebackOperation.book_id),
                )
                .exists(),
            )
            .values(
                status="PREPARED",
                prepared_path=prepared_path,
                warning_code=warning_code,
                lease_expires_at=now + timedelta(seconds=WRITEBACK_LEASE_SECONDS),
                updated_at=now,
            )
        ),
    )
    return bool(result.rowcount)


def _release_target(
    db: Session,
    *,
    target_id: str,
    operation_id: str,
    owner_id: str,
    now: datetime,
) -> bool:
    result = cast(
        CursorResult[Any],
        db.execute(
            delete(MetadataWritebackTarget).where(
                MetadataWritebackTarget.id == target_id,
                MetadataWritebackTarget.lease_owner_id == owner_id,
            )
        ),
    )
    if not result.rowcount:
        return False
    db.execute(
        update(MetadataOpfQueueState)
        .where(
            MetadataOpfQueueState.id == QUEUE_STATE_ID,
            MetadataOpfQueueState.pending_targets > 0,
        )
        .values(
            pending_targets=MetadataOpfQueueState.pending_targets - 1,
            updated_at=now,
        )
    )
    db.flush()
    remaining = db.scalar(
        select(func.count()).where(MetadataWritebackTarget.operation_id == operation_id)
    )
    if not remaining:
        db.execute(
            delete(MetadataWritebackOperation).where(
                MetadataWritebackOperation.id == operation_id
            )
        )
    return True


def complete_target(
    db: Session,
    target_id: str,
    *,
    owner_id: str,
    written_fields: tuple[str, ...],
    size_bytes: int | None,
    mtime_ms: int | None,
    warning_code: str | None = None,
    now: datetime,
) -> bool:
    row = db.execute(
        select(
            MetadataWritebackTarget.operation_id,
            MetadataWritebackTarget.asset_id,
        ).where(
            select(MetadataWritebackOperation.id)
            .where(
                MetadataWritebackOperation.id == MetadataWritebackTarget.operation_id,
                active_book(MetadataWritebackOperation.book_id),
            )
            .exists(),
            MetadataWritebackTarget.id == target_id,
            MetadataWritebackTarget.lease_owner_id == owner_id,
        )
    ).one_or_none()
    if row is None:
        return False
    if row.asset_id and size_bytes is not None and mtime_ms is not None:
        db.execute(
            update(LibraryResourceAsset)
            .where(LibraryResourceAsset.id == row.asset_id)
            .values(updated_at=now)
        )
    return _release_target(
        db,
        target_id=target_id,
        operation_id=str(row.operation_id),
        owner_id=owner_id,
        now=now,
    )


def lock_target_for_publication(
    db: Session,
    target_id: str,
    owner_id: str,
    *,
    now: datetime,
) -> bool:
    """Serialize the final file rename with library removal."""
    result = db.execute(
        update(MetadataWritebackTarget)
        .where(
            MetadataWritebackTarget.id == target_id,
            MetadataWritebackTarget.lease_owner_id == owner_id,
            MetadataWritebackTarget.status == "PREPARED",
            select(MetadataWritebackOperation.id)
            .where(
                MetadataWritebackOperation.id == MetadataWritebackTarget.operation_id,
                active_book(MetadataWritebackOperation.book_id),
            )
            .exists(),
        )
        .values(updated_at=now)
    )
    return bool(cast(CursorResult[Any], result).rowcount)


def fail_target(
    db: Session,
    target_id: str,
    *,
    owner_id: str,
    code: str,
    summary: str,
    now: datetime,
) -> bool:
    del code, summary
    operation_id = db.scalar(
        select(MetadataWritebackTarget.operation_id).where(
            MetadataWritebackTarget.id == target_id,
            MetadataWritebackTarget.lease_owner_id == owner_id,
        )
    )
    if operation_id is None:
        return False
    return _release_target(
        db,
        target_id=target_id,
        operation_id=operation_id,
        owner_id=owner_id,
        now=now,
    )


def reconcile_queue_state(db: Session, *, now: datetime) -> int:
    active_count = int(
        db.scalar(select(func.count()).select_from(MetadataWritebackTarget)) or 0
    )
    preparation_count = int(
        db.scalar(select(func.count()).select_from(MetadataWritebackPreparation)) or 0
    )
    db.execute(
        sqlite_insert(MetadataOpfQueueState)
        .values(
            id=QUEUE_STATE_ID,
            pending_targets=active_count,
            pending_preparations=preparation_count,
            updated_at=now,
        )
        .on_conflict_do_update(
            index_elements=[MetadataOpfQueueState.id],
            set_={
                MetadataOpfQueueState.pending_targets: active_count,
                MetadataOpfQueueState.pending_preparations: preparation_count,
                MetadataOpfQueueState.updated_at: now,
            },
        )
    )
    return active_count


def prepare_terminal_history_cleanup(
    db: Session,
    *,
    batch_size: int = 1_000,
) -> PreparedTerminalHistoryCleanup:
    terminal_ids = list(
        db.scalars(
            select(MetadataWritebackTarget.id)
            .where(MetadataWritebackTarget.status.in_(("COMPLETED", "WARNING")))
            .order_by(MetadataWritebackTarget.created_at.asc())
            .limit(batch_size)
        ).all()
    )
    statements: list[Executable] = []
    if terminal_ids:
        statements.append(
            delete(MetadataWritebackTarget).where(
                MetadataWritebackTarget.id.in_(terminal_ids)
            )
        )
    orphan_operation_ids = list(
        db.scalars(
            select(MetadataWritebackOperation.id)
            .outerjoin(
                MetadataWritebackTarget,
                MetadataWritebackTarget.operation_id == MetadataWritebackOperation.id,
            )
            .where(
                MetadataWritebackTarget.id.is_(None),
                MetadataWritebackOperation.status.in_(("COMPLETED", "WARNING")),
                ~select(MetadataWritebackPreparation.id)
                .where(
                    MetadataWritebackPreparation.operation_id
                    == MetadataWritebackOperation.id
                )
                .exists(),
            )
            .limit(batch_size)
        ).all()
    )
    if orphan_operation_ids:
        statements.append(
            delete(MetadataWritebackOperation).where(
                MetadataWritebackOperation.id.in_(orphan_operation_ids)
            )
        )
    cleaned = len(terminal_ids) + len(orphan_operation_ids)
    if cleaned:
        active_count = int(
            db.scalar(
                select(func.count())
                .select_from(MetadataWritebackTarget)
                .where(MetadataWritebackTarget.id.not_in(terminal_ids))
            )
            or 0
        )
        preparation_count = int(
            db.scalar(select(func.count()).select_from(MetadataWritebackPreparation))
            or 0
        )
        now = db_timestamp()
        state_statement = sqlite_insert(MetadataOpfQueueState).values(
            id=QUEUE_STATE_ID,
            pending_targets=active_count,
            pending_preparations=preparation_count,
            updated_at=now,
        )
        statements.append(
            state_statement.on_conflict_do_update(
                index_elements=[MetadataOpfQueueState.id],
                set_={
                    MetadataOpfQueueState.pending_targets: active_count,
                    MetadataOpfQueueState.pending_preparations: preparation_count,
                    MetadataOpfQueueState.updated_at: now,
                },
            )
        )
    return PreparedTerminalHistoryCleanup(
        statements=tuple(statements),
        cleaned=cleaned,
    )


def write_prepared_terminal_history_cleanup(
    db: Session,
    prepared: PreparedTerminalHistoryCleanup,
) -> int:
    for statement in prepared.statements:
        db.execute(statement)
    return prepared.cleaned


def cleanup_terminal_history(db: Session, *, batch_size: int = 1_000) -> int:
    prepared = prepare_terminal_history_cleanup(db, batch_size=batch_size)
    return write_prepared_terminal_history_cleanup(db, prepared)


def queue_status(db: Session, *, capacity: int) -> dict[str, int | float]:
    row = db.execute(
        select(
            MetadataOpfQueueState.pending_targets,
            MetadataOpfQueueState.pending_preparations,
        ).where(MetadataOpfQueueState.id == QUEUE_STATE_ID)
    ).one_or_none()
    pending = int(row.pending_targets) if row else 0
    pending_preparations = int(row.pending_preparations) if row else 0
    return {
        "pendingTargets": pending,
        "pendingPreparations": pending_preparations,
        "capacity": capacity,
        "utilization": pending / capacity if capacity else 0.0,
    }
