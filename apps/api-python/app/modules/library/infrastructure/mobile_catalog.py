"""Bounded replication queries over the same visibility rules as the mobile book list."""

from __future__ import annotations

import hashlib
import json
from collections import defaultdict
from dataclasses import dataclass
from urllib.parse import quote

from sqlalchemy import func, or_, select
from sqlalchemy.orm import Session

from app.contracts.library_views import ExternalEntryView
from app.contracts.media_capabilities import (
    kindle_send_available_for_format,
    require_reader_type_for_format,
)
from app.contracts.mobile_catalog import (
    MobileBook,
    MobileCatalogPage,
    MobileFacet,
    MobileLibrary,
    MobileNode,
    MobileReading,
    MobileResource,
)
from app.core.authorization import (
    AuthorizationContext,
    book_visibility_predicate,
    resource_readiness_predicate,
    visible_library_ids_statement,
)
from app.db.session import release_read_transaction
from app.models import (
    Library,
    LibraryBook,
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibrarySourceNode,
    LibrarySourceNodeMetadata,
    MobileCatalogChange,
)
from app.modules.media.public import CoverUrlResolver
from app.modules.metadata.public import external_entry_views
from app.modules.reader.public import ReaderV5LibraryPresentationQueryPort

_PAGE_SIZE = 128


def _digest(*parts: object) -> str:
    return hashlib.sha256(json.dumps(parts, separators=(",", ":")).encode()).hexdigest()


def _external(entries: list[dict[str, str]] | None) -> list[ExternalEntryView]:
    return [
        ExternalEntryView.model_validate(entry)
        for entry in external_entry_views(entries or [])
    ]


def _facets(db: Session, ids: list[str]) -> dict[str, list[MobileFacet]]:
    result: dict[str, list[MobileFacet]] = defaultdict(list)
    if ids:
        rows = db.execute(
            select(
                LibraryBookFacet.book_id,
                LibraryFacet.id,
                LibraryFacet.kind,
                LibraryFacet.name,
            )
            .join(LibraryFacet, LibraryFacet.id == LibraryBookFacet.facet_id)
            .where(
                LibraryBookFacet.book_id.in_(ids),
                LibraryFacet.kind.in_(("AUTHOR", "SERIES", "TAG")),
            )
            .order_by(LibraryBookFacet.sort_order, LibraryFacet.name, LibraryFacet.id)
        )
        for book_id, facet_id, kind, name in rows:
            result[book_id].append(MobileFacet(id=facet_id, kind=kind, name=name))
    return result


def _books(db: Session, context: AuthorizationContext, ids: set[str]):
    if not ids:
        return []
    book = LibraryBook
    metadata = LibraryBookMetadata
    return db.execute(
        select(
            book.id,
            book.library_id,
            book.source_node_id,
            book.created_at,
            func.coalesce(metadata.updated_at, book.updated_at).label("updated_at"),
            metadata.title,
            metadata.author,
            metadata.description,
            metadata.series_name,
            metadata.series_index,
            metadata.cover_path,
            metadata.cover_status,
            metadata.metadata_pending,
            metadata.metadata_state,
            metadata.external_entries,
        )
        .select_from(book)
        .outerjoin(metadata, metadata.book_id == book.id)
        .where(
            book.id.in_(ids),
            book.visibility_state == "VISIBLE",
            book_visibility_predicate(context),
        )
    ).all()


def _resources(db: Session, context: AuthorizationContext, ids: set[str]):
    if not ids:
        return []
    resource = LibraryReadableResource
    metadata = LibraryReadableResourceMetadata
    asset = LibraryResourceAsset
    node = LibrarySourceNode
    files = (
        select(
            asset.resource_id,
            func.count().label("asset_count"),
            func.min(asset.id).label("asset_id"),
            func.sum(node.observed_size_bytes).label("size_bytes"),
            func.max(node.observed_mtime_ns).label("modified_ns"),
        )
        .select_from(asset)
        .join(node, node.id == asset.source_node_id)
        .where(
            asset.resource_id.in_(ids),
            asset.import_state == "READY",
            node.physical_kind == "REGULAR_FILE",
        )
        .group_by(asset.resource_id)
        .subquery()
    )
    return db.execute(
        select(
            resource.id,
            resource.book_id,
            resource.source_node_id,
            resource.format,
            metadata.title,
            metadata.description,
            metadata.resource_index,
            metadata.publisher,
            metadata.published_at,
            metadata.published_partial,
            metadata.language,
            metadata.isbn,
            metadata.identifier,
            metadata.narrator,
            metadata.abridged,
            metadata.page_count,
            metadata.chapter_count,
            metadata.duration_ms,
            metadata.track_count,
            metadata.cover_status,
            metadata.cover_path,
            metadata.external_entries,
            files.c.asset_count,
            files.c.asset_id,
            files.c.size_bytes,
            files.c.modified_ns,
        )
        .select_from(resource)
        .join(LibraryBook, LibraryBook.id == resource.book_id)
        .outerjoin(metadata, metadata.resource_id == resource.id)
        .outerjoin(files, files.c.resource_id == resource.id)
        .where(
            resource.id.in_(ids),
            resource_readiness_predicate(),
            LibraryBook.visibility_state == "VISIBLE",
            book_visibility_predicate(context),
        )
    ).all()


