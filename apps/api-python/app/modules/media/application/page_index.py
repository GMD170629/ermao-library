"""Read-only comic page-index contracts and orchestration."""

from __future__ import annotations

import hashlib
import json
from dataclasses import dataclass
from datetime import datetime
from typing import Literal, Protocol

from app.contracts.comic_formats import COMIC_ARCHIVE_FORMATS
from app.core.natural_sort import natural_sort_key


@dataclass(frozen=True)
class ResourcePageUnit:
    id: str
    resource_id: str
    asset_id: str | None
    unit_type: str
    title: str
    href: str
    media_type: str | None
    sort_order: int
    width: int | None
    height: int | None
    size: int | None
    metadata_json: str
    created_at: datetime | None
    updated_at: datetime | None


@dataclass(frozen=True)
class ResourcePageSource:
    id: str
    path: str
    title: str
    mime_type: str | None
    source_root: str
    role: str
    import_state: str
    size_bytes: int
    sort_order: int
    mtime_ms: int
    sort_key: str | None
    mtime_ns: int = 0
    ctime_ns: int = 0
    reading_direction: Literal["ltr", "rtl"] | None = None
    password_required: bool = False


@dataclass(frozen=True)
class ResourcePageIndexProjection:
    """Database projection captured before any archive file is inspected."""

    resource_id: str
    resource_index: float | None
    persisted_pages: tuple[ResourcePageUnit, ...]
    sources: tuple[ResourcePageSource, ...]
    resource_format: str | None = None

    def comic_source(self) -> ResourcePageSource | None:
        return next(
            (source for source in self.sources if source.role == "PRIMARY"), None
        )


@dataclass(frozen=True)
class ResolvedResourcePageIndex:
    """Page data resolved without changing database state."""

    pages: tuple[ResourcePageUnit, ...]
    sources: tuple[ResourcePageSource, ...]
    revision: str

    def page(self, page_index: int) -> ResourcePageUnit | None:
        return next(
            (page for page in self.pages if page.sort_order == page_index),
            None,
        )

    def source_for(self, asset_id: str | None) -> ResourcePageSource | None:
        if asset_id is None:
            return None
        return next((source for source in self.sources if source.id == asset_id), None)


class ComicArchivePageReader(Protocol):
    def read(
        self,
        resource_id: str,
        source: ResourcePageSource,
        *,
        password: str | None = None,
        verify_password: bool = False,
    ) -> tuple[tuple[ResourcePageUnit, ...], ResourcePageSource]: ...


class ResourcePageIndexQuery(Protocol):
    def read(self, resource_id: str) -> ResolvedResourcePageIndex: ...


class ReadOnlyResourcePageIndex:
    """Resolve a persisted index or read an archive directory without DB writes."""

    def __init__(self, archive_pages: ComicArchivePageReader | None = None) -> None:
        self._archive_pages = archive_pages

    def execute(
        self,
        projection: ResourcePageIndexProjection,
        *,
        password: str | None = None,
        verify_password: bool = False,
    ) -> ResolvedResourcePageIndex:
        sources = projection.sources
        if (
            projection.resource_format in COMIC_ARCHIVE_FORMATS
            and (archive_source := projection.comic_source()) is not None
            and self._archive_pages is not None
        ):
            pages, current_source = self._archive_pages.read(
                projection.resource_id,
                archive_source,
                password=password,
                verify_password=verify_password,
            )
            sources = tuple(
                current_source if source.id == current_source.id else source
                for source in sources
            )
        elif projection.persisted_pages:
            pages = projection.persisted_pages
        else:
            page_sources = sorted(
                (source for source in projection.sources if source.role == "PAGE"),
                key=lambda source: (
                    natural_sort_key(source.sort_key or source.title),
                    source.id,
                ),
            )
            pages = tuple(
                ResourcePageUnit(
                    id=source.id,
                    resource_id=projection.resource_id,
                    asset_id=source.id,
                    unit_type="page",
                    title=source.title,
                    href=source.path,
                    media_type=source.mime_type,
                    sort_order=index,
                    width=None,
                    height=None,
                    size=source.size_bytes,
                    metadata_json="{}",
                    created_at=None,
                    updated_at=None,
                )
                for index, source in enumerate(page_sources)
            )
        return ResolvedResourcePageIndex(
            pages=pages,
            sources=sources,
            revision=_page_index_revision(
                resource_id=projection.resource_id,
                pages=pages,
                sources=sources,
            ),
        )


def _page_index_revision(
    *,
    resource_id: str,
    pages: tuple[ResourcePageUnit, ...],
    sources: tuple[ResourcePageSource, ...],
) -> str:
    """Return the strong identity for one immutable comic page session."""

    payload = {
        "schemaVersion": 3,
        "resourceId": resource_id,
        "sources": [
            {
                "id": source.id,
                "role": source.role,
                "sizeBytes": source.size_bytes,
                "mtimeMs": source.mtime_ms,
                "mtimeNs": source.mtime_ns,
                "ctimeNs": source.ctime_ns,
            }
            for source in sources
        ],
        "pages": [
            {
                "id": page.id,
                "assetId": page.asset_id,
                "href": page.href,
                "mediaType": page.media_type,
                "size": page.size,
                "sortOrder": page.sort_order,
            }
            for page in pages
        ],
    }
    canonical = json.dumps(
        payload,
        ensure_ascii=False,
        separators=(",", ":"),
        sort_keys=True,
    ).encode("utf-8")
    return f"sha256:{hashlib.sha256(canonical).hexdigest()}"


__all__ = [
    "ReadOnlyResourcePageIndex",
    "ResolvedResourcePageIndex",
    "ResourcePageIndexProjection",
    "ResourcePageIndexQuery",
    "ResourcePageSource",
    "ResourcePageUnit",
]
