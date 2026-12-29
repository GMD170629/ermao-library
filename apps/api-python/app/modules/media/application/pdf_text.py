"""Extract text for one page of an authorized, version-pinned original."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from typing import Protocol

from app.core.authorization import AuthorizationContext

PdfTextBox = tuple[float, float, float, float]


@dataclass(frozen=True, slots=True)
class PdfTextSource:
    root: str
    relative_path: str


@dataclass(frozen=True, slots=True)
class PdfPageText:
    text: str
    boxes: tuple[PdfTextBox | None, ...]


class PdfPageTextNotFound(Exception):
    """The requested resource, original or physical page is not accessible."""


class PdfAssetVersionChanged(Exception):
    """The original no longer matches the version being read."""


class PdfTextPageTooLong(Exception):
    """The full page exceeds the caller's UTF-16 capacity."""


class PdfTextUnavailable(Exception):
    """The original cannot be decoded as a PDF."""


class PdfTextSources(Protocol):
    def find_visible(
        self, actor: AuthorizationContext, resource_id: str, asset_id: str
    ) -> PdfTextSource | None: ...


class PdfTextReader(Protocol):
    def read(
        self,
        source: PdfTextSource,
        page_index: int,
        expected_version: str,
        max_units: int,
    ) -> PdfPageText: ...


class GetPdfPageText:
    def __init__(
        self,
        sources: PdfTextSources,
        reader: PdfTextReader,
        release_read: Callable[[], None],
    ) -> None:
        self._sources = sources
        self._reader = reader
        self._release_read = release_read

    def execute(
        self,
        *,
        actor: AuthorizationContext,
        resource_id: str,
        asset_id: str,
        page_index: int,
        expected_version: str,
        max_units: int,
    ) -> PdfPageText:
        if page_index < 0:
            raise PdfPageTextNotFound
        source = self._sources.find_visible(actor, resource_id, asset_id)
        if source is None:
            raise PdfPageTextNotFound
        # Do not hold a database transaction while queuing for PDFium or reading.
        self._release_read()
        return self._reader.read(source, page_index, expected_version, max_units)