def _nodes(db: Session, books, resources):
    # Starting IDs are already authorized. Keep the ancestry inside each book, including
    # its explicit root even when a file or folder has no readable resource yet.
    if not books and not resources:
        return []
    book, resource = LibraryBook, LibraryReadableResource
    node, metadata = LibrarySourceNode, LibrarySourceNodeMetadata
    roots = select(
        book.id.label("book"),
        book.source_node_id.label("root"),
        book.library_id.label("library"),
        book.source_node_id.label("node"),
    ).where(book.id.in_([item.id for item in books]))
    leaves = (
        select(book.id, book.source_node_id, book.library_id, resource.source_node_id)
        .join(resource, resource.book_id == book.id)
        .where(resource.id.in_([item.id for item in resources]))
    )
    seeds = roots.union(leaves).subquery()
    chain = select(seeds).cte("ancestry", recursive=True)
    chain = chain.union(
        select(chain.c.book, chain.c.root, chain.c.library, node.parent_id)
        .join(node, node.id == chain.c.node)
        .where(
            node.library_id == chain.c.library,
            node.id != chain.c.root,
            node.parent_id.is_not(None),
        )
    )
    return db.execute(
        select(
            chain.c.book,
            chain.c.root,
            node.id,
            node.parent_id,
            node.physical_kind,
            node.name,
            node.observed_at,
            node.observed_size_bytes,
            metadata.title,
            metadata.description,
            metadata.cover_status,
            metadata.cover_path,
        )
        .select_from(chain)
        .join(node, node.id == chain.c.node)
        .outerjoin(metadata, metadata.source_node_id == node.id)
        .where(node.library_id == chain.c.library)
    ).all()


def _readable(db: Session, context: AuthorizationContext, ids: set[str]) -> set[str]:
    if not ids:
        return set()
    return set(
        db.scalars(
            select(LibraryReadableResource.id)
            .join(LibraryBook, LibraryBook.id == LibraryReadableResource.book_id)
            .where(
                LibraryReadableResource.id.in_(ids),
                resource_readiness_predicate(),
                LibraryBook.visibility_state == "VISIBLE",
                book_visibility_predicate(context),
            )
        )
    )


def shelf_revision(db: Session, user_id: str) -> int:
    change = MobileCatalogChange
    return (
        db.scalar(
            select(func.max(change.sequence)).where(
                change.kind == "shelves",
                change.audience.in_(("", user_id)),
            )
        )
        or 0
    )


