"""Stable media application contracts."""

from app.modules.media.application.cover_identity import CoverUrlResolver
from app.modules.media.application.first_page_cover import FirstPageCoverPort
from app.modules.media.application.page_index import (
    ReadOnlyResourcePageIndex,
    ResolvedResourcePageIndex,
    ResourcePageIndexProjection,
    ResourcePageIndexQuery,
    ResourcePageSource,
    ResourcePageUnit,
)
from app.modules.media.application.pdf_text import (
    PdfAssetVersionChanged,
    PdfPageTextNotFound,
    PdfTextPageTooLong,
    PdfTextUnavailable,
)

__all__ = [
    "CoverUrlResolver",
    "FirstPageCoverPort",
    "PdfAssetVersionChanged",
    "PdfPageTextNotFound",
    "PdfTextPageTooLong",
    "PdfTextUnavailable",
    "ReadOnlyResourcePageIndex",
    "ResolvedResourcePageIndex",
    "ResourcePageIndexProjection",
    "ResourcePageIndexQuery",
    "ResourcePageSource",
    "ResourcePageUnit",
]
