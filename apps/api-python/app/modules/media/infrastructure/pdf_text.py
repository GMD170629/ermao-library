"""Read a single physical page through a checked descriptor, without running forms."""

from __future__ import annotations

import ctypes
import math
import os
import stat
from contextlib import closing
from importlib import import_module
from pathlib import Path
from types import ModuleType
from typing import BinaryIO

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.authorization import AuthorizationContext, resource_visibility_predicate
from app.core.exception_diagnostics import capture_exception
from app.models import (
    Library,
    LibraryReadableResource,
    LibraryResourceAsset,
    LibrarySourceNode,
)
from app.modules.media.application.pdf_text import (
    PdfAssetVersionChanged,
    PdfPageText,
    PdfPageTextNotFound,
    PdfTextBox,
    PdfTextPageTooLong,
    PdfTextSource,
    PdfTextUnavailable,
)
from app.modules.media.infrastructure.original_file import (
    asset_version,
    open_original,
    safe_source_path,
)
from app.modules.media.infrastructure.page_image import ResourcePreviewRenderCoordinator


class SqlAlchemyPdfTextSources:
    def __init__(self, db: Session) -> None:
        self._db = db

    def find_visible(
        self, actor: AuthorizationContext, resource_id: str, asset_id: str
    ) -> PdfTextSource | None:
        row = self._db.execute(
            select(Library.root_path, LibrarySourceNode.relative_path)
            .select_from(LibraryReadableResource)
            .join(
                LibraryResourceAsset,
                LibraryResourceAsset.resource_id == LibraryReadableResource.id,
            )
            .join(
                LibrarySourceNode,
                LibrarySourceNode.id == LibraryResourceAsset.source_node_id,
            )
            .join(Library, Library.id == LibraryReadableResource.library_id)
            .where(
                LibraryReadableResource.id == resource_id,
                resource_visibility_predicate(actor),
                LibraryReadableResource.format == "PDF",
                LibraryResourceAsset.id == asset_id,
                LibraryResourceAsset.library_id == LibraryReadableResource.library_id,
                LibraryResourceAsset.role == "PRIMARY",
                LibraryResourceAsset.import_state == "READY",
                LibrarySourceNode.id == LibraryReadableResource.source_node_id,
                LibrarySourceNode.library_id == LibraryReadableResource.library_id,
                LibrarySourceNode.physical_kind == "REGULAR_FILE",
            )
        ).one_or_none()
        return None if row is None else PdfTextSource(row.root_path, row.relative_path)


# A square virtual device normalizes both axes. PDFium applies CropBox and the
# page's intrinsic /Rotate; the client applies its own crop and rotation later.
_DEVICE_EDGE = 1_000_000


def _device_point(
    raw: ModuleType, page: object, x: float, y: float
) -> tuple[float, float]:
    dx, dy = ctypes.c_int(), ctypes.c_int()
    if not raw.FPDF_PageToDevice(
        page, 0, 0, _DEVICE_EDGE, _DEVICE_EDGE, 0, x, y, dx, dy
    ):
        raise PdfTextUnavailable
    return (
        min(1.0, max(0.0, dx.value / _DEVICE_EDGE)),
        min(1.0, max(0.0, dy.value / _DEVICE_EDGE)),
    )


def _char_box(
    raw: ModuleType, page: object, text_page: object, index: int
) -> PdfTextBox | None:
    bounds = [ctypes.c_double() for _ in range(4)]
    if not raw.FPDFText_GetCharBox(text_page, index, *bounds):
        return None
    if not all(math.isfinite(coord.value) for coord in bounds):
        raise PdfTextUnavailable
    left, right, bottom, top = (coord.value for coord in bounds)
    x1, y1 = _device_point(raw, page, left, top)
    x2, y2 = _device_point(raw, page, right, bottom)
    if x1 == x2 or y1 == y2:
        return None
    return min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2)


