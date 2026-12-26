"""ORM persistence for library metadata operation snapshots."""

from __future__ import annotations

import json
from collections.abc import Iterable, Iterator
from dataclasses import dataclass
from datetime import datetime, timedelta
from itertools import groupby, islice
from typing import Any, TypeVar
from uuid import uuid4

from sqlalchemy import Table, delete, insert, or_, select, update
from sqlalchemy import inspect as sa_inspect
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.orm import Session
from sqlalchemy.orm.exc import StaleDataError

from app.core.exception_diagnostics import capture_exception
from app.models import (
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryOperation,
    LibraryReadableResourceFacet,
    LibraryReadableResourceMetadata,
)
from app.modules.library.application.resource_commands import OperationSummary
from app.modules.library.infrastructure.books import entity_record

_SNAPSHOT_MODELS: dict[str, type] = {
    model.__tablename__: model
    for model in (
        LibraryFacet,
        LibraryBookFacet,
        LibraryReadableResourceFacet,
    )
}


def _json(value: object) -> str:
    return json.dumps(value, ensure_ascii=False, default=str)


@dataclass(frozen=True, slots=True)
class PreparedOperationWrite:
    row: dict[str, Any]
    record: dict[str, Any]


def prepare_operation_write(
    *,
    user_id: str | None,
    action: str,
    target_type: str,
    target_id: str | None,
    summary: str,
    payload: dict[str, Any],
    inverse: dict[str, Any],
    now: datetime,
    undoable: bool = True,
) -> PreparedOperationWrite:
    operation_id = f"op_{uuid4().hex}"
    expires_at = now + timedelta(days=7)
    status = "COMPLETED" if undoable else "FINALIZED"
    payload_json = _json(payload)
    inverse_json = _json(inverse)
    return PreparedOperationWrite(
        row={
            "id": operation_id,
            "user_id": user_id,
            "action": action,
            "status": status,
            "target_type": target_type,
            "target_id": target_id,
            "summary": summary,
            "payload_json": payload_json,
            "inverse_json": inverse_json,
            "expires_at": expires_at if undoable else None,
            "created_at": now,
            "updated_at": now,
        },
        record={
            "id": operation_id,
            "userId": user_id,
            "action": action,
            "status": status,
            "targetType": target_type,
            "targetId": target_id,
            "summary": summary,
            "payloadJson": payload_json,
            "inverseJson": inverse_json,
            "expiresAt": expires_at if undoable else None,
            "createdAt": now,
            "updatedAt": now,
        },
    )


def write_prepared_operation(db: Session, prepared: PreparedOperationWrite) -> None:
    db.execute(insert(LibraryOperation), [prepared.row])


def create_operation(
    db: Session,
    *,
    user_id: str | None,
    action: str,
    target_type: str,
    target_id: str | None,
    summary: str,
    payload: dict[str, Any],
    inverse: dict[str, Any],
    now: datetime,
    undoable: bool = True,
) -> dict[str, Any]:
    prepared = prepare_operation_write(
        user_id=user_id,
        action=action,
        target_type=target_type,
        target_id=target_id,
        summary=summary,
        payload=payload,
        inverse=inverse,
        now=now,
        undoable=undoable,
    )
    write_prepared_operation(db, prepared)
    return prepared.record


def operation_summary(operation: dict[str, Any]) -> OperationSummary:
    expires_at = operation.get("expiresAt")
    if expires_at is not None and not isinstance(expires_at, datetime):
        raise TypeError("Operation expiry is invalid")
    now = datetime.now(expires_at.tzinfo) if isinstance(expires_at, datetime) else None
    undo_available = (
        str(operation.get("status") or "") == "COMPLETED"
        and isinstance(expires_at, datetime)
        and now is not None
        and expires_at >= now
    )
    return OperationSummary(
        id=str(operation["id"]),
        action=str(operation["action"]),
        status=str(operation["status"]),
        summary=str(operation["summary"]),
        expires_at=expires_at,
        undo_available=undo_available,
    )


def get_operation(db: Session, operation_id: str) -> dict[str, Any] | None:
    operation = db.get(LibraryOperation, operation_id)
    return entity_record(operation) if operation is not None else None


def list_operations_for_user(
    db: Session,
    user_id: str,
    *,
    limit: int = 100,
) -> list[dict[str, Any]]:
    rows = db.scalars(
        select(LibraryOperation)
        .where(
            or_(
                LibraryOperation.user_id == user_id,
                LibraryOperation.user_id.is_(None),
            )
        )
        .order_by(LibraryOperation.created_at.desc(), LibraryOperation.id.desc())
        .limit(limit)
    ).all()
    return [entity_record(row) for row in rows]


def mark_operation_undone(db: Session, *, operation_id: str, now: datetime) -> bool:
    result = db.execute(
        update(LibraryOperation)
        .where(
            LibraryOperation.id == operation_id,
            LibraryOperation.status == "COMPLETED",
        )
        .values(status="UNDONE", undone_at=now, updated_at=now)
    )
    return getattr(result, "rowcount", 0) == 1


_T = TypeVar("_T")


