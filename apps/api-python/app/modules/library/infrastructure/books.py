"""Book persistence projections for the Library capability."""

from __future__ import annotations

import json
from collections.abc import Collection
from dataclasses import dataclass
from datetime import datetime
from typing import Any

from sqlalchemy import (
    ColumnElement,
    Select,
    String,
    column,
    func,
    select,
    update,
)
from sqlalchemy import inspect as sa_inspect
from sqlalchemy.orm import InstrumentedAttribute, Session
from sqlalchemy.sql import visitors
from sqlalchemy.sql.elements import ClauseElement
from sqlalchemy.sql.selectable import CTE, ScalarSelect, SelectBase
from sqlalchemy.sql.util import ClauseAdapter

from app.models import (
    LibraryBook,
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryImportTask,
    LibraryReadableResource,
    LibraryResourceAsset,
    book_search_index,
)
from app.modules.library.application.metadata_ownership import protect_fields
from app.modules.library.domain.facets import normalize_facet_name
from app.modules.library.infrastructure.book_covers import SqlAlchemyBookCoverQueries

STATUS_RANK = {"UNREAD": 0, "READING": 1, "FINISHED": 2}


def _needs_outer_metadata(expression: ClauseElement) -> bool:
    if isinstance(expression, (SelectBase, ScalarSelect)):
        return False
    if getattr(expression, "table", None) is LibraryBookMetadata.__table__:
        return True
    return any(_needs_outer_metadata(child) for child in expression.get_children())


def book_ids_statement(
    predicates: Collection[ColumnElement[bool]],
    order: Collection[ColumnElement[Any]] = (),
    *,
    candidates: Select[tuple[str]] | None = None,
) -> Select[tuple[str]]:
    """Filter/count/page identities without hydrating unrelated metadata rows."""
    if candidates is None:
        statement = select(LibraryBook.id).where(*predicates)
    else:
        selected = selected_book_ids_statement(candidates, predicates)
        if not order:
            return select(selected.c.id)
        statement = (
            select(LibraryBook.id)
            .select_from(selected)
            .join(LibraryBook, LibraryBook.id == selected.c.id)
        )

    needs_metadata = any(
        _needs_outer_metadata(expression)
        for expression in ((*predicates, *order) if candidates is None else order)
    )
    if needs_metadata:
        statement = statement.outerjoin(
            LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id
        )
    return statement.order_by(*order)


def selected_book_ids_statement(
    book_ids: Collection[str] | Select[tuple[str]],
    predicates: Collection[ColumnElement[bool]],
    *,
    order_date: InstrumentedAttribute[datetime] | None = None,
) -> CTE:
    """Recheck scope per supplied identity without scanning a library index."""
    if isinstance(book_ids, Select):
        source = book_ids.subquery()
        identities = select(source.c[0].label("id")).order_by(source.c[0])
        # SQLite 3.40 drops a bare ORDER BY in this joined CTE. Group FTS
        # hits so adjacent lookups share pages of the identity index. The
        # short-term metadata cover already yields IDs in bookId order.
        if source.c[0].shares_lineage(book_search_index.c.bookId):
            identities = identities.group_by(source.c[0])
        selected = identities.cte("selected_book_ids").prefix_with("MATERIALIZED")
    else:
        # A page of VALUES rows disables SQLAlchemy's compilation cache for
        # the whole authorization query. Bind the same unique IDs as one
        # array so different page lengths reuse the statement, never its rows.
        ids = func.json_each(json.dumps(list(dict.fromkeys(book_ids)))).table_valued(
            column("value", String())
        )
        selected = select(ids.c.value.label("id")).cte("selected_book_ids")
    # Materialize only referenced identity fields before applying scope filters.
    # SQLite 3.40 otherwise prefers the unique primary-key index (heap fetches)
    # or a library/date scan despite the available covering identity index.
    table = LibraryBook.__table__
    fields = {"id": table.c.id}
    for predicate in predicates:
        for expression in visitors.iterate(predicate):
            if getattr(expression, "table", None) is table:
                key = getattr(expression, "key", None)
                if isinstance(key, str) and key in table.c:
                    fields[key] = table.c[key]
    projection = select(*fields.values())
    if order_date is not None:
        projection = projection.add_columns(order_date.label("ordered_at"))
    scoped = (
        projection.select_from(selected)
        .join(
            LibraryBook,
            LibraryBook.id.between(selected.c.id, selected.c.id),
        )
        .cte("selected_book_scope")
        .prefix_with("MATERIALIZED")
    )
    adapter = ClauseAdapter(scoped)
    query = select(scoped.c.id)
    if order_date is not None:
        query = query.add_columns(scoped.c.ordered_at)
    if any(_needs_outer_metadata(predicate) for predicate in predicates):
        query = query.outerjoin(
            LibraryBookMetadata, LibraryBookMetadata.book_id == scoped.c.id
        )
    return query.where(*(adapter.traverse(predicate) for predicate in predicates)).cte(
        "authorized_selected_books"
    )


