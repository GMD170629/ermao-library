"""Contracts for /admin book, edition and original-file projections."""

import json
from datetime import UTC, datetime

import pytest

from app.bootstrap.library import admin_catalog
from app.core.authorization import authorization_context
from app.models import (
    Library,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
)
from app.models.auth import UserLibraryAccess
from app.modules.library.application.admin_catalog import ResourceQuery
from tests.integration.modules.library.test_admin_overview import (
    BASE,
    _book,
    _data,
    _login,
    _resource,
)
from tests.support.sqlalchemy import StatementRecorder


def _list(client, **params):
    response = client.get("/api/books", params={"view": "admin", **params})
    assert response.status_code == 200, response.text
    return response.json()["data"]


def _with_resource(db, number, *, title="Book", **kwargs):
    book = _book(db, number, **kwargs)
    metadata = db.get(LibraryBookMetadata, book.id)
    metadata.title = title
    metadata.normalized_title = title.lower()
    _resource(db, book, number, book.source_node_id)
    return book


def test_catalog_requires_manager(client, db_session):
    paths = [
        "/api/books?view=admin",
        f"{BASE}/edition-groups",
        f"{BASE}/editions?key=book",
        f"{BASE}/resources",
        f"{BASE}/resource-formats",
        f"{BASE}/assets?resourceId=r1",
    ]
    for path in paths:
        assert client.get(path).status_code == 401
    user = _login(client, db_session)
    for path in paths:
        assert client.get(path).status_code == 403
    with pytest.raises(PermissionError):
        admin_catalog(db_session, authorization_context(db_session, user))


def test_catalog_never_includes_inaccessible_books(client, db_session):
    user = _login(client, db_session, manager=True)
    assert _list(client)["total"] == 0
    for i, key in enumerate(("private", "retired"), start=1):
        db_session.add(
            Library(
                id=key,
                name=key,
                root_path=f"/{key}",
                organization_mode="FLAT",
                deletion_requested_at=datetime.now(UTC) if key == "retired" else None,
            )
        )
        db_session.flush()
        _with_resource(db_session, i, library=key)
    for key in ("test-library", "retired"):
        db_session.add(UserLibraryAccess(library_id=key, user_id=user.id))
    _with_resource(db_session, 3, hidden=True)
    _with_resource(db_session, 4)
    db_session.commit()
    assert _data(client, "edition-groups")["items"] == []
    for path in (
        "editions?key=book",
        "editions?bookId=b1&bookId=b4&bookId=b2&bookId=b3",
    ):
        assert [row["id"] for row in _data(client, path)["items"]] == ["b4"]
    assert [row["id"] for row in _list(client)["books"]] == ["b4"]
    assert [row["id"] for row in _data(client, "resources")["items"]] == ["r4"]
    for i, key in enumerate(("private", "retired", "unknown"), start=1):
        assert _list(client, libraryId=key)["total"] == 0
        assert _data(client, f"resources?libraryId={key}")["items"] == []
        assert _data(client, f"resources?bookId=b{i}")["items"] == []
        assert _data(client, f"assets?resourceId=r{i}")["items"] == []
        assert _data(client, f"resource-formats?bookId=b{i}") == []


def test_admin_projection_keeps_scope_when_sorting_and_filtering(client, db_session):
    _login(client, db_session, admin=True)
    db_session.add(
        Library(id="other", name="Other", root_path="/other", organization_mode="FLAT")
    )
    db_session.flush()
    _with_resource(db_session, 1, title="A")
    _with_resource(db_session, 2, title="B")
    _with_resource(db_session, 3, title="B", library="other")
    db_session.get(LibraryBookMetadata, "b1").series_index = 1.5
    db_session.commit()
    filters = json.dumps(
        {
            "combinator": "ANY",
            "conditions": [
                {"field": "title", "operator": "equals", "value": title}
                for title in ("A", "B")
            ],
        }
    )
    page = _list(
        client,
        page=2,
        pageSize=1,
        libraryId="test-library",
        sort="title",
        sortDirection="desc",
        filters=filters,
    )
    assert (page["total"], page["totalPages"]) == (2, 2)
    (book,) = page["books"]
    assert (book["id"], book["formats"], book["seriesIndex"]) == ("b1", ["EPUB"], 1.5)
    assert book["libraryName"] == db_session.get(Library, "test-library").name
    assert _list(client, libraryId="other", sort="title")["total"] == 1
    for sort in (
        "author",
        "series",
        "series_index",
        "recent_read",
        "recent_import",
        "updated",
    ):
        assert [
            b["id"] for b in _list(client, sort=sort, libraryId="other")["books"]
        ] == ["b3"]
    assert _data(client, "edition-groups")["items"][0]["libraries"] == 2
    assert _data(client, "edition-groups?libraryId=other")["items"] == []
    old = _list(client, view="management")["books"][0]
    assert not {"formats", "libraryName", "seriesIndex"}.intersection(old)
    for options in ("pageSize=0", "pageSize=101", "visibility=ignored"):
        assert client.get("/api/books?view=admin&" + options).status_code == 422


