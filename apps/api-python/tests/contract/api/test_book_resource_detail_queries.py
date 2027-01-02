"""Contract coverage for the canonical Book/ReadableResource/Asset surface."""

from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile

from PIL import Image
from sqlalchemy import select

from app.core.auth import hash_password
from app.main import create_app
from app.models import (
    Library,
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibraryResourceAssetMetadata,
    LibraryResourceAssetNavigation,
    LibrarySourceNode,
    LibrarySourceNodeMetadata,
    ReadableResourceNavigationUnit,
    ReaderResourceProgressV5,
)
from app.models.auth import User, UserLibraryAccess
from app.models.organize import MetadataWritebackOperation, OrganizePolicy
from app.modules.metadata.application.opf import parse_opf_metadata
from app.services.metadata_file_writeback import process_next_metadata_writeback


def _path_key(relative_path: str) -> str:
    return "v1:" + hashlib.sha256(relative_path.encode()).hexdigest()


def _source_node(
    node_id: str,
    relative_path: str,
    *,
    physical_kind: str = "REGULAR_FILE",
    size: int | None = 100,
    parent_id: str | None = None,
) -> LibrarySourceNode:
    return LibrarySourceNode(
        id=node_id,
        library_id="test-library",
        parent_id=parent_id,
        parent_physical_kind="DIRECTORY" if parent_id else None,
        relative_path=relative_path,
        path_key=_path_key(relative_path),
        name=relative_path.rsplit("/", 1)[-1],
        physical_kind=physical_kind,
        observed_size_bytes=size if physical_kind != "DIRECTORY" else None,
        observed_mtime_ns=0,
        observed_at=datetime.now(UTC),
    )


def _add_book(
    db_session,
    *,
    book_id: str = "detail-book",
    resource_count: int = 3,
    book_physical_kind: str = "DIRECTORY",
) -> tuple[LibraryBook, list[LibraryReadableResource]]:
    book_node = _source_node(
        f"{book_id}-node",
        f"{book_id}/" if book_physical_kind == "DIRECTORY" else f"{book_id}.epub",
        physical_kind=book_physical_kind,
        size=None if book_physical_kind == "DIRECTORY" else 100,
    )
    book = LibraryBook(
        id=book_id,
        library_id="test-library",
        source_node_id=book_node.id,
    )
    db_session.add(book_node)
    db_session.flush()
    db_session.add(book)
    db_session.flush()
    db_session.add(
        LibraryBookMetadata(
            book_id=book_id,
            title="Detail book",
            normalized_title="detail book",
            author="Author",
        )
    )
    db_session.flush()

    resources: list[LibraryReadableResource] = []
    for index in range(resource_count):
        resource_id = f"detail-resource-{index + 1:02d}"
        relative_path = f"{book_id}/resource-{index + 1:02d}.epub"
        source_node = _source_node(
            f"{resource_id}-node", relative_path, size=(index + 1) * 100
        )
        resource = LibraryReadableResource(
            id=resource_id,
            library_id="test-library",
            book_id=book_id,
            source_node_id=source_node.id,
            adapter_id="epub-file",
            adapter_version="1",
            format="EPUB",
            import_state="READY",
        )
        resources.append(resource)
        db_session.add(source_node)
        db_session.flush()
        db_session.add(resource)
        db_session.flush()
        db_session.add(
            LibraryReadableResourceMetadata(
                resource_id=resource_id,
                title=f"Resource {index + 1}",
                resource_index=index + 1,
                chapter_count=index + 2,
            )
        )
        db_session.flush()
        db_session.add(
            LibraryResourceAsset(
                id=f"{resource_id}-asset",
                library_id="test-library",
                resource_id=resource_id,
                source_node_id=source_node.id,
                source_node_physical_kind="REGULAR_FILE",
                role="PRIMARY",
                import_state="READY",
                sequence_index=0,
            )
        )
        db_session.flush()
        db_session.add(
            LibraryResourceAssetMetadata(
                asset_id=f"{resource_id}-asset",
                mime_type="application/epub+zip",
            )
        )
        db_session.add(
            LibraryResourceAssetNavigation(
                asset_id=f"{resource_id}-asset",
                chapter_count=index + 2,
            )
        )
        db_session.flush()
    return book, resources


def _login(
    client,
    db_session,
    *,
    account: str = "detail@example.com",
    role: str = "admin",
    grant_library: bool = False,
) -> User:
    user = User(
        id=f"user-{account.split('@', 1)[0]}",
        account=account,
        name="Detail reader",
        password_hash=hash_password("detail-password"),
        role=role,
    )
    db_session.add(user)
    db_session.flush()
    if grant_library:
        db_session.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    db_session.commit()
    response = client.post(
        "/api/auth/login",
        json={"account": account, "password": "detail-password"},
    )
    assert response.status_code == 200, response.text
    return user


def _png_cover() -> bytes:
    output = BytesIO()
    Image.new("RGB", (40, 60), color=(201, 92, 48)).save(output, format="PNG")
    return output.getvalue()


