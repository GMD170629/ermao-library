"""SQLAlchemy adapter for canonical LibraryFacet governance commands."""

from __future__ import annotations

import json
import re
from collections.abc import Iterable
from dataclasses import asdict
from datetime import UTC, datetime
from typing import Any

from sqlalchemy import select
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.orm import Session

from app.core.authorization import AuthorizationContext
from app.models import (
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryReadableResourceFacet,
)
from app.modules.library.application.management_commands import (
    LibraryFacetManagementGateway,
)
from app.modules.library.application.metadata_ownership import manual_field_state
from app.modules.library.domain.authors import UNKNOWN_AUTHOR_PLACEHOLDER
from app.modules.library.domain.facets import FACET_KINDS, InvalidLibraryFacetRequest
from app.modules.library.infrastructure import categories as facet_store
from app.modules.library.infrastructure import operations as operation_store
from app.modules.library.infrastructure.facet_queries import editable_facet_versions
from app.modules.library.infrastructure.facets import (
    normalized_name,
    parse_json,
    split_authors,
    unique_names,
)


def _now() -> datetime:
    return datetime.now(UTC)


def _json(value: object) -> str:
    return json.dumps(value, ensure_ascii=False, default=str)


def _facet_aliases(canonical: str, history: Iterable[object]) -> list[str]:
    # Returning to a previous spelling makes it the name, no longer an alias.
    return unique_names(value for value in history if value != canonical)


def _linked_book_ids(links: list[dict[str, Any]]) -> list[str]:
    return list(dict.fromkeys(str(link["bookId"]) for link in links))


def _replace_author_names(
    author: str | None,
    source_names: set[str],
    replacement: str | None,
) -> str:
    values = [
        replacement if normalized_name(value) in source_names else value
        for value in split_authors(author)
        if replacement is not None or normalized_name(value) not in source_names
    ]
    return "、".join(unique_names(values)) or UNKNOWN_AUTHOR_PLACEHOLDER


def _prepare_book_metadata(
    db: Session,
    *,
    kind: str,
    book_ids: list[str],
    source_names: set[str],
    replacement: str | None,
    now: datetime,
) -> tuple[list[dict[str, Any]], list[tuple[str, dict[str, Any]]]]:
    model = LibraryBookMetadata
    columns = [
        model.book_id,
        model.updated_at,
        model.protected_fields,
        model.generated_fields,
    ]
    if kind == "AUTHOR":
        columns.extend((model.author, model.normalized_author))
    elif kind == "SERIES":
        columns.extend((model.series_name, model.series_index))
    snapshots: list[dict[str, Any]] = []
    changes: list[tuple[str, dict[str, Any]]] = []
    # Common authors and tags often have identical ownership metadata. Reuse
    # the prepared fields within a batch, but snapshot each book independently.
    for ids in operation_store.operation_batches(book_ids):
        rows = db.execute(select(*columns).where(model.book_id.in_(ids)))
        prepared: dict[tuple[str | None, str, str], dict[str, Any]] = {}
        for metadata in rows:
            previous: dict[str, Any] = {
                "id": metadata.book_id,
                "updatedAt": metadata.updated_at,
                "protectedFields": metadata.protected_fields,
                "generatedFields": metadata.generated_fields,
            }
            if kind == "AUTHOR":
                previous.update(
                    author=metadata.author, normalizedAuthor=metadata.normalized_author
                )
            elif kind == "SERIES":
                if normalized_name(metadata.series_name) not in source_names:
                    continue
                previous.update(
                    seriesName=metadata.series_name, seriesIndex=metadata.series_index
                )
            key = (
                previous.get("author"),
                metadata.protected_fields,
                metadata.generated_fields,
            )
            if key not in prepared:
                values: dict[str, Any] = {"updated_at": now}
                changed = {"tags"}
                if kind == "AUTHOR":
                    author = _replace_author_names(
                        metadata.author, source_names, replacement
                    )
                    values.update(
                        author=author, normalized_author=normalized_name(author)
                    )
                    changed = {"author"}
                elif kind == "SERIES":
                    values["series_name"] = replacement
                    changed = {"series_name"}
                    if replacement is None:
                        values["series_index"] = None
                        changed.add("series_index")
                values["protected_fields"], values["generated_fields"] = (
                    manual_field_state(
                        metadata.protected_fields, metadata.generated_fields, changed
                    )
                )
                prepared[key] = values
            snapshots.append(previous)
            changes.append((metadata.book_id, prepared[key]))
    return snapshots, changes