@dataclass(frozen=True, slots=True)
class MobileCatalogQuery:
    db: Session
    context: AuthorizationContext
    reader: ReaderV5LibraryPresentationQueryPort
    cover_url: CoverUrlResolver
    server_identity: str

    def _key(self, entity_id: str) -> str:
        # A removal must match a prior row without disclosing a now-private ID.
        return _digest(self.server_identity, self.context.user_id, entity_id)

    def _cover(self, kind: str, row) -> str:
        if row.cover_status != "READY" or not row.cover_path:
            return ""
        return self.cover_url(
            f"/api/{kind}/{quote(row.id, safe='')}/cover", row.cover_path, size="medium"
        )

    def _book(self, row, facets: list[MobileFacet]) -> MobileBook:
        return MobileBook(
            key=self._key(row.id),
            id=row.id,
            library_id=row.library_id,
            source_node_id=row.source_node_id,
            title=(row.title or "").strip() or row.id,
            author=row.author,
            description=row.description,
            series_name=row.series_name,
            series_index=row.series_index,
            created_at=row.created_at,
            updated_at=row.updated_at,
            facets=facets,
            cover_status=row.cover_status or "PENDING",
            cover_url=self._cover("books", row),
            metadata_pending=bool(row.metadata_pending),
            metadata_state=row.metadata_state,
            external_entries=_external(row.external_entries),
        )

    def _node(self, row) -> MobileNode:
        return MobileNode(
            book_id=row.book,
            id=row.id,
            parent_id=None if row.id == row.root else row.parent_id,
            name=row.name,
            physical_kind=row.physical_kind,
            title=row.title,
            description=row.description,
            observed_at=row.observed_at,
            size_bytes=row.observed_size_bytes,
            cover_url=self._cover(
                f"books/{quote(row.book, safe='')}/source-nodes", row
            ),
        )

    def _resource(self, row) -> MobileResource:
        return MobileResource(
            key=self._key(row.id),
            id=row.id,
            book_id=row.book_id,
            source_node_id=row.source_node_id,
            title=row.title or "",
            description=row.description,
            resource_index=row.resource_index,
            format=row.format,
            reader_type=require_reader_type_for_format(row.format).value,
            kindle_send_available=kindle_send_available_for_format(row.format),
            publisher=row.publisher,
            published_at=row.published_partial
            or (row.published_at.isoformat() if row.published_at else None),
            language=row.language,
            isbn=row.isbn,
            identifier=row.identifier,
            narrator=row.narrator,
            abridged=row.abridged,
            page_count=row.page_count,
            chapter_count=row.chapter_count,
            duration_ms=row.duration_ms,
            track_count=row.track_count,
            cover_status=row.cover_status or "PENDING",
            cover_url=self._cover("resources", row),
            size_bytes=row.size_bytes or 0,
            asset_id=row.asset_id if row.asset_count == 1 else None,
            asset_count=row.asset_count or 0,
            modified_ms=row.modified_ns // 1_000_000
            if row.modified_ns is not None
            else None,
            external_entries=_external(row.external_entries),
        )

    def page(
        self, *, after: int, until: int | None, scope: str | None
    ) -> MobileCatalogPage:
        db, context = self.db, self.context
        change = MobileCatalogChange
        libraries = [
            MobileLibrary(id=row.id, name=row.name)
            for row in db.execute(
                select(Library.id, Library.name)
                .where(Library.id.in_(visible_library_ids_statement(context)))
                .order_by(Library.sort_order, Library.id)
            )
        ]
        generation = db.scalar(
            select(change.entity_id).where(change.kind == "generation")
        )
        library_ids = [item.id for item in libraries]
        current_scope = _digest(
            "tree-v1",
            generation,
            self.server_identity,
            context.user_id,
            context.authz_version,
            sorted(library_ids),
        )
        latest = db.scalar(select(func.max(change.sequence))) or 0
        reset = (
            (scope != current_scope and (scope is not None or after > 0))
            or after > latest
            or (until is not None and not after <= until <= latest)
        )
        if reset:
            after, until = 0, None
        end = until if until is not None else latest
        rows = db.execute(
            select(change.sequence, change.kind, change.entity_id)
            .where(
                change.sequence > after,
                change.sequence <= end,
                change.audience.in_(("", context.user_id)),
                or_(change.kind == "shelves", change.library_id.in_(library_ids)),
            )
            .order_by(change.sequence)
            .limit(_PAGE_SIZE + 1)
        ).all()
        cursor = rows[_PAGE_SIZE - 1].sequence if len(rows) > _PAGE_SIZE else end
        changed: dict[str, set[str]] = defaultdict(set)
        for row in rows[:_PAGE_SIZE]:
            changed[row.kind].add(row.entity_id)
        books = _books(db, context, changed["book"])
        facets = _facets(db, [book.id for book in books])
        resources = _resources(db, context, changed["resource"])
        nodes = _nodes(db, books, resources)
        resource_ids = {resource.id for resource in resources}
        reading_ids = resource_ids | _readable(
            db, context, changed["reading"] - resource_ids
        )
        states = self.reader.list_mobile_reading_states(
            user_id=context.user_id, resource_ids=sorted(reading_ids)
        )
        release_read_transaction(db)
        return MobileCatalogPage(
            server_identity=self.server_identity,
            user_id=context.user_id,
            authz_version=context.authz_version,
            scope=current_scope,
            cursor=cursor,
            until=end,
            reset=reset,
            libraries=libraries if until is None else None,
            books=[self._book(row, facets[row.id]) for row in books],
            nodes=[self._node(row) for row in nodes],
            resources=[self._resource(row) for row in resources],
            reading=[
                MobileReading(
                    resource_id=key,
                    revision=item.revision,
                    mutation_id=item.mutation_id,
                    progress=item.state.display_percent,
                    completed=item.state.completed,
                    last_read_at=item.state.last_read_at,
                    chapter=item.chapter,
                )
                for key, item in states.items()
            ],
            removed_books=[
                self._key(key)
                for key in sorted(changed["book"] - {book.id for book in books})
            ],
            removed_resources=[
                self._key(key) for key in sorted(changed["resource"] - resource_ids)
            ],
            shelves_changed=bool(changed["shelves"]),
        )