def test_book_detail_is_bounded_and_projects_resource_assets(
    client, db_session
) -> None:
    user = _login(client, db_session)
    _book, resources = _add_book(db_session, resource_count=12)
    db_session.add(
        ReaderResourceProgressV5(
            id="detail-progress",
            user_id=user.id,
            resource_id=resources[1].id,
            client_id="detail-client",
            mutation_id="00000000-0000-4000-8000-000000000001",
            locator_json="{}",
            presentation_json=(
                '{"displayPercent":42.5,"totalProgression":0.425,'
                '"currentHref":null,"chapter":null,"page":null,"playback":null}'
            ),
            display_percent=42.5,
            total_progression=0.425,
            captured_at=datetime.now(UTC),
            received_at=datetime.now(UTC),
            updated_at=datetime.now(UTC),
            revision=1,
        )
    )
    db_session.commit()

    response = client.get("/api/books/detail-book")
    assert response.status_code == 200, response.text
    payload = response.json()["data"]["book"]
    assert payload["id"] == "detail-book"
    assert payload["title"] == "Detail book"
    assert [item["id"] for item in payload["resources"]] == [
        "detail-resource-01",
        "detail-resource-02",
        "detail-resource-03",
        "detail-resource-04",
        "detail-resource-05",
        "detail-resource-06",
        "detail-resource-07",
        "detail-resource-08",
        "detail-resource-09",
        "detail-resource-10",
        "detail-resource-11",
        "detail-resource-12",
    ]
    selected = next(
        item for item in payload["resources"] if item["id"] == "detail-resource-02"
    )
    assert selected["resourceCompleted"] is False
    assert selected["progress"] == 42.5
    assert selected["assets"][0]["resourceId"] == selected["id"]
    assert selected["assets"][0]["url"] == "/api/assets/detail-resource-02-asset"
    assert selected["assets"][0]["downloadUrl"] == (
        "/api/assets/detail-resource-02-asset?download=true"
    )
    assert selected["assets"][0].get("path") is None


def test_resource_asset_paths_are_real_files_and_urls_remain_transport_addresses(
    client, db_session, tmp_path: Path
) -> None:
    _login(client, db_session, account="paths@example.com")
    _, resources = _add_book(db_session, resource_count=2)
    library = db_session.get(Library, "test-library")
    assert library is not None
    library.root_path = str(tmp_path)
    expected = []
    for index, resource in enumerate(resources):
        node = db_session.get(LibrarySourceNode, resource.source_node_id)
        assert node is not None
        node.relative_path = f"中文目录/子 目录/图书 {index}.epub"
        node.path_key = _path_key(node.relative_path)
        node.name = f"图书 {index}.epub"
        path = tmp_path / node.relative_path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"original")
        expected.append(str(path))
    db_session.commit()

    for endpoint in ["/api/books/detail-book", "/api/books/detail-book/resources"]:
        response = client.get(endpoint)
        assert response.status_code == 200, response.text
        data = response.json()["data"]
        projected = data["book"]["resources"] if "book" in data else data["resources"]
        assert [resource["assets"][0]["path"] for resource in projected] == expected
        for resource in projected:
            asset = resource["assets"][0]
            assert asset["url"] == f"/api/assets/{asset['id']}"
            assert asset["downloadUrl"] == f"/api/assets/{asset['id']}?download=true"
    assert all(Path(path).read_bytes() == b"original" for path in expected)

    _login(client, db_session, account="paths-denied@example.com", role="member")
    for endpoint in [
        "/api/books/detail-book",
        "/api/books/detail-book/resources",
        "/api/resources/detail-resource-01",
    ]:
        denied = client.get(endpoint)
        assert denied.status_code == 404
        assert all(path not in denied.text for path in expected)


def test_book_resource_query_pages_deterministically(client, db_session) -> None:
    _login(client, db_session, account="page@example.com")
    _add_book(db_session, resource_count=5)
    db_session.commit()

    response = client.get(
        "/api/books/detail-book/resources",
        params={"page": 2, "pageSize": 2},
    )
    assert response.status_code == 200, response.text
    payload = response.json()["data"]
    assert payload["bookId"] == "detail-book"
    assert payload["page"] == 2
    assert payload["pageSize"] == 2
    assert payload["total"] == 5
    assert payload["totalPages"] == 3
    assert [item["id"] for item in payload["resources"]] == [
        "detail-resource-03",
        "detail-resource-04",
    ]


def test_book_contents_browses_source_tree_with_resource_overlay(
    client, db_session
) -> None:
    _login(client, db_session, account="contents@example.com")
    book, resources = _add_book(db_session, resource_count=1)
    root_id = book.source_node_id
    folder = _source_node(
        "contents-folder",
        "detail-book/第一卷",
        physical_kind="DIRECTORY",
        size=None,
        parent_id=root_id,
    )
    outside = _source_node(
        "outside-folder", "outside", physical_kind="DIRECTORY", size=None
    )
    db_session.add_all([folder, outside])
    db_session.flush()
    resource_node = db_session.get(LibrarySourceNode, resources[0].source_node_id)
    assert resource_node is not None
    resource_node.parent_id = folder.id
    resource_node.parent_physical_kind = "DIRECTORY"
    resource_node.relative_path = "detail-book/第一卷/resource-01.epub"
    resource_node.path_key = _path_key(resource_node.relative_path)
    db_session.commit()

    root_response = client.get("/api/books/detail-book/contents")
    assert root_response.status_code == 200, root_response.text
    root_payload = root_response.json()["data"]
    assert root_payload["currentSourceNodeId"] == root_id
    assert root_payload["breadcrumbs"] == []
    assert [entry["sourceNodeId"] for entry in root_payload["entries"]] == [folder.id]
    assert root_payload["entries"][0]["kind"] == "FOLDER"
    assert root_payload["entries"][0]["hasChildren"] is True
    assert root_payload["entries"][0]["representativeResourceId"] == resources[0].id

    folder_response = client.get(
        "/api/books/detail-book/contents", params={"sourceNodeId": folder.id}
    )
    assert folder_response.status_code == 200, folder_response.text
    folder_payload = folder_response.json()["data"]
    assert [crumb["sourceNodeId"] for crumb in folder_payload["breadcrumbs"]] == [
        folder.id
    ]
    assert folder_payload["parentSourceNodeId"] == root_id
    assert folder_payload["currentNode"]["title"] == "第一卷"
    assert folder_payload["currentResourceIds"] == [resources[0].id]
    assert folder_payload["entries"][0]["resourceId"] == resources[0].id

    update_response = client.patch(
        f"/api/books/detail-book/source-nodes/{folder.id}",
        json={"title": "彩色珍藏版", "description": "测试版本简介"},
    )
    assert update_response.status_code == 200, update_response.text
    db_session.expire_all()
    metadata = db_session.get(LibrarySourceNodeMetadata, folder.id)
    assert metadata is not None
    assert (metadata.title, metadata.description) == ("彩色珍藏版", "测试版本简介")
    renamed_response = client.get(
        "/api/books/detail-book/contents", params={"sourceNodeId": folder.id}
    )
    assert renamed_response.json()["data"]["currentNode"]["title"] == "彩色珍藏版"

    outside_response = client.get(
        "/api/books/detail-book/contents", params={"sourceNodeId": outside.id}
    )
    assert outside_response.status_code == 404
    assert outside_response.json()["error"]["code"] == "BOOK_CONTENTS_NOT_FOUND"