def _page_text(
    raw: ModuleType, page: object, text_page: object, count: int, max_units: int
) -> PdfPageText:
    # PDFium may return a full scalar or two UTF-16 surrogates. Preserve its
    # reading order (including generated CR/LF) with one box per output scalar.
    if count > max_units:
        raise PdfTextPageTooLong
    chars: list[str] = []
    boxes: list[PdfTextBox | None] = []
    units = index = 0
    while index < count:
        value = raw.FPDFText_GetUnicode(text_page, index)
        start = index
        index += 1
        if 0xD800 <= value <= 0xDBFF and index < count:
            low = raw.FPDFText_GetUnicode(text_page, index)
            if 0xDC00 <= low <= 0xDFFF:
                value = 0x10000 + ((value - 0xD800) << 10) + low - 0xDC00
                index += 1
        if 0xD800 <= value <= 0xDFFF or value > 0x10FFFF:
            raise PdfTextUnavailable
        units += 2 if value > 0xFFFF else 1
        if units > max_units:
            raise PdfTextPageTooLong
        char = chr(value or 0xFFFD)
        chars.append(char)
        box = None if char.isspace() else _char_box(raw, page, text_page, start)
        if index > start + 1:
            other = _char_box(raw, page, text_page, start + 1)
            if other and box:
                box = (
                    min(box[0], other[0]),
                    min(box[1], other[1]),
                    max(box[2], other[2]),
                    max(box[3], other[3]),
                )
            else:
                box = box or other
        boxes.append(box)
    return PdfPageText("".join(chars), tuple(boxes))


def _extract(handle: BinaryIO, page_index: int, max_units: int) -> PdfPageText:
    pdfium = import_module("pypdfium2")
    raw = import_module("pypdfium2.raw")
    with closing(pdfium.PdfDocument(handle)) as document:
        if not 0 <= page_index < len(document):
            raise PdfPageTextNotFound
        with (
            closing(document[page_index]) as page,
            closing(page.get_textpage()) as text_page,
        ):
            return _page_text(raw, page, text_page, text_page.count_chars(), max_units)


def _verify_original(handle: BinaryIO, path: Path, initial: os.stat_result) -> None:
    # Recheck both descriptor and pathname. A replacement may have the same
    # byte count and millisecond timestamp but a different file identity.
    current = os.fstat(handle.fileno())
    if (
        current.st_size != initial.st_size
        or current.st_mtime_ns != initial.st_mtime_ns
        or current.st_ctime_ns != initial.st_ctime_ns
        or path.resolve(strict=True) != path
        or not os.path.samestat(current, path.stat(follow_symlinks=False))
    ):
        raise PdfAssetVersionChanged


class PdfiumPageTextReader:
    def __init__(self, coordinator: ResourcePreviewRenderCoordinator) -> None:
        self._coordinator = coordinator

    def read(
        self,
        source: PdfTextSource,
        page_index: int,
        expected_version: str,
        max_units: int,
    ) -> PdfPageText:
        with self._coordinator.pdf_render_slot():
            path = safe_source_path(source.root, source.relative_path)
            if path is None:
                raise PdfPageTextNotFound
            try:
                handle = open_original(path)
            except OSError as error:
                capture_exception(error, persist=False)
                raise PdfPageTextNotFound from error
            with handle:
                initial = os.fstat(handle.fileno())
                if not stat.S_ISREG(initial.st_mode):
                    raise PdfPageTextNotFound
                if asset_version(initial) != expected_version:
                    raise PdfAssetVersionChanged
                try:
                    _verify_original(handle, path, initial)
                    try:
                        return _extract(handle, page_index, max_units)
                    finally:
                        _verify_original(handle, path, initial)
                except OSError as error:
                    capture_exception(error, persist=False)
                    raise PdfAssetVersionChanged from error
                except (RuntimeError, TypeError, ValueError, OverflowError) as error:
                    capture_exception(error, persist=False)
                    raise PdfTextUnavailable from error