def test_candidate_groups_keep_other_authors_and_manual_order(client, db_session):
    _login(client, db_session, admin=True)
    _with_resource(db_session, 1, title="  Wood ", author="Luna")
    _with_resource(db_session, 2, title="WOOD", author="Snow")
    _with_resource(db_session, 3, title="Wood II")
    db_session.add(
        LibraryReadableResourceMetadata(
            resource_id="r1",
            title="Book One",
            isbn="9781234567890",
            publisher="Ocean",
            published_partial="1990",
            page_count=80,
            language="en",
        )
    )
    db_session.commit()
    (group,) = _data(client, "edition-groups?search=luna")["items"]
    assert (group["key"], group["books"], group["authors"]) == ("wood", 2, 2)
    assert _data(client, "edition-groups?search=%25")["items"] == []
    assert [row["id"] for row in _data(client, "editions?key=wood")["items"]] == [
        "b1",
        "b2",
    ]
    comparison = _data(client, "editions?bookId=b3&bookId=b1")
    assert [row["id"] for row in comparison["items"]] == ["b3", "b1"]
    assert comparison["items"][1]["resources"] == [
        {
            "title": "Book One",
            "format": "EPUB",
            "publisher": "Ocean",
            "language": "en",
            "published": "1990",
            "pages": 80,
            "isbn": "9781234567890",
        }
    ]
    for options in ("", "?bookId=b1&bookId=b1", "?key=wood&bookId=b1"):
        assert client.get(f"{BASE}/editions{options}").status_code == 400
    assert (
        client.get(
            f"{BASE}/editions?bookId=1&bookId=2&bookId=3&bookId=4&bookId=5"
        ).status_code
        == 422
    )


def test_resource_inventory_filters_and_assets(client, db_session):
    _login(client, db_session, admin=True)
    for i in range(1, 6):
        _with_resource(db_session, i)
    db_session.add(
        LibraryReadableResourceMetadata(resource_id="r1", title="One", isbn="123456")
    )
    db_session.get(LibraryReadableResource, "r2").import_state = "FAILED"
    db_session.get(LibraryReadableResource, "r3").enablement_state = "DISABLED"
    db_session.get(LibraryReadableResource, "r3").format = "PDF"
    db_session.get(LibraryReadableResource, "r4").import_state = "PENDING"
    db_session.get(LibraryResourceAsset, "a5").import_state = "FAILED"
    db_session.commit()
    assert _data(client, "resource-formats") == ["EPUB", "PDF"]
    assert _data(client, "resource-formats?bookId=b1") == ["EPUB"]
    assert _data(client, "resource-formats?sourceNodeId=n1") == ["EPUB"]
    assert _data(client, "resource-formats?sourceNodeId=n5") == []
    for query, expected in (
        ("search=2345", ["r1"]),
        ("search=book-5", ["r5"]),
        ("search=%25", []),
        ("state=failed", ["r2", "r5"]),
        ("state=ready", ["r1"]),
        ("state=readable", ["r1", "r5"]),
        ("sourceNodeId=n1&state=readable", ["r1"]),
        ("sourceNodeId=n5&state=readable", []),
        ("state=pending", ["r4"]),
        ("state=disabled", ["r3"]),
        ("format=PDF", ["r3"]),
        ("bookId=b2", ["r2"]),
    ):
        assert [
            row["id"] for row in _data(client, f"resources?order=path&{query}")["items"]
        ] == expected
    page = _data(client, "resources?order=largest&pageSize=2")
    assert page["hasMore"] and [row["id"] for row in page["items"]] == ["r5", "r4"]
    assert page["items"][0]["sizeBytes"] == 500
    assert page["items"][0]["failedFiles"] == 1
    assert not _data(client, "resources?order=largest&pageSize=2&page=3")["hasMore"]
    assert _data(client, "assets?resourceId=r3") == {
        "items": [
            {
                "id": "a3",
                "canDownload": False,
                "path": "book-3",
                "sizeBytes": 300,
                "role": "PRIMARY",
                "state": "READY",
            }
        ],
        "hasMore": False,
    }
    for i in range(1, 6):
        (asset,) = _data(client, f"assets?resourceId=r{i}")["items"]
        assert asset["canDownload"] is (i == 1)
    for bad in ("pageSize=51", "page=0", "order=bad", "state=READY"):
        assert client.get(f"{BASE}/resources?{bad}").status_code == 422