def test_book_contents_marks_directory_resource_tracks_as_non_nested(
    client, db_session
) -> None:
    _login(client, db_session, account="directory-resource@example.com")
    book, resources = _add_book(db_session, resource_count=1)
    for asset in db_session.scalars(
        select(LibraryResourceAsset).where(
            LibraryResourceAsset.resource_id == resources[0].id
        )
    ):
        db_session.delete(asset)
    db_session.flush()
    resource_node = db_session.get(LibrarySourceNode, resources[0].source_node_id)
    assert resource_node is not None
    resource_node.parent_id = book.source_node_id
    resource_node.parent_physical_kind = "DIRECTORY"
    resource_node.physical_kind = "DIRECTORY"
    resource_node.observed_size_bytes = None
    resource_node.relative_path = "detail-book/第一卷"
    resource_node.path_key = _path_key(resource_node.relative_path)
    resource_node.name = "第一卷"
    track = _source_node(
        "track-01",
        "detail-book/第一卷/01.mp3",
        parent_id=resource_node.id,
    )
    db_session.add(track)
    db_session.commit()

    payload = client.get(f"/api/books/{book.id}/contents").json()["data"]
    entry = payload["entries"][0]
    assert entry["kind"] == "FOLDER"
    assert entry["resourceId"] == resources[0].id
    assert entry["hasChildren"] is False


def test_book_contents_preserves_navigation_to_nested_resources(
    client, db_session
) -> None:
    _login(client, db_session, account="nested-resource@example.com")
    book, resources = _add_book(db_session, resource_count=2)
    for asset in db_session.scalars(
        select(LibraryResourceAsset).where(
            LibraryResourceAsset.resource_id.in_(
                [resource.id for resource in resources]
            )
        )
    ):
        db_session.delete(asset)
    db_session.flush()
    parent_node = db_session.get(LibrarySourceNode, resources[0].source_node_id)
    child_node = db_session.get(LibrarySourceNode, resources[1].source_node_id)
    assert parent_node is not None and child_node is not None
    parent_node.parent_id = book.source_node_id
    parent_node.parent_physical_kind = "DIRECTORY"
    parent_node.physical_kind = "DIRECTORY"
    parent_node.observed_size_bytes = None
    parent_node.relative_path = "detail-book/混合分卷"
    parent_node.path_key = _path_key(parent_node.relative_path)
    parent_node.name = "混合分卷"
    child_node.physical_kind = "DIRECTORY"
    child_node.observed_size_bytes = None
    child_node.parent_id = parent_node.id
    child_node.parent_physical_kind = "DIRECTORY"
    child_node.relative_path = "detail-book/混合分卷/子分卷"
    child_node.path_key = _path_key(child_node.relative_path)
    child_node.name = "子分卷"
    db_session.commit()

    payload = client.get(f"/api/books/{book.id}/contents").json()["data"]
    entry = payload["entries"][0]
    assert entry["resourceId"] == resources[0].id
    assert entry["hasChildren"] is True


def test_source_node_edit_respects_opf_setting_and_publishes_its_own_cover(
    client, db_session, test_settings, tmp_path: Path
) -> None:
    _login(client, db_session, account="directory-cover@example.com")
    book, _resources = _add_book(db_session, resource_count=0)
    library_root = tmp_path / "library"
    directory_path = library_root / "detail-book" / "第一卷"
    directory_path.mkdir(parents=True)
    library = db_session.get(Library, "test-library")
    assert library is not None
    library.root_path = str(library_root)
    folder = _source_node(
        "directory-cover-folder",
        "detail-book/第一卷",
        physical_kind="DIRECTORY",
        size=None,
        parent_id=book.source_node_id,
    )
    db_session.add(folder)
    db_session.commit()

    disabled_response = client.patch(
        f"/api/books/{book.id}/source-nodes/{folder.id}",
        json={"title": "关闭写回", "description": "只保存数据库"},
    )
    assert disabled_response.status_code == 200, disabled_response.text
    assert db_session.scalar(select(MetadataWritebackOperation)) is None

    db_session.add(OrganizePolicy(id="default", write_metadata_to_files=True))
    db_session.commit()
    response = client.put(
        f"/api/books/{book.id}/source-nodes/{folder.id}",
        data={"title": "彩色珍藏版", "description": "目录自己的简介"},
        files={"cover": ("directory.png", _png_cover(), "image/png")},
    )
    assert response.status_code == 200, response.text
    db_session.expire_all()
    metadata = db_session.get(LibrarySourceNodeMetadata, folder.id)
    assert metadata is not None
    assert metadata.title == "彩色珍藏版"
    assert metadata.description == "目录自己的简介"
    assert metadata.cover_status == "READY"
    assert metadata.cover_path == f"covers/source-nodes/{folder.id}.png"
    book_metadata = db_session.get(LibraryBookMetadata, book.id)
    assert book_metadata is not None
    assert book_metadata.title == "Detail book"
    assert book_metadata.cover_path is None
    assert (test_settings.resolved_storage_root / metadata.cover_path).is_file()
    operation = db_session.scalar(select(MetadataWritebackOperation))
    assert operation is not None
    assert operation.source_node_id == folder.id
    assert operation.resource_id is None

    contents = client.get(f"/api/books/{book.id}/contents").json()["data"]
    entry = next(
        item for item in contents["entries"] if item["sourceNodeId"] == folder.id
    )
    assert entry["coverUrl"].startswith(
        f"/api/books/{book.id}/source-nodes/{folder.id}/cover?v="
    )
    cover_response = client.get(entry["coverUrl"])
    assert cover_response.status_code == 200
    assert cover_response.headers["content-type"] == "image/png"

    assert process_next_metadata_writeback(db_session, test_settings) is True
    assert process_next_metadata_writeback(db_session, test_settings) is True
    opf = parse_opf_metadata((directory_path / "metadata.opf").read_bytes())
    assert opf.title == "彩色珍藏版"
    assert opf.description == "目录自己的简介"
    assert (directory_path / "metadata.cover.png").is_file()