@dataclass(frozen=True, slots=True)
class ResourceImportSummary:
    ready: int = 0
    pending: int = 0
    failed: int = 0
    failed_files: int = 0

    def as_record(self) -> dict[str, int]:
        return {
            "ready": self.ready,
            "pending": self.pending,
            "failed": self.failed,
            "failedFiles": self.failed_files,
        }


def resource_import_summaries(
    db: Session,
    book_ids: Collection[str],
) -> dict[str, ResourceImportSummary]:
    """Count enabled resources for an already-authorized page of Books."""

    normalized_ids = tuple(dict.fromkeys(str(book_id) for book_id in book_ids))
    if not normalized_ids:
        return {}
    counts: dict[str, dict[str, int]] = {
        book_id: {"READY": 0, "PENDING": 0, "FAILED": 0} for book_id in normalized_ids
    }
    standard_books: set[str] = set()
    directory_books: set[str] = set()
    rows = db.execute(
        select(
            LibraryReadableResource.book_id,
            LibraryReadableResource.import_state,
            LibraryReadableResource.format.label("source_format"),
            func.count().label("resource_count"),
        )
        .where(
            LibraryReadableResource.book_id.in_(normalized_ids),
            LibraryReadableResource.enablement_state == "ENABLED",
        )
        .group_by(
            LibraryReadableResource.book_id,
            LibraryReadableResource.import_state,
            LibraryReadableResource.format,
        )
    ).all()
    for row in rows:
        state = str(row.import_state)
        if state in counts[str(row.book_id)]:
            counts[str(row.book_id)][state] += int(row.resource_count or 0)
        if row.source_format in {"IMAGE_DIR", "AUDIOBOOK_DIR"}:
            directory_books.add(str(row.book_id))
        else:
            standard_books.add(str(row.book_id))
    failed_files: dict[str, int] = {}
    if standard_books:
        failed_files.update(
            {
                str(book_id): int(count)
                for book_id, count in db.execute(
                    select(
                        LibraryReadableResource.book_id,
                        func.count(LibraryImportTask.id),
                    )
                    .join(
                        LibraryImportTask,
                        LibraryImportTask.resource_id == LibraryReadableResource.id,
                    )
                    .where(
                        LibraryReadableResource.book_id.in_(standard_books),
                        LibraryReadableResource.enablement_state == "ENABLED",
                        LibraryImportTask.kind.in_(("IMPORT_ASSET", "IMPORT_RESOURCE")),
                        LibraryReadableResource.format.not_in(
                            ("IMAGE_DIR", "AUDIOBOOK_DIR")
                        ),
                        LibraryImportTask.state == "FAILED",
                    )
                    .group_by(LibraryReadableResource.book_id)
                ).all()
            }
        )
    if directory_books:
        asset_failures = db.execute(
            select(LibraryReadableResource.book_id, func.count(LibraryResourceAsset.id))
            .join(
                LibraryResourceAsset,
                LibraryResourceAsset.resource_id == LibraryReadableResource.id,
            )
            .where(
                LibraryReadableResource.book_id.in_(directory_books),
                LibraryReadableResource.enablement_state == "ENABLED",
                LibraryReadableResource.format.in_(("IMAGE_DIR", "AUDIOBOOK_DIR")),
                LibraryResourceAsset.import_state == "FAILED",
            )
            .group_by(LibraryReadableResource.book_id)
        ).all()
        for book_id, count in asset_failures:
            failed_files[book_id] = failed_files.get(book_id, 0) + count
    return {
        book_id: ResourceImportSummary(
            ready=state_counts["READY"],
            pending=state_counts["PENDING"],
            failed=state_counts["FAILED"],
            failed_files=failed_files.get(book_id, 0),
        )
        for book_id, state_counts in counts.items()
    }