def _copy_links_to_target(
    db: Session,
    *,
    target_id: str,
    book_links: list[dict[str, Any]],
    resource_links: list[dict[str, Any]],
    now: datetime,
) -> None:
    book_rows = (
        {
            "facet_id": target_id,
            "book_id": str(link["bookId"]),
            "sort_order": int(link.get("sortOrder") or 0),
            "created_at": now,
        }
        for link in book_links
        if str(link["facetId"]) != target_id
    )
    for batch in operation_store.operation_batches(book_rows):
        db.execute(
            sqlite_insert(LibraryBookFacet).on_conflict_do_nothing(
                index_elements=[LibraryBookFacet.facet_id, LibraryBookFacet.book_id]
            ),
            batch,
        )
    resource_rows = (
        {
            "facet_id": target_id,
            "resource_id": str(link["resourceId"]),
            "created_at": now,
        }
        for link in resource_links
        if str(link["facetId"]) != target_id
    )
    for batch in operation_store.operation_batches(resource_rows):
        db.execute(
            sqlite_insert(LibraryReadableResourceFacet).on_conflict_do_nothing(
                index_elements=[
                    LibraryReadableResourceFacet.facet_id,
                    LibraryReadableResourceFacet.resource_id,
                ]
            ),
            batch,
        )


def _operation_view(operation: dict[str, Any]) -> dict[str, Any]:
    return asdict(operation_store.operation_summary(operation))