def test_book_anchor_file_presentation_projects_explicit_cover_to_book(
    client, db_session, test_settings
) -> None:
    _login(client, db_session, account="file-book-cover@example.com")
    book, _resources = _add_book(
        db_session,
        book_id="flat-file-book",
        resource_count=0,
        book_physical_kind="REGULAR_FILE",
    )
    db_session.commit()

    response = client.put(
        f"/api/books/{book.id}/source-nodes/{book.source_node_id}",
        data={"title": "显式书名", "description": "显式简介"},
        files={"cover": ("book.png", _png_cover(), "image/png")},
    )
    assert response.status_code == 200, response.text

    db_session.expire_all()
    source_metadata = db_session.get(LibrarySourceNodeMetadata, book.source_node_id)
    book_metadata = db_session.get(LibraryBookMetadata, book.id)
    assert source_metadata is not None
    assert book_metadata is not None
    expected_path = f"covers/source-nodes/{book.source_node_id}.png"
    assert source_metadata.cover_path == expected_path
    assert book_metadata.cover_path == expected_path
    assert book_metadata.cover_status == "READY"
    assert (test_settings.resolved_storage_root / expected_path).is_file()

    payload = client.get(f"/api/books/{book.id}").json()["data"]["book"]
    assert payload["title"] == "显式书名"
    assert payload["description"] == "显式简介"
    assert payload["coverStatus"] == "READY"


def test_reading_units_are_scoped_to_one_book_resource(client, db_session) -> None:
    _login(client, db_session, account="units@example.com")
    _add_book(db_session, resource_count=2)
    db_session.add_all(
        [
            ReadableResourceNavigationUnit(
                id="unit-one",
                resource_id="detail-resource-01",
                asset_id="detail-resource-01-asset",
                unit_type="chapter",
                title="Chapter 1",
                href="chapter-1.xhtml",
                media_type="application/xhtml+xml",
                sort_order=0,
                metadata_json=json.dumps({"chapter": 1}),
            ),
            ReadableResourceNavigationUnit(
                id="unit-two",
                resource_id="detail-resource-02",
                asset_id="detail-resource-02-asset",
                unit_type="chapter",
                title="Other chapter",
                href="other.xhtml",
                media_type="application/xhtml+xml",
                sort_order=0,
                metadata_json="{}",
            ),
        ]
    )
    db_session.commit()

    response = client.get(
        "/api/books/detail-book/resources/detail-resource-01/reading-units"
    )
    assert response.status_code == 200, response.text
    data = response.json()["data"]
    assert data["bookId"] == "detail-book"
    assert data["resourceId"] == "detail-resource-01"
    assert [unit["id"] for unit in data["units"]] == ["unit-one"]
    assert data["units"][0] == {
        "id": "unit-one",
        "unitType": "chapter",
        "title": "Chapter 1",
        "href": "chapter-1.xhtml",
        "sortOrder": 0,
        "assetId": "detail-resource-01-asset",
        "pageNumber": None,
        "mediaType": "application/xhtml+xml",
        "previewUrl": None,
        "level": None,
        "durationMs": None,
        "discNumber": None,
        "trackNumber": None,
        "metadataJson": '{"chapter": 1}',
        "navigationKey": None,
    }
    assert data["page"] == {"page": 1, "pageSize": 50, "total": 1, "totalPages": 1}


def test_reading_units_project_exact_current_chapter_for_read_states(
    client, db_session
) -> None:
    user = _login(client, db_session, account="chapter-state@example.com")
    _add_book(db_session, resource_count=1)
    db_session.add_all(
        [
            ReadableResourceNavigationUnit(
                id=f"detail-resource-01:chapter-{index}",
                resource_id="detail-resource-01",
                asset_id="detail-resource-01-asset",
                unit_type="chapter",
                title=f"Chapter {index + 1}",
                href=f"OEBPS/Text/chapter-{index + 1}.xhtml",
                media_type="application/xhtml+xml",
                sort_order=index,
                metadata_json=json.dumps(
                    {
                        "readingOrderPosition": index + 1,
                        "navigationKey": f"chapter-{index}",
                    }
                ),
            )
            for index in range(5)
        ]
    )
    progress = ReaderResourceProgressV5(
        id="chapter-state-progress",
        user_id=user.id,
        resource_id="detail-resource-01",
        client_id="chapter-state-client",
        mutation_id="00000000-0000-4000-8000-000000000003",
        locator_json='{"opaque":true}',
        presentation_json=(
            '{"displayPercent":1,"totalProgression":0.01,'
            '"currentHref":"OEBPS/Text/chapter-4.xhtml",'
            '"chapter":{"navigationKey":"chapter-3","href":"OEBPS/Text/chapter-4.xhtml",'
            '"title":"Chapter 4","index":3},"page":null,"playback":null}'
        ),
        display_percent=1,
        total_progression=0.01,
        current_href="OEBPS/Text/chapter-4.xhtml",
        chapter_href="OEBPS/Text/chapter-4.xhtml",
        chapter_title="Chapter 4",
        chapter_index=3,
        captured_at=datetime.now(UTC),
        received_at=datetime.now(UTC),
        updated_at=datetime.now(UTC),
        revision=1,
    )
    db_session.add(progress)
    db_session.commit()

    response = client.get(
        "/api/books/detail-book/resources/detail-resource-01/reading-units"
    )

    assert response.status_code == 200, response.text
    data = response.json()["data"]
    assert data["currentHref"] == "OEBPS/Text/chapter-4.xhtml"
    assert data["currentChapterIndex"] == 3
    assert data["currentChapterTitle"] == "Chapter 4"
    assert data["currentChapterSortOrder"] == 3

    progress.current_href = "OEBPS/Text/split-resource.xhtml"
    progress.presentation_json = (
        '{"displayPercent":1,"totalProgression":0.01,'
        '"currentHref":"OEBPS/Text/split-resource.xhtml",'
        '"chapter":{"navigationKey":"chapter-3","href":"OEBPS/Text/chapter-4.xhtml",'
        '"title":"Chapter 4","index":3},"page":null,"playback":null}'
    )
    db_session.commit()
    position_response = client.get(
        "/api/books/detail-book/resources/detail-resource-01/reading-units"
    )
    position_data = position_response.json()["data"]
    assert position_data["currentChapterIndex"] == 3
    assert position_data["currentChapterTitle"] == "Chapter 4"

    db_session.add(
        ReadableResourceNavigationUnit(
            id="chapter-state-ambiguous",
            resource_id="detail-resource-01",
            asset_id="detail-resource-01-asset",
            unit_type="chapter",
            title="Ambiguous anchor",
            href="OEBPS/Text/split-resource.xhtml#anchor",
            media_type="application/xhtml+xml",
            sort_order=30,
            metadata_json=json.dumps({"readingOrderPosition": 4}),
        )
    )
    db_session.commit()
    ambiguous_response = client.get(
        "/api/books/detail-book/resources/detail-resource-01/reading-units"
    )
    ambiguous_data = ambiguous_response.json()["data"]
    # v5 takes the chapter projection from the client presentation.  Adding
    # an ambiguous navigation href must not make the server inspect Locator
    # bytes or replace the explicitly reported chapter.
    assert ambiguous_data["currentChapterIndex"] == 3
    assert ambiguous_data["currentChapterTitle"] == "Chapter 4"


