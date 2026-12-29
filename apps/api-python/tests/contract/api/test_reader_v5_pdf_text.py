"""Reader v5 PDF page text uses the authorized original without materialization."""

from __future__ import annotations

import os
import socket
from contextlib import contextmanager
from pathlib import Path

import pytest
from pypdf import PdfWriter
from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject
from sqlalchemy import event
from sqlalchemy.orm import Session

from app.bootstrap.media import resource_preview_render_coordinator
from app.models import (
    Library,
    LibraryReadableResource,
    LibraryResourceAsset,
    LibraryResourceAssetMetadata,
    LibrarySourceNode,
)
from app.modules.media.infrastructure import pdf_text
from tests.contract.api.test_book_resource_detail_queries import (
    _add_book,
    _login,
    _path_key,
)

_RESOURCE = "detail-resource-01"
_ASSET = f"{_RESOURCE}-asset"
_ROUTE = f"/api/reader/v5/resources/{_RESOURCE}/pdf/pages"
_PARAMS = {"assetId": _ASSET, "maxUnits": 65536}


def _write_pdf(path: Path) -> None:
    writer = PdfWriter()
    # Two glyphs with explicit Unicode maps, including a non-BMP character.
    mapping = DecodedStreamObject()
    mapping.set_data(
        b"/CIDInit /ProcSet findresource begin 12 dict begin begincmap\n"
        b"/CMapName /Test def /CMapType 2 def\n"
        b"1 begincodespacerange <00> <FF> endcodespacerange\n"
        b"2 beginbfchar <58> <6C34> <59> <D83DDC1F> endbfchar\n"
        b"endcmap CMapName currentdict /CMap defineresource pop end end"
    )
    font = DictionaryObject(
        {
            NameObject("/Type"): NameObject("/Font"),
            NameObject("/Subtype"): NameObject("/Type1"),
            NameObject("/BaseFont"): NameObject("/Helvetica"),
            NameObject("/ToUnicode"): writer._add_object(mapping),
        }
    )
    fonts = DictionaryObject({NameObject("/F1"): writer._add_object(font)})
    for rotation in (0, 90, 180, 270):
        page = writer.add_blank_page(400, 600)
        page.rotate(rotation)
        page[NameObject("/Resources")] = DictionaryObject({NameObject("/Font"): fonts})
        content = DecodedStreamObject()
        content.set_data(b"BT /F1 20 Tf 30 530 Td (River XY) Tj 0 -45 Td (Page) Tj ET")
        page[NameObject("/Contents")] = writer._add_object(content)
    writer.add_blank_page(600, 400)
    writer.add_js("app.launchURL('https://example.invalid/should-not-run')")
    writer.write(path)


def _seed_pdf(db_session: Session, tmp_path: Path) -> Path:
    _, resources = _add_book(db_session, resource_count=1)
    resource = resources[0]
    resource.format = "PDF"
    resource.adapter_id = "pdf-file"
    library = db_session.get(Library, "test-library")
    source = db_session.get(LibrarySourceNode, resource.source_node_id)
    metadata = db_session.get(LibraryResourceAssetMetadata, _ASSET)
    assert library and source and metadata
    root = tmp_path / "library"
    root.mkdir()
    path = root / "river.pdf"
    _write_pdf(path)
    library.root_path = str(root)
    source.relative_path = source.name = path.name
    source.path_key = _path_key(path.name)
    source.observed_size_bytes = path.stat().st_size
    source.observed_mtime_ns = path.stat().st_mtime_ns
    metadata.mime_type = "application/pdf"
    db_session.commit()
    return path


def _version(client) -> dict[str, str]:
    probe = client.head(f"/api/assets/{_ASSET}")
    assert probe.status_code == 200
    return {"X-Asset-Version": probe.headers["X-Asset-Version"]}


