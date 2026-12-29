"""Filesystem and PDFium implementation of resource page previews."""

from __future__ import annotations

import hashlib
from pathlib import Path

from sqlalchemy import false, select, true
from sqlalchemy.orm import Session

from app.contracts.comic_formats import COMIC_ARCHIVE_FORMATS
from app.core.config import Settings
from app.core.library_lifecycle import active_library
from app.core.natural_sort import natural_sort_key
from app.db.session import release_read_transaction
from app.models import (
    Library,
    LibraryReadableResource,
    LibraryResourceAsset,
    LibrarySourceNode,
)
from app.modules.media.application.page_index import ResourcePageIndexQuery
from app.modules.media.application.resource_preview import (
    ResourcePreviewAccessScope,
    ResourcePreviewData,
    ResourcePreviewNotFoundError,
)
from app.modules.media.infrastructure.original_file import safe_source_path
from app.modules.media.infrastructure.page_image import (
    PREVIEW_MAX_EDGE,
    PREVIEW_WEBP_QUALITY,
    PageImageRenderer,
    PageImageSource,
    ResourcePreviewRenderCoordinator,
)
from app.modules.media.infrastructure.resource_preview_cache import ResourcePreviewCache

PREVIEW_CACHE_VERSION = 1


class FilesystemResourcePreview:
    def __init__(
        self,
        db: Session,
        settings: Settings,
        render_coordinator: ResourcePreviewRenderCoordinator,
        page_index: ResourcePageIndexQuery,
    ) -> None:
        self._db = db
        self._renderer = PageImageRenderer(render_coordinator)
        self._cache = ResourcePreviewCache(settings.resolved_storage_root)
        self._page_index = page_index

    def load(
        self,
        *,
        scope: ResourcePreviewAccessScope,
        resource_id: str,
        page_index: int,
    ) -> ResourcePreviewData:
        source = self._source(scope, resource_id, page_index)
        stat = source.path.stat()
        identity = (
            f"resource-preview-v{PREVIEW_CACHE_VERSION}:{source.resource_format}:"
            f"{source.path}:{stat.st_size}:{stat.st_mtime_ns}:"
            f"{source.page_entry or ''}:{page_index}:edge-{PREVIEW_MAX_EDGE}:"
            f"quality-{PREVIEW_WEBP_QUALITY}"
        )
        digest = hashlib.sha256(identity.encode("utf-8")).hexdigest()
        content = self._cache.read(digest)
        if content is None:
            content = self._renderer.render(source, page_index)
            self._cache.publish(digest, content)
        return ResourcePreviewData(
            content=content,
            media_type="image/webp",
            etag=f'"resource-preview-{digest[:32]}"',
        )

    def _source(
        self,
        scope: ResourcePreviewAccessScope,
        resource_id: str,
        page_index: int,
    ) -> PageImageSource:
        source_format = self._db.scalar(
            select(LibraryReadableResource.format).where(
                LibraryReadableResource.id == resource_id,
                active_library(LibraryReadableResource.library_id),
                LibraryReadableResource.enablement_state == "ENABLED",
                LibraryReadableResource.import_state == "READY",
                (
                    true()
                    if scope.is_admin
                    else LibraryReadableResource.library_id.in_(scope.library_ids)
                    if scope.library_ids
                    else false()
                ),
            )
        )
        if source_format is None:
            raise ResourcePreviewNotFoundError
        resource_format = source_format.strip().upper()
        if resource_format == "PDF":
            asset = self._asset_source(resource_id, roles={"PRIMARY"})
            if asset is None:
                raise ResourcePreviewNotFoundError
            return PageImageSource(resource_format, asset[0], None)
        if resource_format in COMIC_ARCHIVE_FORMATS:
            self._db.expunge_all()
            self._db.close()
            index = self._page_index.read(resource_id)
            unit = index.page(page_index)
            source = index.source_for(unit.asset_id) if unit is not None else None
            if unit is None or source is None:
                raise ResourcePreviewNotFoundError
            path = safe_source_path(source.source_root, source.path)
            if path is None:
                raise ResourcePreviewNotFoundError
            return PageImageSource(resource_format, path, unit.href)
        if resource_format == "IMAGE_DIR":
            assets = self._asset_sources(resource_id, roles={"PAGE"})
            if page_index >= len(assets):
                raise ResourcePreviewNotFoundError
            return PageImageSource(resource_format, assets[page_index][0], None)
        raise ResourcePreviewNotFoundError

    def _asset_source(
        self, resource_id: str, *, roles: set[str]
    ) -> tuple[Path, str] | None:
        assets = self._asset_sources(resource_id, roles=roles)
        return assets[0] if assets else None

    def _asset_sources(
        self, resource_id: str, *, roles: set[str]
    ) -> list[tuple[Path, str]]:
        rows = self._db.execute(
            select(
                LibrarySourceNode.relative_path,
                LibrarySourceNode.name,
                Library.root_path,
                LibraryResourceAsset.id,
            )
            .join(
                LibrarySourceNode,
                LibrarySourceNode.id == LibraryResourceAsset.source_node_id,
            )
            .join(Library, Library.id == LibraryResourceAsset.library_id)
            .where(Library.deletion_requested_at.is_(None))
            .where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.role.in_(roles),
                LibraryResourceAsset.import_state == "READY",
                LibrarySourceNode.physical_kind == "REGULAR_FILE",
            )
        ).all()
        release_read_transaction(self._db)
        ordered = sorted(
            rows,
            key=lambda row: (
                natural_sort_key(str(row.relative_path)),
                str(row.id),
            ),
        )
        sources: list[tuple[Path, str]] = []
        for row in ordered:
            path = safe_source_path(str(row.root_path), str(row.relative_path))
            if path is not None:
                sources.append((path, str(row.name)))
        return sources


__all__ = ["FilesystemResourcePreview", "ResourcePreviewRenderCoordinator"]