def test_reading_units_preserve_group_and_shared_key_on_http_boundary(
    client, db_session
) -> None:
    _login(client, db_session, account="chapter-group@example.com")
    _add_book(db_session, resource_count=1)
    db_session.add(
        ReadableResourceNavigationUnit(
            id="detail-resource-01:chapter-0",
            resource_id="detail-resource-01",
            asset_id="detail-resource-01-asset",
            unit_type="chapter",
            title="Part",
            href="",
            sort_order=0,
            metadata_json=json.dumps({"navigationKey": "chapter-0", "level": 0}),
        )
    )
    db_session.commit()
    response = client.get(
        "/api/books/detail-book/resources/detail-resource-01/reading-units"
    )
    assert response.status_code == 200
    group = response.json()["data"]["units"][0]
    assert response.json()["data"]["chapterCount"] == 0
    assert group["href"] is None
    assert group["navigationKey"] == "chapter-0"
    assert group["title"] == "Part"


def test_resource_details_preserve_member_scope_and_anti_enumeration(
    client, db_session
) -> None:
    _add_book(db_session, resource_count=1)
    db_session.commit()
    path = "/api/books/detail-book/resources/detail-resource-01/reading-units"
    assert client.get(path).status_code == 401

    _login(
        client,
        db_session,
        account="member-with-access@example.com",
        role="member",
        grant_library=True,
    )
    assert client.get(path).status_code == 200

    _login(
        client,
        db_session,
        account="member-without-access@example.com",
        role="member",
    )
    denied = client.get(path)
    assert denied.status_code == 404
    assert denied.json()["error"]["code"] == "RESOURCE_NOT_FOUND"


def test_audio_reading_units_preserve_complete_v5_presentation(
    client, db_session, tmp_path: Path
) -> None:
    _login(client, db_session, account="sync03-presentation@example.com")
    _book, resources = _add_book(db_session, resource_count=1)
    resource = resources[0]
    resource.format = "M4B"
    resource.adapter_id = "audio-file"
    library = db_session.get(Library, "test-library")
    node = db_session.get(LibrarySourceNode, resource.source_node_id)
    asset_id = f"{resource.id}-asset"
    metadata = db_session.get(LibraryResourceAssetMetadata, asset_id)
    assert library is not None
    assert node is not None
    assert metadata is not None
    library_root = tmp_path / "library"
    audio_path = library_root / "detail-book" / "sample.m4b"
    audio_path.parent.mkdir(parents=True)
    # Protocol fixture only: these existing-style asset bytes do not prove decoding.
    audio_path.write_bytes(b"sample-sample.m4b")
    library.root_path = str(library_root)
    node.relative_path = "detail-book/sample.m4b"
    node.path_key = _path_key(node.relative_path)
    node.name = audio_path.name
    node.observed_size_bytes = audio_path.stat().st_size
    metadata.mime_type = "audio/mp4"
    # Keep metadata duration unknown: the detail label needs v5 playback time.
    metadata.duration_ms = None
    db_session.commit()

    detail_url = f"/api/books/{resource.book_id}/resources/{resource.id}/reading-units"
    empty_response = client.get(detail_url)
    assert empty_response.status_code == 200
    empty_detail = empty_response.json()["data"]
    presentation = {
        "displayPercent": 50.0,
        "totalProgression": 0.5,
        "currentHref": f"/api/assets/{asset_id}",
        "chapter": None,
        "page": None,
        "playback": {"positionMillis": 15000, "durationMillis": 30000},
    }
    progress_url = f"/api/reader/v5/resources/{resource.id}/progress"
    accepted = client.put(
        progress_url,
        json={
            "schemaVersion": 5,
            "clientId": "sync03-audio-client",
            "mutationId": "00000000-0000-4000-8000-000000000015",
            "capturedAtEpochMillis": 0,
            "position": {
                "locator": {"sync03OpaqueMarker": "must-stay-in-reader"},
                "presentation": presentation,
            },
        },
    )
    assert accepted.status_code == 200
    ack_presentation = accepted.json()["data"]["currentSnapshot"]["position"][
        "presentation"
    ]
    assert ack_presentation == presentation
    current = client.get(progress_url)
    assert current.status_code == 200
    current_presentation = current.json()["data"]["progressSnapshot"]["position"][
        "presentation"
    ]
    assert current_presentation == ack_presentation

    response = client.get(detail_url)
    assert response.status_code == 200
    detail = response.json()["data"]
    assert [unit["assetId"] for unit in detail["units"]] == [asset_id]
    assert detail["units"][0]["durationMs"] is None
    assert detail["progress"] == 50.0
    assert detail["currentHref"] == presentation["currentHref"]
    for payload in (empty_detail, detail):
        serialized = json.dumps(payload)
        assert '"locator"' not in serialized
        assert "sync03OpaqueMarker" not in serialized
    assert detail["presentation"] == ack_presentation == current_presentation
    # Require explicit null rather than treating an omitted field as no progress.
    assert empty_detail["presentation"] is None