def test_pdf_text_matches_the_asset_version_and_intrinsic_page_rotation(
    client, db_session: Session, tmp_path: Path, monkeypatch
) -> None:
    path = _seed_pdf(db_session, tmp_path)
    _login(client, db_session, role="member", grant_library=True)
    version = _version(client)
    before = (path.stat().st_mtime_ns, path.read_bytes())
    attempts = []

    def reject_network(_socket, target):
        attempts.append(target)
        raise AssertionError("Document actions must never be run")

    monkeypatch.setattr(socket.socket, "connect", reject_network)
    statements = []

    def record_sql(_conn, _cursor, statement, *_args):
        statements.append(statement)

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", record_sql)
    try:
        response = client.get(f"{_ROUTE}/0/text", params=_PARAMS, headers=version)
    finally:
        event.remove(engine, "before_cursor_execute", record_sql)
    assert response.status_code == 200, response.text
    assert response.headers["Cache-Control"] == "no-store"
    data = response.json()["data"]
    assert set(data) == {"text", "boxes"}
    assert data["text"] == "River 水🐟\r\nPage"
    assert len(data["boxes"]) == len(data["text"])
    for scalar, box in zip(data["text"], data["boxes"], strict=True):
        if scalar.isspace():
            assert box is None
        else:
            x1, y1, x2, y2 = box
            assert 0 <= x1 < x2 <= 1 and 0 <= y1 < y2 <= 1
    sources = [sql for sql in statements if '"LibraryResourceAsset"' in sql]
    assert len(sources) == 1
    assert "Metadata" not in sources[0]
    assert not any(sql.startswith(("INSERT", "UPDATE", "DELETE")) for sql in statements)
    left, top, right, bottom = data["boxes"][0]
    assert (left, top) == pytest.approx((0.075, 0.085), abs=0.02)
    for page_index, expected in enumerate(
        (
            [1 - bottom, left, 1 - top, right],
            [1 - right, 1 - bottom, 1 - left, 1 - top],
            [top, 1 - right, bottom, 1 - left],
        ),
        start=1,
    ):
        rotated = client.get(
            f"{_ROUTE}/{page_index}/text", params=_PARAMS, headers=version
        )
        assert rotated.status_code == 200, rotated.text
        result = rotated.json()["data"]
        # PDFium can reorder lines for /Rotate. Compare the same glyph.
        assert sorted(result["text"].splitlines()) == sorted(data["text"].splitlines())
        glyph = result["text"].index("R")
        assert result["boxes"][glyph] == pytest.approx(expected, abs=0.000002)
    blank = client.get(f"{_ROUTE}/4/text", params=_PARAMS, headers=version)
    assert blank.json()["data"] == {"text": "", "boxes": []}
    assert list(path.parent.iterdir()) == [path]
    assert (path.stat().st_mtime_ns, path.read_bytes()) == before
    assert not attempts


def test_pdf_text_requires_access_and_current_pdf_primary_source(
    client, db_session: Session, tmp_path: Path, monkeypatch
) -> None:
    path = _seed_pdf(db_session, tmp_path)
    version = {"X-Asset-Version": "1:0"}
    url = f"{_ROUTE}/0/text"

    def unexpected_read(*_args):
        pytest.fail("An invisible source must never be opened")

    monkeypatch.setattr(pdf_text, "open_original", unexpected_read)
    assert client.get(url, params=_PARAMS, headers=version).status_code == 401
    _login(client, db_session, account="denied@example.com", role="member")
    denied = client.get(url, params=_PARAMS, headers=version)
    assert denied.status_code == 404
    assert denied.json()["error"]["code"] == "RESOURCE_NOT_FOUND"
    assert denied.headers["Cache-Control"] == "no-store"

    _login(client, db_session, account="admin@example.com")
    wrong_asset = client.get(
        url, params={**_PARAMS, "assetId": "other-asset"}, headers=version
    )
    assert wrong_asset.status_code == 404 and wrong_asset.json() == denied.json()
    resource = db_session.get(LibraryReadableResource, _RESOURCE)
    asset = db_session.get(LibraryResourceAsset, _ASSET)
    assert resource and asset
    for entity, field, rejected in (
        (resource, "format", "EPUB"),
        (resource, "enablement_state", "DISABLED"),
        (resource, "import_state", "PENDING"),
        (asset, "role", "SUPPLEMENT"),
        (asset, "import_state", "FAILED"),
    ):
        valid = getattr(entity, field)
        setattr(entity, field, rejected)
        db_session.commit()
        result = client.get(url, params=_PARAMS, headers=version)
        assert result.status_code == 404 and result.json() == denied.json()
        setattr(entity, field, valid)
    db_session.commit()
    outside = tmp_path / "outside.pdf"
    path.rename(outside)
    path.symlink_to(outside)
    blocked = client.get(url, params=_PARAMS, headers=version)
    assert blocked.status_code == 404 and blocked.json() == denied.json()