def test_comparison_is_paged_and_caps_resource_preview(client, db_session):
    _login(client, db_session, admin=True)
    for i in range(1, 6):
        _with_resource(db_session, i)
    book = _with_resource(db_session, 6, title="Collection")
    for i in range(7, 11):
        node = _book(db_session, i, hidden=True).source_node_id
        _resource(db_session, book, i, node, enabled=i != 10)
    db_session.commit()
    first = _data(client, "editions?key=book")
    second = _data(client, "editions?key=book&page=2")
    assert first["hasMore"] and not second["hasMore"]
    assert len(first["items"]) == 4 and len(second["items"]) == 1
    (entry,) = _data(client, "editions?bookId=b6")["items"]
    assert len(entry["resources"]) == 3
    assert entry["ready"] == 4


def test_match_group_pages_are_stable_and_resource_reads_are_batched(
    client, db_session
):
    user = _login(client, db_session, admin=True)
    for i in range(26):
        _with_resource(db_session, i, title=f"Title {i // 2:02d}")
    db_session.commit()
    first = _data(client, "edition-groups")
    second = _data(client, "edition-groups?page=2")
    assert first["hasMore"] and not second["hasMore"]
    assert [row["key"] for row in first["items"] + second["items"]] == [
        f"title {i:02d}" for i in range(13)
    ]
    catalog = admin_catalog(db_session, authorization_context(db_session, user))
    query = ResourceQuery("test-library", None, "Title", None, "ready", "largest")
    with StatementRecorder(db_session.connection()) as recorder:
        items, more = catalog.resources(query, 1, 20)
        assert len(items) == 20 and more
        assert recorder.statement_count == 2
        assert not recorder.dml_count
        recorder.reset_after_warmup()
        editions, more = catalog.editions(None, None, ("b12", "b20", "b8", "b2"), 1)
        assert [row.id for row in editions] == ["b12", "b20", "b8", "b2"] and not more
        assert recorder.statement_count == 2
        assert not recorder.dml_count


def test_original_file_lookup_matches_nested_paths_and_pages_in_sequence(
    client, db_session
):
    _login(client, db_session, admin=True)
    _with_resource(db_session, 1, title="Audio")
    for i in range(2, 24):
        node_id = _book(db_session, i, hidden=True).source_node_id
        db_session.add(
            LibraryResourceAsset(
                id=f"a{i}",
                resource_id="r1",
                library_id="test-library",
                source_node_id=node_id,
                role="TRACK",
                sequence_index=i,
                import_state="READY",
            )
        )
    db_session.commit()
    (resource,) = _data(client, "resources?search=book-23")["items"]
    assert resource["id"] == "r1" and resource["files"] == 23
    assert resource["sizeBytes"] == sum(range(1, 24)) * 100
    first = _data(client, "assets?resourceId=r1")
    second = _data(client, "assets?resourceId=r1&page=2")
    assert first["hasMore"] and not second["hasMore"]
    assert len(first["items"]) == 20
    assert [row["id"] for row in first["items"] + second["items"]] == [
        f"a{i}" for i in range(1, 24)
    ]
    assert _data(client, "assets?resourceId=r1&page=3") == {
        "items": [],
        "hasMore": False,
    }