def test_audio_track_details_and_bootstrap_preserve_import_sequence(
    client, db_session, tmp_path: Path
) -> None:
    _login(client, db_session, account="audio-order@example.com")
    _book, resources = _add_book(db_session, resource_count=1)
    resource = resources[0]
    resource.format = "AUDIOBOOK_DIR"
    resource.adapter_id = "audiobook-directory"
    library = db_session.get(Library, "test-library")
    assert library is not None
    library_root = tmp_path / "library"
    library_root.mkdir()
    library.root_path = str(library_root)

    samples = (
        ("01", "01-mp3.mp3", 1, 0, "audio/mpeg"),
        ("02", "02-aac.aac", 2, 3, "audio/aac"),
        ("03", "03-m4a.m4a", 1, 1, "audio/mp4"),
        ("04", "04-m4b.m4b", 1, 2, "audio/mp4"),
    )

    first_filename = samples[0][1]
    first_path = library_root / "detail-book/audio" / first_filename
    first_path.parent.mkdir(parents=True, exist_ok=True)
    # Query-contract fixtures need files to exist, not decodable media. Actual
    # import/playback is covered separately by the release's Chrome evidence.
    first_path.write_bytes(f"sample-{first_filename}".encode())
    first_node = db_session.get(LibrarySourceNode, resource.source_node_id)
    first_asset = db_session.get(LibraryResourceAsset, f"{resource.id}-asset")
    first_metadata = db_session.get(
        LibraryResourceAssetMetadata, f"{resource.id}-asset"
    )
    assert first_node is not None
    assert first_asset is not None
    assert first_metadata is not None
    first_node.relative_path = f"detail-book/audio/{first_filename}"
    first_node.path_key = _path_key(first_node.relative_path)
    first_node.name = first_filename
    first_node.observed_size_bytes = first_path.stat().st_size
    first_asset.role = "TRACK"
    first_asset.import_state = "READY"
    first_asset.sequence_index = samples[0][3]
    first_asset.sort_key = first_filename
    first_metadata.mime_type = samples[0][4]
    first_metadata.track_number = samples[0][2]

    for suffix, filename, track_number, sequence_index, mime_type in samples[1:]:
        relative_path = f"detail-book/audio/{filename}"
        path = library_root / relative_path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(f"sample-{filename}".encode())
        node = _source_node(
            f"audio-node-{suffix}", relative_path, size=path.stat().st_size
        )
        asset_id = f"audio-asset-{suffix}"
        db_session.add(node)
        db_session.flush()
        db_session.add(
            LibraryResourceAsset(
                id=asset_id,
                library_id="test-library",
                resource_id=resource.id,
                source_node_id=node.id,
                source_node_physical_kind="REGULAR_FILE",
                role="TRACK",
                import_state="READY",
                sequence_index=sequence_index,
                sort_key=filename,
            )
        )
        db_session.flush()
        db_session.add(
            LibraryResourceAssetMetadata(
                asset_id=asset_id,
                mime_type=mime_type,
                track_number=track_number,
            )
        )
    db_session.commit()

    expected_asset_ids = [
        f"{resource.id}-asset",
        "audio-asset-03",
        "audio-asset-04",
        "audio-asset-02",
    ]
    expected_track_numbers = [1, 1, 1, 2]
    expected_mime_types = ["audio/mpeg", "audio/mp4", "audio/mp4", "audio/aac"]
    detail_asset_ids: list[str] = []
    detail_track_numbers: list[int | None] = []
    detail_mime_types: list[str | None] = []
    for page, expected_page_ids in enumerate(
        (expected_asset_ids[:2], expected_asset_ids[2:]), start=1
    ):
        response = client.get(
            f"/api/books/{resource.book_id}/resources/{resource.id}/reading-units",
            params={"page": page, "pageSize": 2},
        )
        assert response.status_code == 200, response.text
        data = response.json()["data"]
        assert data["page"] == {
            "page": page,
            "pageSize": 2,
            "total": 4,
            "totalPages": 2,
        }
        units = data["units"]
        assert [unit["assetId"] for unit in units] == expected_page_ids
        assert [unit["sortOrder"] for unit in units] == list(
            range((page - 1) * 2, page * 2)
        )
        detail_asset_ids.extend(unit["assetId"] for unit in units)
        detail_track_numbers.extend(unit["trackNumber"] for unit in units)
        detail_mime_types.extend(unit["mediaType"] for unit in units)

    assert detail_asset_ids == expected_asset_ids
    assert detail_track_numbers == expected_track_numbers
    assert detail_mime_types == expected_mime_types

    bootstrap_response = client.get(f"/api/reader/v5/resources/{resource.id}/bootstrap")
    assert bootstrap_response.status_code == 200, bootstrap_response.text
    bootstrap = bootstrap_response.json()["data"]
    assets = bootstrap["assets"]
    assert [asset["id"] for asset in assets] == expected_asset_ids
    assert [asset["sortOrder"] for asset in assets] == [0, 1, 2, 3]
    assert [asset["trackNumber"] for asset in assets] == expected_track_numbers
    assert [asset["mimeType"] for asset in assets] == expected_mime_types