def entity_record(entity: object) -> dict[str, Any]:
    """Return an ORM row as a transport-neutral column record."""

    mapper = sa_inspect(entity, raiseerr=True).mapper
    return {
        prop.columns[0].name: getattr(entity, prop.key) for prop in mapper.column_attrs
    }


def _book_record(
    book: LibraryBook,
    metadata: LibraryBookMetadata | None,
    effective_cover_path: str | None = None,
    resource_import_summary: ResourceImportSummary | None = None,
    tags: Collection[str] = (),
) -> dict[str, Any]:
    cover_path = effective_cover_path or (metadata.cover_path if metadata else None)
    import_summary = resource_import_summary or ResourceImportSummary()
    return {
        "id": book.id,
        "libraryId": book.library_id,
        "sourceNodeId": book.source_node_id,
        "visibilityState": book.visibility_state,
        "curationState": book.curation_state,
        "createdAt": book.created_at,
        "updatedAt": book.updated_at,
        "title": metadata.title if metadata else "",
        "author": metadata.author if metadata else None,
        "description": metadata.description if metadata else None,
        "generatedFields": sorted(
            set(json.loads(metadata.generated_fields or "[]"))
            - set(json.loads(metadata.protected_fields or "[]"))
        )
        if metadata
        else [],
        "externalEntries": metadata.external_entries if metadata else [],
        "seriesName": metadata.series_name if metadata else None,
        "seriesIndex": metadata.series_index if metadata else None,
        "tags": list(tags),
        "coverPath": cover_path,
        "coverStatus": "READY"
        if effective_cover_path
        else (metadata.cover_status if metadata else "PENDING"),
        "metadataQuality": metadata.metadata_quality if metadata else 0,
        "metadataState": metadata.metadata_state if metadata else "WAITING_IMPORT",
        "metadataPending": metadata.metadata_pending if metadata else False,
        "publicationStatus": metadata.publication_status if metadata else "UNKNOWN",
        "trackingStatus": metadata.tracking_status if metadata else "NOT_TRACKING",
        "resourceImportSummary": import_summary.as_record(),
    }


def _book_statement(book_ids: str | Collection[str] | None = None):
    statement = select(LibraryBook, LibraryBookMetadata).outerjoin(
        LibraryBookMetadata,
        LibraryBookMetadata.book_id == LibraryBook.id,
    )
    if isinstance(book_ids, str):
        statement = statement.where(LibraryBook.id == book_ids)
    elif book_ids is not None:
        statement = statement.where(LibraryBook.id.in_(book_ids))
    return statement


def _tag_names_by_book(
    db: Session,
    book_ids: Collection[str],
) -> dict[str, tuple[str, ...]]:
    unique_book_ids = tuple(dict.fromkeys(str(book_id) for book_id in book_ids))
    result: dict[str, list[str]] = {book_id: [] for book_id in unique_book_ids}
    if not unique_book_ids:
        return {}
    rows = db.execute(
        select(LibraryBookFacet.book_id, LibraryFacet.name)
        .join(LibraryFacet, LibraryFacet.id == LibraryBookFacet.facet_id)
        .where(
            LibraryBookFacet.book_id.in_(unique_book_ids),
            LibraryFacet.kind == "TAG",
        )
        .order_by(
            LibraryBookFacet.book_id.asc(),
            LibraryBookFacet.sort_order.asc(),
            LibraryFacet.id.asc(),
        )
    ).all()
    for book_id, name in rows:
        result[str(book_id)].append(str(name))
    return {book_id: tuple(names) for book_id, names in result.items()}


def get_visible_book(db: Session, book_id: str) -> dict[str, Any] | None:
    row = db.execute(
        _book_statement(book_id).where(LibraryBook.visibility_state == "VISIBLE")
    ).first()
    if row is None:
        return None
    cover_path = SqlAlchemyBookCoverQueries(db).preferred_paths((book_id,)).get(book_id)
    import_summary = resource_import_summaries(db, (book_id,))[book_id]
    tags = _tag_names_by_book(db, (book_id,))[book_id]
    return _book_record(row[0], row[1], cover_path, import_summary, tags)