class SqlAlchemyLibraryFacetManagement(LibraryFacetManagementGateway):
    """Persist facet changes without owning the surrounding transaction."""

    def __init__(self, db: Session) -> None:
        self._db = db

    def editable_versions(
        self,
        context: AuthorizationContext,
        ids: tuple[str, ...],
        library_id: str | None,
    ) -> dict[str, str]:
        return editable_facet_versions(self._db, context, ids, library_id)

    def merge_facets(
        self,
        kind: str,
        source_ids: list[str],
        target_id: str,
        user_id: str | None,
    ) -> dict[str, object]:
        normalized_kind = kind.strip().upper()
        if normalized_kind not in FACET_KINDS:
            raise InvalidLibraryFacetRequest("分类类型无效")
        target = facet_store.get_facet_of_kind(self._db, target_id, normalized_kind)
        sources = [
            facet_id for facet_id in dict.fromkeys(source_ids) if facet_id != target_id
        ]
        source_rows = facet_store.list_facets_of_kind(
            self._db, sources, normalized_kind
        )
        if target is None or not sources or len(source_rows) != len(sources):
            raise InvalidLibraryFacetRequest("请选择相同类型的有效条目进行合并")

        all_ids = [target_id, *sources]
        book_links = facet_store.list_book_facet_links(self._db, all_ids)
        resource_links = facet_store.list_resource_facet_links(self._db, all_ids)
        book_ids = _linked_book_ids(
            [link for link in book_links if link["facetId"] != target_id]
        )
        inverse: dict[str, object] = {
            "facets": [target, *source_rows],
            "bookLinks": book_links,
            "resourceLinks": resource_links,
            "kind": normalized_kind,
        }
        target_name = str(target["name"])
        source_names = {normalized_name(row.get("name")) for row in source_rows}
        now = _now()
        inverse["books"], changes = _prepare_book_metadata(
            self._db,
            kind=normalized_kind,
            book_ids=book_ids,
            source_names=source_names,
            replacement=target_name,
            now=now,
        )
        aliases = _facet_aliases(
            target_name,
            [
                *parse_json(target.get("aliases"), []),
                *(row.get("name") for row in source_rows),
                *(
                    alias
                    for row in source_rows
                    for alias in parse_json(row.get("aliases"), [])
                ),
            ],
        )
        operation = operation_store.prepare_operation_write(
            user_id=user_id,
            action="MERGE_FACETS",
            target_type="facet",
            target_id=target_id,
            summary=f"已合并 {len(source_rows) + 1} 个 {normalized_kind} Facet",
            payload={
                "kind": normalized_kind,
                "targetId": target_id,
                "sourceIds": sources,
            },
            inverse=inverse,
            now=now,
        )
        operation_store.write_book_metadata(self._db, changes)
        _copy_links_to_target(
            self._db,
            target_id=target_id,
            book_links=book_links,
            resource_links=resource_links,
            now=now,
        )
        facet_store.update_facet_aliases(
            self._db,
            facet_id=target_id,
            aliases_json=_json(aliases),
            now=now,
        )
        facet_store.delete_facets(self._db, sources)
        operation_store.write_prepared_operation(self._db, operation)
        return {
            "targetId": target_id,
            "mergedIds": sources,
            "operation": _operation_view(operation.record),
        }

    def rename_facet(
        self, facet_id: str, name: str, user_id: str | None
    ) -> dict[str, object]:
        facet = facet_store.get_facet(self._db, facet_id)
        next_name = re.sub(r"\s+", " ", name).strip()
        if facet is None or not next_name:
            raise InvalidLibraryFacetRequest("分类不存在或名称无效")
        kind = str(facet["kind"])
        if kind not in FACET_KINDS:
            raise InvalidLibraryFacetRequest("分类类型无效")
        if kind == "AUTHOR" and split_authors(next_name) != [next_name]:
            raise InvalidLibraryFacetRequest("请输入单个有效的作者名")
        normalized = normalized_name(next_name)
        if not normalized:
            raise InvalidLibraryFacetRequest("分类名称无效")
        if facet_store.find_normalized_name_conflict(
            self._db,
            kind=kind,
            normalized_name=normalized,
            exclude_facet_id=facet_id,
        ):
            raise InvalidLibraryFacetRequest("同名条目已存在，请选择合并")

        book_ids = facet_store.list_book_ids_for_facet(self._db, facet_id)
        source_name = str(facet["name"])
        now = _now()
        inverse: dict[str, object] = {
            "facet": facet,
        }
        inverse["books"], changes = _prepare_book_metadata(
            self._db,
            kind=kind,
            book_ids=book_ids,
            source_names={normalized_name(source_name)},
            replacement=next_name,
            now=now,
        )
        aliases = _facet_aliases(
            next_name, [*parse_json(facet.get("aliases"), []), source_name]
        )
        operation = operation_store.prepare_operation_write(
            user_id=user_id,
            action="RENAME_FACET",
            target_type="facet",
            target_id=facet_id,
            summary=f"已将“{source_name}”重命名为“{next_name}”",
            payload={"facetId": facet_id, "name": next_name},
            inverse=inverse,
            now=now,
        )
        operation_store.write_book_metadata(self._db, changes)
        facet_store.update_facet_name(
            self._db,
            facet_id=facet_id,
            name=next_name,
            normalized_name=normalized,
            aliases_json=_json(aliases),
            now=now,
        )
        operation_store.write_prepared_operation(self._db, operation)
        return {
            "facetId": facet_id,
            "name": next_name,
            "operation": _operation_view(operation.record),
        }

    def delete_facet(self, facet_id: str, user_id: str | None) -> dict[str, object]:
        facet = facet_store.get_facet(self._db, facet_id)
        if facet is None:
            raise InvalidLibraryFacetRequest("分类不存在")
        kind = str(facet["kind"])
        if kind not in FACET_KINDS:
            raise InvalidLibraryFacetRequest("分类类型无效")
        book_links = facet_store.list_book_facet_links(self._db, [facet_id])
        resource_links = facet_store.list_resource_facet_links(self._db, [facet_id])
        book_ids = _linked_book_ids(book_links)
        now = _now()
        inverse: dict[str, object] = {
            "facet": facet,
            "bookLinks": book_links,
            "resourceLinks": resource_links,
        }
        inverse["books"], changes = _prepare_book_metadata(
            self._db,
            kind=kind,
            book_ids=book_ids,
            source_names={normalized_name(facet.get("name"))},
            replacement=None,
            now=now,
        )
        operation = operation_store.prepare_operation_write(
            user_id=user_id,
            action="DELETE_FACET",
            target_type="facet",
            target_id=facet_id,
            summary=f"已删除 {kind} Facet“{facet['name']}”",
            payload={"facetId": facet_id, "kind": kind},
            inverse=inverse,
            now=now,
        )
        operation_store.write_book_metadata(self._db, changes)
        facet_store.delete_facets(self._db, [facet_id])
        operation_store.write_prepared_operation(self._db, operation)
        return {
            "facetId": facet_id,
            "deleted": True,
            "operation": _operation_view(operation.record),
        }


__all__ = ["SqlAlchemyLibraryFacetManagement"]