def test_image_directory_details_and_previews_are_naturally_sorted_and_cached(
    client, db_session, tmp_path: Path
) -> None:
    _login(client, db_session, account="image-dir@example.com")
    _book, resources = _add_book(db_session, resource_count=1)
    resource = resources[0]
    resource.format = "IMAGE_DIR"
    resource.adapter_id = "image-directory"
    library = db_session.get(Library, "test-library")
    assert library is not None
    library_root = tmp_path / "library"
    library_root.mkdir()
    library.root_path = str(library_root)

    for sequence, filename in enumerate(("page10.png", "page2.png", "page1.png")):
        relative_path = f"detail-book/images/{filename}"
        path = library_root / relative_path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(_png_cover())
        node = _source_node(
            f"image-node-{sequence}", relative_path, size=path.stat().st_size
        )
        asset_id = f"image-asset-{sequence}"
        db_session.add(node)
        db_session.flush()
        db_session.add(
            LibraryResourceAsset(
                id=asset_id,
                library_id="test-library",
                resource_id=resource.id,
                source_node_id=node.id,
                source_node_physical_kind="REGULAR_FILE",
                role="PAGE",
                import_state="READY",
                sequence_index=sequence,
                sort_key=filename,
            )
        )
        db_session.flush()
        db_session.add(
            LibraryResourceAssetMetadata(asset_id=asset_id, mime_type="image/png")
        )
    db_session.commit()

    detail_response = client.get(
        f"/api/books/detail-book/resources/{resource.id}/reading-units",
        params={"page": 1, "pageSize": 2},
    )
    assert detail_response.status_code == 200, detail_response.text
    detail = detail_response.json()["data"]
    assert detail["page"] == {"page": 1, "pageSize": 2, "total": 3, "totalPages": 2}
    assert [unit["title"] for unit in detail["units"]] == ["page1.png", "page2.png"]
    assert [unit["pageNumber"] for unit in detail["units"]] == [1, 2]

    first = client.get(f"/api/resources/{resource.id}/previews/0")
    assert first.status_code == 200, first.text
    assert first.headers["content-type"] == "image/webp"
    assert first.headers["etag"]
    with Image.open(BytesIO(first.content)) as preview:
        assert preview.format == "WEBP"
        assert max(preview.size) <= 480

    cached = client.get(
        f"/api/resources/{resource.id}/previews/0",
        headers={"If-None-Match": first.headers["etag"]},
    )
    assert cached.status_code == 304
    assert client.get(f"/api/resources/{resource.id}/previews/99").status_code == 404


def test_archive_details_use_the_reader_page_index_without_persisted_units(
    client, db_session, tmp_path: Path
) -> None:
    _login(client, db_session, account="archive-detail@example.com")
    _book, resources = _add_book(db_session, resource_count=1)
    resource = resources[0]
    resource.format = "CBZ"
    resource.adapter_id = "comic-archive"
    resource_id = resource.id
    library = db_session.get(Library, "test-library")
    assert library is not None
    library.root_path = str(tmp_path)
    node = db_session.get(LibrarySourceNode, resource.source_node_id)
    assert node is not None
    archive = tmp_path / node.relative_path
    archive.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(archive, "w") as bundle:
        for name in ("page10.png", "page2.png", "page1.png"):
            bundle.writestr(name, _png_cover())
    node.observed_size_bytes = archive.stat().st_size
    metadata = db_session.get(LibraryResourceAssetMetadata, f"{resource_id}-asset")
    assert metadata is not None
    metadata.mime_type = "application/vnd.comicbook+zip"
    db_session.commit()

    response = client.get(
        f"/api/books/detail-book/resources/{resource_id}/reading-units",
        params={"page": 1, "pageSize": 2},
    )
    assert response.status_code == 200, response.text
    detail = response.json()["data"]
    assert detail["page"] == {"page": 1, "pageSize": 2, "total": 3, "totalPages": 2}
    assert [unit["href"] for unit in detail["units"]] == ["page1.png", "page2.png"]
    assert [unit["pageNumber"] for unit in detail["units"]] == [1, 2]
    tail = client.get(
        f"/api/books/detail-book/resources/{resource_id}/reading-units",
        params={"page": 2, "pageSize": 2},
    ).json()["data"]
    assert [unit["href"] for unit in tail["units"]] == ["page10.png"]
    manifest = client.get(f"/api/reader/v5/resources/{resource_id}/comic/manifest")
    assert manifest.status_code == 200, manifest.text
    assert manifest.json()["data"]["pageCount"] == detail["page"]["total"]
    assert [page["pageIndex"] for page in manifest.json()["data"]["readingOrder"]] == [
        0,
        1,
        2,
    ]
    preview = client.get(detail["units"][0]["previewUrl"])
    assert preview.status_code == 200, preview.text
    assert (
        db_session.scalars(
            select(ReadableResourceNavigationUnit).where(
                ReadableResourceNavigationUnit.resource_id == resource_id,
                ReadableResourceNavigationUnit.unit_type == "page",
            )
        ).all()
        == []
    )