def get_book(db: Session, book_id: str) -> dict[str, Any] | None:
    row = db.execute(_book_statement(book_id)).first()
    if row is None:
        return None
    cover_path = SqlAlchemyBookCoverQueries(db).preferred_paths((book_id,)).get(book_id)
    import_summary = resource_import_summaries(db, (book_id,))[book_id]
    tags = _tag_names_by_book(db, (book_id,))[book_id]
    return _book_record(row[0], row[1], cover_path, import_summary, tags)


def list_books_by_ids(
    db: Session,
    book_ids: tuple[str, ...] | list[str],
) -> list[dict[str, Any]]:
    if not book_ids:
        return []
    rows = db.execute(_book_statement(book_ids)).all()
    cover_paths = SqlAlchemyBookCoverQueries(db).preferred_paths(tuple(book_ids))
    import_summaries = resource_import_summaries(db, book_ids)
    tags_by_book = _tag_names_by_book(db, book_ids)
    by_id = {
        str(row[0].id): _book_record(
            row[0],
            row[1],
            cover_paths.get(str(row[0].id)),
            import_summaries[str(row[0].id)],
            tags_by_book[str(row[0].id)],
        )
        for row in rows
    }
    return [by_id[book_id] for book_id in book_ids if book_id in by_id]


def _metadata_values(values: dict[str, Any]) -> dict[str, Any]:
    aliases = {
        "seriesName": "series_name",
        "seriesIndex": "series_index",
        "coverPath": "cover_path",
        "coverStatus": "cover_status",
        "metadataQuality": "metadata_quality",
        "publicationStatus": "publication_status",
        "trackingStatus": "tracking_status",
    }
    allowed = {
        "title",
        "author",
        "normalized_author",
        "description",
        "series_name",
        "series_index",
        "cover_path",
        "cover_status",
        "metadata_quality",
        "publication_status",
        "tracking_status",
    }
    return {
        aliases.get(key, key): value
        for key, value in values.items()
        if aliases.get(key, key) in allowed
    }


def update_book_fields(
    db: Session,
    book_id: str,
    values: dict[str, Any],
) -> dict[str, Any] | None:
    book_values = {
        "visibility_state": values.get(
            "visibility_state", values.get("visibilityState")
        ),
        "curation_state": values.get("curation_state", values.get("curationState")),
    }
    book_values = {
        key: value for key, value in book_values.items() if value is not None
    }
    if book_values:
        db.execute(
            update(LibraryBook).where(LibraryBook.id == book_id).values(**book_values)
        )
    metadata_values = _metadata_values(values)
    if "title" in metadata_values:
        metadata_values["normalized_title"] = str(metadata_values["title"]).casefold()
    if "author" in metadata_values:
        author = metadata_values["author"]
        metadata_values["normalized_author"] = (
            normalize_facet_name(str(author)) if author is not None else None
        )
    if metadata_values:
        metadata = db.get(LibraryBookMetadata, book_id)
        if metadata is None:
            title = str(metadata_values.get("title", ""))
            metadata = LibraryBookMetadata(
                book_id=book_id,
                title=title,
                normalized_title=title.casefold(),
            )
            db.add(metadata)
        metadata.protected_fields = protect_fields(
            metadata.protected_fields, metadata_values.keys()
        )
        metadata.generated_fields = json.dumps(
            sorted(
                set(json.loads(metadata.generated_fields or "[]"))
                - set(metadata_values)
            )
        )
        for key, value in metadata_values.items():
            setattr(metadata, key, value)
        # Sessions disable autoflush. Facet sync reads the stored columns in
        # this same transaction and must see this edit, not the prior version.
        db.flush([metadata])
    return get_book(db, book_id)


def update_book_fields_bulk(
    db: Session,
    updates: tuple[tuple[str, dict[str, Any]], ...],
) -> int:
    changed = 0
    for book_id, values in updates:
        if update_book_fields(db, book_id, values) is not None:
            changed += 1
    return changed


__all__ = [
    "STATUS_RANK",
    "entity_record",
    "get_book",
    "get_visible_book",
    "list_books_by_ids",
    "resource_import_summaries",
    "update_book_fields",
    "update_book_fields_bulk",
]