def test_pdf_text_is_whole_page_or_a_typed_error(
    client, db_session: Session, tmp_path: Path
) -> None:
    path = _seed_pdf(db_session, tmp_path)
    _login(client, db_session)
    version = _version(client)
    url = f"{_ROUTE}/0/text"
    for index in (-1, 5):
        result = client.get(f"{_ROUTE}/{index}/text", params=_PARAMS, headers=version)
        assert result.status_code == 404
    assert client.get(url, params=_PARAMS).status_code == 422
    assert client.get(url, headers=version).status_code == 422
    assert (
        client.get(url, params={**_PARAMS, "maxUnits": 0}, headers=version).status_code
        == 422
    )
    # 14 Unicode scalars but 15 UTF-16 units, including the fish surrogate pair.
    short = client.get(url, params={**_PARAMS, "maxUnits": 14}, headers=version)
    assert short.status_code == 422
    assert short.json()["error"]["code"] == "PDF_TEXT_PAGE_TOO_LONG"
    assert "data" not in short.json()
    exact = client.get(url, params={**_PARAMS, "maxUnits": 15}, headers=version)
    assert exact.json()["data"]["text"] == "River 水🐟\r\nPage"

    path.write_bytes(b"invalid pdf")
    conflict = client.get(url, params=_PARAMS, headers=version)
    assert conflict.status_code == 412
    assert conflict.json()["error"]["code"] == "ASSET_VERSION_CHANGED"
    assert conflict.headers["Cache-Control"] == "no-store"
    malformed = client.get(url, params=_PARAMS, headers=_version(client))
    assert malformed.status_code == 422
    assert malformed.json()["error"]["code"] == "PDF_INVALID"


@pytest.mark.parametrize("replace", [True, False])
def test_pdf_text_rejects_versions_changed_during_read_and_closes_file(
    client, db_session: Session, tmp_path: Path, monkeypatch, replace: bool
) -> None:
    path = _seed_pdf(db_session, tmp_path)
    _login(client, db_session)
    version = _version(client)
    before = path.stat()
    extract = pdf_text._extract
    handles = []

    def change_during_read(handle, page_index, max_units):
        handles.append(handle)
        result = extract(handle, page_index, max_units)
        if replace:
            new = path.with_suffix(".new")
            new.write_bytes(path.read_bytes())
            os.utime(new, ns=(before.st_atime_ns, before.st_mtime_ns))
            new.replace(path)
        else:
            path.write_bytes(b"modified in place")
        return result

    monkeypatch.setattr(pdf_text, "_extract", change_during_read)
    response = client.get(f"{_ROUTE}/0/text", params=_PARAMS, headers=version)
    assert response.status_code == 412
    assert response.json()["error"]["code"] == "ASSET_VERSION_CHANGED"
    assert "data" not in response.json()
    assert len(handles) == 1 and handles[0].closed


def test_pdf_details_preview_and_text_share_the_native_slot_outside_transactions(
    client, db_session: Session, tmp_path: Path, monkeypatch
) -> None:
    _seed_pdf(db_session, tmp_path)
    _login(client, db_session)
    version = _version(client)
    coordinator = resource_preview_render_coordinator
    reserve = coordinator.pdf_render_slot
    transactions = []

    @contextmanager
    def observe_slot():
        transactions.append(db_session.in_transaction())
        with reserve():
            yield

    monkeypatch.setattr(coordinator, "pdf_render_slot", observe_slot)
    details = client.get(f"/api/books/detail-book/resources/{_RESOURCE}/reading-units")
    assert details.status_code == 200, details.text
    assert len(details.json()["data"]["units"]) == 5
    preview = client.get(f"/api/resources/{_RESOURCE}/previews/0")
    assert preview.status_code == 200
    page = client.get(f"{_ROUTE}/0/text", params=_PARAMS, headers=version)
    assert page.status_code == 200, page.text
    assert transactions == [False, False, False]