def test_pdf_details_synthesize_pages_and_render_zero_based_preview(
    client, db_session, tmp_path: Path
) -> None:
    _login(client, db_session, account="pdf-preview@example.com")
    _book, resources = _add_book(db_session, resource_count=1)
    resource = resources[0]
    resource.format = "PDF"
    resource.adapter_id = "pdf-file"
    pdf_path = tmp_path / "preview.pdf"
    Image.new("RGB", (600, 800), color=(245, 238, 224)).save(pdf_path, format="PDF")
    library = db_session.get(Library, "test-library")
    source = db_session.get(LibrarySourceNode, resource.source_node_id)
    metadata = db_session.get(LibraryReadableResourceMetadata, resource.id)
    asset_metadata = db_session.get(
        LibraryResourceAssetMetadata, f"{resource.id}-asset"
    )
    assert library is not None and source is not None and metadata is not None
    assert asset_metadata is not None
    library.root_path = str(tmp_path)
    source.relative_path = pdf_path.name
    source.path_key = _path_key(pdf_path.name)
    source.name = pdf_path.name
    source.observed_size_bytes = pdf_path.stat().st_size
    source.observed_mtime_ns = pdf_path.stat().st_mtime_ns
    metadata.page_count = 1
    asset_metadata.mime_type = "application/pdf"
    db_session.commit()

    details = client.get(
        f"/api/books/detail-book/resources/{resource.id}/reading-units"
    )
    assert details.status_code == 200, details.text
    unit = details.json()["data"]["units"][0]
    assert unit["pageNumber"] == 1
    assert unit["previewUrl"].endswith(f"/{resource.id}/previews/0")

    preview = client.get(f"/api/resources/{resource.id}/previews/0")
    assert preview.status_code == 200, preview.text
    assert preview.headers["content-type"] == "image/webp"
    assert client.get(f"/api/resources/{resource.id}/previews/1").status_code == 404


def test_book_resource_contract_preserves_auth_and_retires_old_routes(
    client, db_session
) -> None:
    _add_book(db_session, resource_count=1)
    db_session.commit()

    assert client.get("/api/books/detail-book").status_code == 401
    assert client.get("/api/books/missing-book").status_code == 401
    assert client.get("/api/works/detail-book").status_code == 404
    assert client.get("/api/books/detail-book/versions").status_code == 404
    assert client.get("/api/resources/missing-resource").status_code == 401
    assert (
        client.get("/api/books/detail-book/resources/missing-resource").status_code
        == 405
    )


def test_openapi_exposes_only_canonical_book_resource_reader_paths() -> None:
    paths = create_app().openapi()["paths"]
    assert "/api/books/{book_id}" in paths
    assert "/api/books/{book_id}/resources" in paths
    assert "/api/books/{book_id}/contents" in paths
    assert "/api/resources/{resource_id}" in paths
    assert "/api/reader/v5/resources/{resource_id}/bootstrap" in paths
    assert not any(
        path.startswith("/api/works") or "/versions" in path or "/volumes" in path
        for path in paths
    )


def test_book_metadata_and_versioned_cover_never_inherit_resource(
    client, db_session, test_settings
):
    from app.services.metadata_lookup_queue import _local_cover_exists

    book, resources = _add_book(db_session, resource_count=1)
    metadata = db_session.get(LibraryBookMetadata, book.id)
    resource_metadata = db_session.get(LibraryReadableResourceMetadata, resources[0].id)
    cover = test_settings.resolved_storage_root / "covers" / "own.png"
    cover.parent.mkdir(parents=True, exist_ok=True)
    cover.write_bytes(_png_cover())
    resource_metadata.cover_path = "covers/own.png"
    resource_metadata.cover_status = "READY"
    resource_metadata.description = None
    metadata.description = "Book introduction"
    db_session.commit()
    _login(client, db_session)

    def read():
        response = client.get(f"/api/books/{book.id}")
        assert response.status_code == 200
        return response.json()["data"]["book"]

    initial = read()
    assert initial["title"] == "Detail book"
    assert initial["description"] == "Book introduction"
    assert initial["coverUrl"] == ""
    assert initial["resources"][0]["description"] is None
    assert "?v=" in initial["resources"][0]["coverUrl"]
    assert not _local_cover_exists(
        db_session, {"id": book.id}, resources[0].id, test_settings
    )
    missing = client.get(
        "/api/books",
        params={
            "filters": json.dumps(
                {
                    "combinator": "ALL",
                    "conditions": [{"field": "hasCover", "operator": "is_false"}],
                }
            )
        },
    ).json()["data"]["books"]
    assert book.id in {item["id"] for item in missing}
    fallback = client.get(f"/api/books/{book.id}/cover")
    assert fallback.headers["X-Shuku-Cover-Fallback"] == "1"
    assert fallback.headers["cache-control"] == "no-store"

    metadata.cover_path = "covers/own.png"
    metadata.cover_status = "READY"
    db_session.commit()
    first = read()["coverUrl"]
    assert "?v=" in first
    assert _local_cover_exists(
        db_session, {"id": book.id}, resources[0].id, test_settings
    )
    assert client.get(first).status_code == 200
    missing = client.get(
        "/api/books",
        params={
            "filters": json.dumps(
                {
                    "combinator": "ALL",
                    "conditions": [{"field": "hasCover", "operator": "is_false"}],
                }
            )
        },
    ).json()["data"]["books"]
    assert book.id not in {item["id"] for item in missing}
    metadata.description = "Another introduction"
    db_session.commit()
    assert read()["coverUrl"] == first
    import os

    old_small = client.get(first.replace("size=medium", "size=small"))
    original_stat = cover.stat()
    old_large = client.get(first)
    Image.new("RGB", (32, 48), "red").save(cover)
    os.utime(cover, ns=(original_stat.st_atime_ns, original_stat.st_mtime_ns))
    replaced = read()["coverUrl"]
    assert replaced != first
    assert (
        client.get(
            replaced, headers={"If-None-Match": old_large.headers["etag"]}
        ).status_code
        == 200
    )
    assert (
        client.get(replaced.replace("size=medium", "size=small")).content
        != old_small.content
    )
    Image.new("RGB", (32, 48), "blue").save(cover)
    second = read()["coverUrl"]
    assert second != first
    metadata.cover_path = None
    metadata.cover_status = "PENDING"
    db_session.commit()
    assert read()["coverUrl"] == ""
    assert "?v=" in read()["resources"][0]["coverUrl"]
    metadata.cover_path = "covers/own.png"
    metadata.cover_status = "READY"
    db_session.commit()
    cover.unlink()
    assert read()["coverUrl"] == ""
    assert not _local_cover_exists(
        db_session, {"id": book.id}, resources[0].id, test_settings
    )