def operation_batches(rows: Iterable[_T]) -> Iterator[list[_T]]:
    """Bound IN parameters and write buffers within the caller's transaction."""
    iterator = iter(rows)
    while batch := list(islice(iterator, 500)):
        yield batch


def insert_snapshots(db: Session, table: str, rows: list[dict[str, Any]]) -> None:
    if not rows:
        return
    model = _SNAPSHOT_MODELS.get(table)
    if model is None:
        raise ValueError(f"Unsupported snapshot table: {table}")
    # Snapshot keys are database column names. Only update fields actually present
    # in each snapshot, including when undoing records from an earlier version.
    target: Table = sa_inspect(model, raiseerr=True).local_table
    columns = set(target.c.keys())
    for keys, entries in groupby(rows, key=lambda row: frozenset(row) & columns):
        if not keys:
            continue
        statement = sqlite_insert(target)
        updates = {
            key: statement.excluded[key]
            for key in keys
            if not target.c[key].primary_key
        }
        if updates:
            statement = statement.on_conflict_do_update(
                index_elements=target.primary_key.columns, set_=updates
            )
        else:
            statement = statement.on_conflict_do_nothing(
                index_elements=target.primary_key.columns
            )
        for batch in operation_batches(entries):
            db.execute(statement, [{key: row[key] for key in keys} for row in batch])


def _book_restore_values(row: dict[str, Any]) -> tuple[str, dict[str, Any]]:
    """Restore category-owned fields without touching directory topology identity."""

    book_id = str(row.get("id") or row.get("bookId") or "")
    if not book_id:
        raise ValueError("Book metadata snapshot is missing its id")
    field_map = {
        "title": "title",
        "normalizedTitle": "normalized_title",
        "author": "author",
        "normalizedAuthor": "normalized_author",
        "description": "description",
        "seriesName": "series_name",
        "seriesIndex": "series_index",
        "coverPath": "cover_path",
        "coverStatus": "cover_status",
        "metadataQuality": "metadata_quality",
        "publicationStatus": "publication_status",
        "trackingStatus": "tracking_status",
        "protectedFields": "protected_fields",
        "generatedFields": "generated_fields",
        "updatedAt": "updated_at",
    }
    values = {
        attribute: row[column]
        for column, attribute in field_map.items()
        if column in row
    }
    if not values:
        raise ValueError("Book metadata snapshot has no fields")
    return book_id, values


def _resource_restore_values(row: dict[str, Any]) -> dict[str, Any]:
    """Restore Resource metadata without touching source-tree identity."""

    resource_id = str(row.get("id") or row.get("resourceId") or "")
    if not resource_id:
        raise ValueError("Resource metadata snapshot is missing its id")
    field_map = {
        "title": "title",
        "description": "description",
        "publisher": "publisher",
        "language": "language",
        "subtitle": "subtitle",
        "publishedPartial": "published_partial",
        "publishedAt": "published_at",
        "identifier": "identifier",
        "isbn": "isbn",
        "pageCount": "page_count",
        "chapterCount": "chapter_count",
        "durationMs": "duration_ms",
        "trackCount": "track_count",
        "narrator": "narrator",
        "abridged": "abridged",
        "resourceIndex": "resource_index",
        "coverPath": "cover_path",
        "coverStatus": "cover_status",
        "updatedAt": "updated_at",
    }
    values = {
        attribute: row[column]
        for column, attribute in field_map.items()
        if column in row
    }
    if not values:
        raise ValueError("Resource metadata snapshot has no fields")
    return {"resource_id": resource_id, **values}


def write_book_metadata(
    db: Session, changes: Iterable[tuple[str, dict[str, Any]]]
) -> None:
    """Use one indexed UPDATE per uniform batch, preserving per-book overrides."""
    model = LibraryBookMetadata
    for batch in operation_batches(changes):
        fields = batch[0][1]
        if all(values == fields for _, values in batch):
            result = db.execute(
                update(model)
                .where(model.book_id.in_([key for key, _ in batch]))
                .values(**fields)
            )
            if getattr(result, "rowcount", 0) != len(batch):
                raise ValueError("Book metadata snapshot target does not exist")
        else:
            try:
                db.execute(
                    update(model),
                    [{"book_id": key, **values} for key, values in batch],
                )
            except StaleDataError as error:
                capture_exception(error)
                raise ValueError(
                    "Book metadata snapshot target does not exist"
                ) from error


def restore_book_metadata(db: Session, rows: list[dict[str, Any]]) -> None:
    write_book_metadata(db, map(_book_restore_values, rows))


def restore_resource_metadata(db: Session, rows: list[dict[str, Any]]) -> None:
    try:
        for batch in operation_batches(map(_resource_restore_values, rows)):
            db.execute(update(LibraryReadableResourceMetadata), batch)
    except StaleDataError as error:
        capture_exception(error)
        raise ValueError("Resource metadata snapshot target does not exist") from error


def delete_book_facets_for_book(db: Session, book_id: str) -> None:
    db.execute(delete(LibraryBookFacet).where(LibraryBookFacet.book_id == book_id))


def delete_resource_facets_for_resource(db: Session, resource_id: str) -> None:
    db.execute(
        delete(LibraryReadableResourceFacet).where(
            LibraryReadableResourceFacet.resource_id == resource_id
        )
    )
