"""Composition root for media queries and original-asset delivery."""

from functools import partial

from sqlalchemy.orm import Session, sessionmaker

from app.core.config import Settings
from app.db.session import release_read_transaction
from app.modules.library.application.book_covers import ResolveBookCoverCandidates
from app.modules.library.infrastructure.book_covers import SqlAlchemyBookCoverQueries
from app.modules.media.application.page_index import (
    ReadOnlyResourcePageIndex,
    ResolvedResourcePageIndex,
    ResourcePageIndexProjection,
)
from app.modules.media.application.pdf_text import GetPdfPageText
from app.modules.media.application.resource_preview import GetResourcePreview
from app.modules.media.application.resource_query import MediaResourceQuery
from app.modules.media.infrastructure import http_streaming as media_streaming
from app.modules.media.infrastructure.cover_identity import versioned_cover_url
from app.modules.media.infrastructure.first_page_cover import FilesystemFirstPageCover
from app.modules.media.infrastructure.page_image import PageImageRenderer
from app.modules.media.infrastructure.page_index import (
    FilesystemComicArchivePageReader,
    SqlAlchemyResourcePageIndexQuery,
    get_page_unit,
    get_resource_asset,
    list_page_units_for_resource,
    load_read_only_page_index_projection,
)
from app.modules.media.infrastructure.pdf_text import (
    PdfiumPageTextReader,
    SqlAlchemyPdfTextSources,
)
from app.modules.media.infrastructure.resource_preview import (
    FilesystemResourcePreview,
    ResourcePreviewRenderCoordinator,
)
from app.modules.media.infrastructure.resource_preview_cache import ResourcePreviewCache
from app.modules.media.infrastructure.resource_repository import (
    SqlAlchemyMediaResourceRepository,
)
from app.modules.media.public import CoverUrlResolver, FirstPageCoverPort


def load_read_only_resource_page_index(
    db: Session,
    resource_id: str,
) -> ResourcePageIndexProjection:
    return load_read_only_page_index_projection(db, resource_id)


_read_only_page_index = ReadOnlyResourcePageIndex(FilesystemComicArchivePageReader())


def resolve_read_only_resource_page_index(
    projection: ResourcePageIndexProjection,
    *,
    password: str | None = None,
    verify_password: bool = False,
) -> ResolvedResourcePageIndex:
    return _read_only_page_index.execute(
        projection, password=password, verify_password=verify_password
    )


def resource_page_index_query(db: Session) -> SqlAlchemyResourcePageIndexQuery:
    return SqlAlchemyResourcePageIndexQuery(
        sessionmaker(bind=db.get_bind()), _read_only_page_index
    )


class MediaPageIndex:
    get_resource_asset = staticmethod(get_resource_asset)
    get_page_unit = staticmethod(get_page_unit)
    list_page_units_for_resource = staticmethod(list_page_units_for_resource)
    load_read_only = staticmethod(load_read_only_resource_page_index)
    resolve_read_only = staticmethod(resolve_read_only_resource_page_index)


media_page_index = MediaPageIndex()
resource_preview_render_coordinator = ResourcePreviewRenderCoordinator(
    max_concurrent_pdf_renders=1
)


def media_resource_query(db: Session) -> MediaResourceQuery:
    return MediaResourceQuery(SqlAlchemyMediaResourceRepository(db))


def pdf_page_text(db: Session) -> GetPdfPageText:
    return GetPdfPageText(
        SqlAlchemyPdfTextSources(db),
        PdfiumPageTextReader(resource_preview_render_coordinator),
        partial(release_read_transaction, db),
    )


def resource_preview(db: Session, settings: Settings) -> GetResourcePreview:
    return GetResourcePreview(
        FilesystemResourcePreview(
            db,
            settings,
            resource_preview_render_coordinator,
            resource_page_index_query(db),
        )
    )


def resource_preview_cache(settings: Settings) -> ResourcePreviewCache:
    return ResourcePreviewCache(settings.resolved_storage_root)


def effective_book_cover_query(db: Session) -> ResolveBookCoverCandidates:
    return ResolveBookCoverCandidates(SqlAlchemyBookCoverQueries(db))


__all__ = [
    "effective_book_cover_query",
    "load_read_only_resource_page_index",
    "media_page_index",
    "media_resource_query",
    "media_streaming",
    "pdf_page_text",
    "resolve_read_only_resource_page_index",
    "resource_preview",
    "resource_preview_cache",
    "resource_preview_render_coordinator",
]


def build_cover_url_resolver(settings: Settings) -> CoverUrlResolver:
    return partial(versioned_cover_url, settings=settings)


def first_page_covers() -> FirstPageCoverPort:
    return FilesystemFirstPageCover(
        PageImageRenderer(resource_preview_render_coordinator)
    )
