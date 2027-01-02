"""Book catalog filtering contracts after the identity cutover."""

from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import event
from sqlalchemy.orm import Session

from app.core.auth import hash_password
from app.core.authorization import authorization_context
from app.models import (
    Library,
    LibraryBook,
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibrarySourceNode,
    ReaderResourceProgressV5,
)
from app.models.auth import User, UserLibraryAccess
from app.modules.library.application.catalog import CatalogBookFilter, ListCatalogBooks
from app.modules.library.infrastructure.books import resource_import_summaries
from app.modules.library.infrastructure.catalog import SqlAlchemyCatalogQueries

REMOVED_LIBRARY_FILTER_FIELDS = {
    "metadataQuality",
    "volumeTitle",
    "resourceTitle",
    "narrator",
    "fileSize",
    "pageCount",
    "chapterCount",
    "duration",
    "resourceCount",
    "publicationStatus",
    "trackingStatus",
    "organizeStatus",
    "organized",
    "createdAt",
    "updatedAt",
}


@pytest.mark.parametrize(
    "role,granted,expected",
    [
        ("admin", False, ["test-library"]),
        ("member", True, ["test-library"]),
        ("member", False, []),
    ],
)
def test_navigation_sources_only_query_scoped_library_names(
    client, db_session, role, granted, expected
):
    user = _login(client, db_session)
    user.role = role
    if granted:
        db_session.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    db_session.add(
        Library(
            id="deleted",
            name="Deleted",
            root_path="/deleted",
            organization_mode="FLAT",
            deletion_requested_at=datetime.now(UTC),
        )
    )
    db_session.commit()
    statements = []

    def before(_c, _cursor, sql, _parameters, _context, _many):
        statements.append(sql)

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        response = client.get("/api/library/navigation-sources")
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert response.status_code == 200, response.text
    sources = response.json()["data"]["sources"]
    assert [source["id"] for source in sources] == expected
    assert all(set(source) == {"id", "name"} for source in sources)
    assert all(
        "LibraryReadableResource" not in sql
        and "LibraryBook" not in sql
        and "Shelf" not in sql
        for sql in statements
    )
    assert not any('"Library"."rootPath"' in sql for sql in statements)


@pytest.mark.parametrize("view", ["bookshelf", "search", "management"])
def test_list_projection_does_not_fetch_unused_metadata_or_tags(
    client, db_session, view
):
    _login(client, db_session)
    _book(db_session, book_id="minimal", title="Minimal", author="Author")
    _ready_resource(db_session, book_id="minimal", resource_id="minimal-pdf")
    db_session.commit()
    statements = []

    def before(_c, _cursor, sql, _parameters, _context, _many):
        statements.append(sql)

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        response = client.get("/api/books", params={"view": view, "pageSize": 1})
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert response.status_code == 200, response.text
    assert all('"LibraryBookMetadata".description' not in sql for sql in statements)
    assert all(
        '"LibraryBookMetadata"."normalizedTitle"' not in sql for sql in statements
    )
    assert not any(
        sql.startswith(
            'SELECT "LibraryBookMetadata"."bookId", "LibraryBookMetadata"."coverPath"'
        )
        for sql in statements
    )
    if view != "management":
        assert not any("LibraryBookFacet" in sql for sql in statements)
        assert set(response.json()["data"]["books"][0]) == {
            "id",
            "title",
            "author",
            "coverUrl",
            "resourceImportSummary",
            "progress",
        }


def test_resource_summary_skips_unneeded_formats_and_sums_ready_variants(db_session):
    _book(db_session, book_id="variants", title="Variants", author=None)
    _ready_resource(db_session, book_id="variants", resource_id="pdf")
    epub = _ready_resource(db_session, book_id="variants", resource_id="epub")
    epub.format = "EPUB"
    db_session.commit()
    statements = []

    def before(_c, _cursor, sql, _parameters, _context, _many):
        statements.append(sql)

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        result = resource_import_summaries(db_session, ("variants",))
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert result["variants"].ready == 2
    assert result["variants"].failed_files == 0
    assert len(statements) == 2
    assert not any("LibraryResourceAsset" in sql for sql in statements)


def test_import_status_projection_returns_only_acceptance_fields(client, db_session):
    _login(client, db_session)
    _book(db_session, book_id="imported", title="Not needed", author="Not needed")
    _ready_resource(db_session, book_id="imported", resource_id="imported-pdf")
    db_session.get(LibraryBookMetadata, "imported").metadata_state = "COMPLETED"
    db_session.commit()
    statements = []

    def before(_c, _cursor, sql, _parameters, _context, _many):
        statements.append(sql)

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        response = client.get(
            "/api/books",
            params={"view": "import-status", "sort": "recent_import", "pageSize": 100},
        )
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert response.status_code == 200, response.text
    item = response.json()["data"]["books"][0]
    assert set(item) == {"id", "libraryId", "metadataState", "resourceImportSummary"}
    assert item["metadataState"] == "COMPLETED"
    assert item["resourceImportSummary"]["ready"] == 1
    assert not any(
        '"LibraryBookMetadata".title' in sql
        or '"LibraryBookMetadata".description' in sql
        for sql in statements
    )
    assert not any(
        "ReaderResourceProgress" in sql or "LibraryBookFacet" in sql
        for sql in statements
    )


@pytest.mark.parametrize(
    "term,expected",
    [
        ("ABC", {"target"}),
        ("writer", {"target"}),
        ("series", {"target"}),
        ("description", {"target"}),
        ("%", {"target", "other", "missing"}),
        ("_", {"target", "other"}),
        ("no-such", set()),
    ],
)
def test_search_preserves_fields_wildcards_and_missing_metadata(
    client, db_session, term, expected
):
    _login(client, db_session)
    for book_id in ["target", "other", "missing"]:
        _book(db_session, book_id=book_id, title=book_id, author=None)
        db_session.get(LibraryBookMetadata, book_id).series_name = None
    metadata = db_session.get(LibraryBookMetadata, "target")
    metadata.title = "ABC"
    metadata.author = "Writer"
    metadata.series_name = "Series"
    metadata.description = "Description"
    db_session.delete(db_session.get(LibraryBookMetadata, "missing"))
    db_session.commit()
    response = client.get("/api/books", params={"view": "bookshelf", "search": term})
    assert response.status_code == 200, response.text
    assert {b["id"] for b in response.json()["data"]["books"]} == expected
    assert response.json()["data"]["total"] == len(expected)


def test_search_candidates_keep_member_library_scope(client, db_session):
    user = _login(client, db_session)
    user.role = "member"
    db_session.add(
        Library(
            id="private-search",
            name="private",
            root_path="/private-search",
            organization_mode="FLAT",
        )
    )
    db_session.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    db_session.flush()
    _book(db_session, book_id="allowed-search", title="NASPERF allowed", author=None)
    _book(
        db_session,
        book_id="private-search-book",
        title="NASPERF private",
        author=None,
        library_id="private-search",
    )
    db_session.commit()
    response = client.get(
        "/api/books", params={"view": "bookshelf", "search": "NASPERF"}
    )
    assert response.status_code == 200, response.text
    assert [b["id"] for b in response.json()["data"]["books"]] == ["allowed-search"]
    assert response.json()["data"]["total"] == 1


@pytest.mark.parametrize("role", ["member", "admin"])
def test_single_library_scope_respects_access_and_visibility(client, db_session, role):
    user = _login(client, db_session)
    user.role = role
    db_session.add_all(
        [
            Library(
                id="other", name="Other", root_path="/other", organization_mode="FLAT"
            ),
            Library(
                id="removed",
                name="Removed",
                root_path="/removed",
                organization_mode="FLAT",
                deletion_requested_at=datetime.now(UTC),
            ),
        ]
    )
    db_session.flush()
    if role == "member":
        db_session.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    for library_id in ("test-library", "other", "removed"):
        _book(
            db_session,
            book_id=library_id,
            library_id=library_id,
            title="Scope",
            author=None,
        )
    _book(
        db_session,
        book_id="hidden",
        title="Scope",
        author=None,
        visibility_state="HIDDEN",
    )
    db_session.commit()

    for library_id in ("test-library", "other", "removed", "unknown"):
        expected = (
            [library_id]
            if library_id == "test-library"
            or (library_id == "other" and role == "admin")
            else []
        )
        for search in ("", "Scope"):
            response = client.get(
                "/api/books",
                params={
                    "view": "bookshelf",
                    "sort": "recent_import",
                    "search": search,
                    "filters": json.dumps(
                        {
                            "combinator": "ANY",
                            "conditions": [
                                {
                                    "field": "library",
                                    "operator": "equals",
                                    "value": library_id,
                                }
                            ],
                        }
                    ),
                },
            )
            assert response.status_code == 200, response.text
            data = response.json()["data"]
            assert data["total"] == len(expected)
            assert [item["id"] for item in data["books"]] == expected


def _book(
    db: Session,
    *,
    book_id: str,
    title: str,
    author: str | None,
    visibility_state: str = "VISIBLE",
    library_id: str = "test-library",
) -> LibraryBook:
    path = f"{book_id}/"
    node = LibrarySourceNode(
        id=f"{book_id}-node",
        library_id=library_id,
        relative_path=path,
        path_key="v1:" + hashlib.sha256(path.encode()).hexdigest(),
        name=book_id,
        physical_kind="DIRECTORY",
        observed_size_bytes=None,
        observed_mtime_ns=0,
        observed_at=datetime.now(UTC),
    )
    book = LibraryBook(
        id=book_id,
        library_id=library_id,
        source_node_id=node.id,
        visibility_state=visibility_state,
    )
    db.add(node)
    db.flush()
    db.add(book)
    db.flush()
    db.add(
        LibraryBookMetadata(
            book_id=book_id,
            title=title,
            normalized_title=title.casefold(),
            author=author,
            normalized_author=author.casefold() if author else None,
            series_name="Series" if book_id != "empty" else None,
        )
    )
    db.flush()
    return book


def _login(client: TestClient, db: Session) -> User:
    user = User(
        id="smart-filter-admin",
        account="smart-filter@example.com",
        name="Smart filter admin",
        password_hash=hash_password("smart-filter-password"),
        role="admin",
    )
    db.add(user)
    db.commit()
    response = client.post(
        "/api/auth/login",
        json={"account": user.account, "password": "smart-filter-password"},
    )
    assert response.status_code == 200, response.text
    return user


def _ready_resource(
    db: Session,
    *,
    book_id: str,
    resource_id: str,
) -> LibraryReadableResource:
    resource_path = f"{book_id}/{resource_id}.pdf"
    node = LibrarySourceNode(
        id=f"{resource_id}-node",
        library_id="test-library",
        relative_path=resource_path,
        path_key="v1:" + hashlib.sha256(resource_path.encode()).hexdigest(),
        name=f"{resource_id}.pdf",
        physical_kind="REGULAR_FILE",
        observed_size_bytes=1,
        observed_mtime_ns=0,
        observed_at=datetime.now(UTC),
    )
    resource = LibraryReadableResource(
        id=resource_id,
        library_id="test-library",
        book_id=book_id,
        source_node_id=node.id,
        adapter_id="pdf-file",
        adapter_version="1",
        format="PDF",
        import_state="READY",
    )
    db.add(node)
    db.flush()
    db.add(resource)
    db.flush()
    db.add(LibraryReadableResourceMetadata(resource_id=resource_id, title="PDF"))
    db.add(
        LibraryResourceAsset(
            id=f"{resource_id}-asset",
            library_id="test-library",
            resource_id=resource_id,
            source_node_id=node.id,
            source_node_physical_kind="REGULAR_FILE",
            role="PRIMARY",
            import_state="READY",
        )
    )
    db.flush()
    return resource


def test_book_list_search_is_deterministic_and_keeps_empty_books(
    client: TestClient, db_session: Session
) -> None:
    _login(client, db_session)
    _book(db_session, book_id="alpha", title="Alpha", author="Author")
    _book(db_session, book_id="beta", title="Beta", author="Author")
    _book(db_session, book_id="empty", title="Empty Book", author=None)
    db_session.commit()

    response = client.get(
        "/api/books",
        params={"search": "Book", "pageSize": 100, "view": "management"},
    )

    assert response.status_code == 200, response.text
    payload = response.json()["data"]
    assert [item["id"] for item in payload["books"]] == ["empty"]
    assert payload["total"] == 1
    assert payload["books"][0]["author"] is None
    assert payload["books"][0]["statusValue"] == "UNREAD"


def test_book_list_projections_expose_nullable_author_and_ready_resource(
    client: TestClient, db_session: Session
) -> None:
    _login(client, db_session)
    _book(db_session, book_id="ready-book", title="Ready Book", author=None)
    _ready_resource(db_session, book_id="ready-book", resource_id="ready-resource")
    db_session.commit()

    bookshelf = client.get(
        "/api/books",
        params={"view": "bookshelf", "pageSize": 100},
    )
    assert bookshelf.status_code == 200, bookshelf.text
    bookshelf_item = bookshelf.json()["data"]["books"][0]
    assert bookshelf_item == {
        "id": "ready-book",
        "title": "Ready Book",
        "author": None,
        "coverUrl": "",
        "resourceImportSummary": {
            "ready": 1,
            "pending": 0,
            "failed": 0,
            "failedFiles": 0,
        },
        "progress": 0.0,
    }

    search = client.get(
        "/api/books",
        params={"view": "search", "pageSize": 100},
    )
    assert search.status_code == 200, search.text
    assert search.json()["data"]["books"][0] == bookshelf_item

    management = client.get(
        "/api/books",
        params={"view": "management", "pageSize": 100},
    )
    assert management.status_code == 200, management.text
    management_item = management.json()["data"]["books"][0]
    assert management_item["author"] is None
    assert management_item["resourceImportSummary"] == {
        "ready": 1,
        "pending": 0,
        "failed": 0,
        "failedFiles": 0,
    }
    assert management_item["statusValue"] == "UNREAD"
    assert management_item["gradient"] == ""
    assert management_item["coverStatus"] == "PENDING"

    full = client.get("/api/books", params={"pageSize": 100})
    assert full.status_code == 200, full.text
    full_item = full.json()["data"]["books"][0]
    assert full_item["author"] is None
    assert [resource["id"] for resource in full_item["resources"]] == ["ready-resource"]
    assert full_item["resourceImportSummary"] == {
        "ready": 1,
        "pending": 0,
        "failed": 0,
        "failedFiles": 0,
    }


def test_recent_import_orders_by_created_at_with_deterministic_id_tiebreaker(
    client: TestClient, db_session: Session
) -> None:
    """The import sort follows the book creation/import timestamp, not edits."""

    _login(client, db_session)
    books = {
        book_id: _book(
            db_session,
            book_id=book_id,
            title=book_id,
            author="Author",
        )
        for book_id in ("older", "newer", "tie-a", "tie-b")
    }
    books["older"].created_at = datetime(2026, 1, 1, tzinfo=UTC)
    books["older"].updated_at = datetime(2026, 12, 1, tzinfo=UTC)
    books["newer"].created_at = datetime(2026, 2, 1, tzinfo=UTC)
    books["newer"].updated_at = datetime(2026, 1, 1, tzinfo=UTC)
    for book_id in ("tie-a", "tie-b"):
        books[book_id].created_at = datetime(2026, 2, 1, tzinfo=UTC)
        books[book_id].updated_at = datetime(2025, 1, 1, tzinfo=UTC)
    db_session.commit()

    descending = client.get(
        "/api/books",
        params={
            "sort": "recent_import",
            "sortDirection": "desc",
            "view": "management",
            "pageSize": 100,
        },
    )
    assert descending.status_code == 200, descending.text
    assert [book["id"] for book in descending.json()["data"]["books"]] == [
        "tie-b",
        "tie-a",
        "newer",
        "older",
    ]

    ascending = client.get(
        "/api/books",
        params={
            "sort": "recent_import",
            "sortDirection": "asc",
            "view": "management",
            "pageSize": 100,
        },
    )
    assert ascending.status_code == 200, ascending.text
    assert [book["id"] for book in ascending.json()["data"]["books"]] == [
        "older",
        "newer",
        "tie-a",
        "tie-b",
    ]


def test_book_list_rejects_unknown_projection(client: TestClient) -> None:
    response = client.get("/api/books", params={"view": "unknown"})

    assert response.status_code == 422


def test_library_filter_contract_removes_retired_dimensions_and_media_queries(
    client: TestClient,
    db_session: Session,
) -> None:
    _login(client, db_session)

    schema_response = client.get("/api/library/filter-schema")

    assert schema_response.status_code == 200, schema_response.text
    fields = schema_response.json()["data"]["fields"]
    field_keys = {field["key"] for field in fields}
    assert "readingStatus" in field_keys
    assert field_keys.isdisjoint(REMOVED_LIBRARY_FILTER_FIELDS)
    assert {field["group"] for field in fields}.isdisjoint({"资源元数据"})

    openapi_response = client.get("/openapi.json")
    assert openapi_response.status_code == 200, openapi_response.text
    book_query_parameters = {
        parameter["name"]
        for parameter in openapi_response.json()["paths"]["/api/books"]["get"][
            "parameters"
        ]
    }
    assert book_query_parameters.isdisjoint({"type", "media"})

    for field in REMOVED_LIBRARY_FILTER_FIELDS:
        response = client.get(
            "/api/books",
            params={
                "filters": json.dumps(
                    {
                        "combinator": "ALL",
                        "conditions": [
                            {"field": field, "operator": "is_empty"},
                        ],
                    }
                )
            },
        )
        assert response.status_code == 422, (field, response.text)


def test_book_list_filters_by_the_three_supported_reading_states(
    client: TestClient,
    db_session: Session,
) -> None:
    user = _login(client, db_session)
    for book_id in ("unread-book", "reading-book", "finished-book"):
        _book(db_session, book_id=book_id, title=book_id, author="Author")
        _ready_resource(
            db_session,
            book_id=book_id,
            resource_id=f"{book_id}-resource",
        )
    now = datetime.now(UTC)
    db_session.add_all(
        [
            ReaderResourceProgressV5(
                id="reading-progress",
                user_id=user.id,
                resource_id="reading-book-resource",
                client_id="smart-filter-client",
                mutation_id="00000000-0000-4000-8000-000000000001",
                locator_json="{}",
                presentation_json=(
                    '{"chapter":null,"currentHref":null,"displayPercent":50,'
                    '"page":null,"playback":null,"totalProgression":0.5}'
                ),
                display_percent=50,
                total_progression=0.5,
                captured_at=now,
                revision=1,
            ),
            ReaderResourceProgressV5(
                id="finished-progress",
                user_id=user.id,
                resource_id="finished-book-resource",
                client_id="smart-filter-client",
                mutation_id="00000000-0000-4000-8000-000000000002",
                locator_json="{}",
                presentation_json=(
                    '{"chapter":null,"currentHref":null,"displayPercent":100,'
                    '"page":null,"playback":null,"totalProgression":1.0}'
                ),
                display_percent=100,
                total_progression=1.0,
                captured_at=now,
                revision=1,
            ),
        ]
    )
    db_session.commit()

    for status, expected_book_id in (
        ("UNREAD", "unread-book"),
        ("READING", "reading-book"),
        ("FINISHED", "finished-book"),
    ):
        response = client.get(
            "/api/books",
            params={"status": status, "view": "management", "pageSize": 100},
        )
        assert response.status_code == 200, response.text
        assert [book["id"] for book in response.json()["data"]["books"]] == [
            expected_book_id
        ]
        from app.bootstrap.library import smart_shelf_book_ids

        assert smart_shelf_book_ids(
            db_session, {"statuses": [status]}, user_id=user.id
        ) == [expected_book_id]


def test_catalog_facet_filter_uses_book_ids_and_stable_title_order(
    db_session: Session,
) -> None:
    user = User(
        id="smart-filter-user",
        account="smart-filter-user@example.com",
        name="Smart filter user",
        password_hash="unused",
        role="admin",
    )
    _book(db_session, book_id="book-b", title="Beta", author="Author")
    _book(db_session, book_id="book-a", title="Alpha", author="Author")
    facet = LibraryFacet(
        id="facet-tag-fiction",
        kind="TAG",
        name="Fiction",
        normalized_name="fiction",
    )
    db_session.add_all([user, facet])
    db_session.flush()
    db_session.add_all(
        [
            LibraryBookFacet(facet_id=facet.id, book_id="book-a"),
            LibraryBookFacet(facet_id=facet.id, book_id="book-b"),
        ]
    )
    db_session.commit()
    context = authorization_context(db_session, user)

    result = ListCatalogBooks(SqlAlchemyCatalogQueries(db_session)).execute(
        context=context,
        filters=CatalogBookFilter(facet_kind="TAG", facet_id=facet.id),
        page=1,
        page_size=10,
    )

    assert result.total == 2
    assert [item.id for item in result.books] == ["book-a", "book-b"]
    from app.bootstrap.library import smart_shelf_book_ids

    assert set(
        smart_shelf_book_ids(db_session, {"tags": ["Fiction"]}, user_id=user.id)
    ) == {"book-a", "book-b"}
    assert (
        smart_shelf_book_ids(db_session, {"tags": ["Nonfiction"]}, user_id=user.id)
        == []
    )


def test_catalog_filter_contract_rejects_only_one_facet_dimension(
    db_session: Session,
) -> None:
    user = User(
        id="smart-filter-validation-user",
        account="smart-filter-validation@example.com",
        name="Validation user",
        password_hash="unused",
        role="admin",
    )
    db_session.add(user)
    db_session.commit()
    context = authorization_context(db_session, user)

    try:
        ListCatalogBooks(SqlAlchemyCatalogQueries(db_session)).execute(
            context=context,
            filters=CatalogBookFilter(facet_kind="TAG"),
            page=1,
            page_size=10,
        )
    except ValueError as exc:
        assert "facet" in str(exc)
    else:
        raise AssertionError("a facet kind without an id must be rejected")


def test_removed_identity_routes_are_not_filtering_aliases(client: TestClient) -> None:
    assert client.get("/api/works").status_code == 404
    assert client.get("/api/versions").status_code == 404
    assert client.get("/api/volumes").status_code == 404


@pytest.mark.parametrize(
    "combinator,field,value,expected",
    [
        ("ALL", "sourcePath", "岛田庄司", {"岛田庄司-a", "岛田庄司-b"}),
        ("ALL", "title", "螺丝人", {"岛田庄司-a"}),
        ("ANY", "title", "螺丝人", {"岛田庄司-a", "other"}),
    ],
)
def test_smart_shelf_matches_library_filters_and_pagination(
    client: TestClient,
    db_session: Session,
    combinator: str,
    field: str,
    value: str,
    expected: set[str],
) -> None:
    _login(client, db_session)
    for book_id, title in (
        ("岛田庄司-a", "螺丝人"),
        ("岛田庄司-b", "斜屋犯罪"),
        ("other", "其他作品"),
        ("hidden", "螺丝人"),
    ):
        _book(
            db_session,
            book_id=book_id,
            title=title,
            author="Author",
            visibility_state="HIDDEN" if book_id == "hidden" else "VISIBLE",
        )
        _ready_resource(db_session, book_id=book_id, resource_id=f"{book_id}-pdf")
    db_session.commit()
    conditions = [{"field": field, "operator": "contains", "value": value}]
    if combinator == "ANY":
        conditions.append({"field": "title", "operator": "equals", "value": "其他作品"})
    rules = {"combinator": combinator, "conditions": conditions}
    preview = client.get(
        "/api/books", params={"filters": json.dumps(rules), "view": "search"}
    )
    assert preview.status_code == 200, preview.text
    assert {book["id"] for book in preview.json()["data"]["books"]} == expected
    created = client.post(
        "/api/shelves", json={"name": "岛田庄司作品集", "kind": "SMART", "rules": rules}
    )
    assert created.status_code in (200, 201), created.text
    shelf = created.json()["data"]["shelf"]
    assert shelf["bookCount"] == len(expected)
    assert set(shelf["bookIds"]) == expected
    summaries = client.get("/api/shelves").json()["data"]["shelves"]
    summary = next(item for item in summaries if item["id"] == shelf["id"])
    assert summary["bookCount"] == len(expected)
    seen = []
    for page in range(1, len(expected) + 1):
        detail = client.get(
            f"/api/shelves/{shelf['id']}",
            params={"page": page, "pageSize": 1, "includeBookIds": False},
        )
        assert detail.status_code == 200, detail.text
        payload = detail.json()["data"]["shelf"]
        assert payload["bookCount"] == payload["total"] == len(expected)
        assert payload["totalPages"] == len(expected)
        assert len(payload["books"]) == 1
        seen.extend(book["id"] for book in payload["books"])
    assert len(seen) == len(set(seen)) and set(seen) == expected
    filtered = client.get(
        f"/api/shelves/{shelf['id']}",
        params={"includeBookIds": False, "sort": "title", "status": "UNREAD"},
    )
    assert filtered.status_code == 200, filtered.text
    assert {
        book["id"] for book in filtered.json()["data"]["shelf"]["books"]
    } == expected


def test_smart_shelf_admin_scope_and_member_authorization(db_session: Session) -> None:
    from app.bootstrap.library import smart_shelf_book_ids
    from app.models.auth import UserLibraryAccess
    from app.models.library import Library

    admin = User(
        id="scope-admin",
        account="scope-admin@example.com",
        name="Admin",
        password_hash="unused",
        role="admin",
    )
    member = User(
        id="scope-member",
        account="scope-member@example.com",
        name="Member",
        password_hash="unused",
        role="member",
    )
    db_session.add_all([admin, member])
    db_session.add(
        Library(
            id="other-library",
            name="Other library",
            root_path="/other-library",
            organization_mode="FLAT",
        )
    )
    db_session.flush()
    _book(
        db_session,
        book_id="other-visible",
        title="Other",
        author="Other",
        library_id="other-library",
    )
    _book(db_session, book_id="visible", title="Visible", author="Author")
    _book(
        db_session,
        book_id="hidden",
        title="Hidden",
        author="Author",
        visibility_state="HIDDEN",
    )
    db_session.commit()
    assert set(smart_shelf_book_ids(db_session, {}, user_id=admin.id)) == {
        "visible",
        "other-visible",
    }
    assert smart_shelf_book_ids(db_session, {}, user_id=member.id) == []
    assert smart_shelf_book_ids(db_session, {}, user_id="nonexistent") == []
    db_session.add(UserLibraryAccess(user_id=member.id, library_id="test-library"))
    db_session.commit()
    assert smart_shelf_book_ids(db_session, {}, user_id=member.id) == ["visible"]
    assert (
        smart_shelf_book_ids(db_session, {"authors": ["No match"]}, user_id=member.id)
        == []
    )
    assert smart_shelf_book_ids(
        db_session, {"search": "Visible", "authors": ["Author"]}, user_id=member.id
    ) == ["visible"]


def test_smart_shelf_page_and_writes_do_not_materialize_all_ids(
    client, db_session, monkeypatch
):
    from app.modules.library.infrastructure.queries import SqlAlchemyLibraryQueries

    _login(client, db_session)
    for position in range(65):
        _book(
            db_session,
            book_id=f"bounded-{position:03}",
            title="Bounded",
            author="Author",
        )
    _book(
        db_session,
        book_id="hidden-bounded",
        title="Bounded",
        author="Author",
        visibility_state="HIDDEN",
    )
    db_session.commit()
    statements = []

    def before(_c, _cursor, sql, parameters, _context, _many):
        statements.append((sql, parameters))

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", before)

    def forbidden(*args, **kwargs):
        raise AssertionError("Paged shelf must not load the complete ID list")

    with monkeypatch.context() as patch:
        patch.setattr(SqlAlchemyLibraryQueries, "matching_book_ids", forbidden)
        try:
            created = client.post(
                "/api/shelves?includeBookIds=false",
                json={"name": "Bounded", "kind": "SMART", "rules": {}},
            )
            assert created.status_code == 201, created.text
            shelf = created.json()["data"]["shelf"]
            assert shelf["bookCount"] == 65 and len(shelf["books"]) == 24
            assert "bookIds" not in shelf
            patched = client.patch(
                f"/api/shelves/{shelf['id']}?includeBookIds=false",
                json={"description": "Updated"},
            )
            assert patched.status_code == 200, patched.text
            assert "bookIds" not in patched.json()["data"]["shelf"]
            seen = []
            for page in (1, 2, 3):
                response = client.get(
                    f"/api/shelves/{shelf['id']}",
                    params={"page": page, "pageSize": 24, "includeBookIds": False},
                )
                assert response.status_code == 200, response.text
                detail = response.json()["data"]["shelf"]
                assert detail["total"] == 65 and "bookIds" not in detail
                seen.extend(item["id"] for item in detail["books"])
            assert len(set(seen)) == len(seen) == 65
            summary = client.get("/api/shelves").json()["data"]["shelves"][0]
            assert summary["bookCount"] == 65 and len(summary["books"]) == 3
        finally:
            event.remove(engine, "before_cursor_execute", before)
    count_sql, count_parameters = next(
        (sql, params)
        for sql, params in statements
        if "SELECT count" in sql and '"LibraryBook"' in sql
    )
    plan = (
        db_session.connection()
        .exec_driver_sql("EXPLAIN QUERY PLAN " + count_sql, count_parameters)
        .all()
    )
    assert any("MATERIALIZE smart_shelf_identities" in row[3] for row in plan), plan
    assert any(
        "SEARCH LibraryBookMetadata USING COVERING INDEX" in row[3] for row in plan
    ), plan
    # Full IDs remain available when explicitly requested, including the old default.
    full = client.get(f"/api/shelves/{shelf['id']}").json()["data"]["shelf"]
    assert set(full["bookIds"]) == set(seen)
    page_queries = [
        (sql, params)
        for sql, params in statements
        if 'ORDER BY "LibraryBook"."updatedAt" DESC' in sql
    ]
    assert page_queries and all("LIMIT" in sql for sql, _ in page_queries)


def test_smart_shelf_included_ids_preserve_order_and_scope_in_pages(db_session):
    from app.bootstrap.library import smart_shelf_book_ids, smart_shelf_book_page

    user = User(
        id="included-admin",
        account="included@example.com",
        name="Included",
        password_hash="unused",
        role="admin",
    )
    db_session.add(user)
    for book_id, author in [
        ("match", "Match"),
        ("included-a", "Other"),
        ("included-b", "Other"),
    ]:
        _book(db_session, book_id=book_id, title=book_id, author=author)
    _book(
        db_session,
        book_id="hidden",
        title="hidden",
        author="Other",
        visibility_state="HIDDEN",
    )
    db_session.commit()
    rules = {
        "authors": ["Match"],
        "includedBookIds": [
            "included-b",
            "match",
            "hidden",
            "included-a",
            "included-b",
            "missing",
        ],
    }
    expected = ["match", "included-b", "included-a"]
    assert smart_shelf_book_ids(db_session, rules, user_id=user.id) == expected
    for page in (1, 2, 3, 4):
        assert smart_shelf_book_page(
            db_session, rules, user_id=user.id, page=page, page_size=1
        ) == (expected[page - 1 : page], 3)
    user.role = "member"
    db_session.commit()
    assert smart_shelf_book_page(
        db_session, rules, user_id=user.id, page=1, page_size=24
    ) == ([], 0)
    assert smart_shelf_book_page(
        db_session, rules, user_id="missing", page=1, page_size=24
    ) == ([], 0)


@pytest.mark.parametrize("kind", ["STATIC", "SMART"])
def test_shelf_book_display_options_apply_to_all_members_before_paging(
    client: TestClient,
    db_session: Session,
    kind: str,
) -> None:
    user = _login(client, db_session)
    for day, (book_id, title, author, progress) in enumerate(
        [
            ("a", "Zulu", "Zulu", 0),
            ("b", "Alpha", "Beta", 50),
            ("c", "Bravo", "Zulu", 100),
            ("d", "Delta", "Alpha", 0),
            ("outside", "Other", "Other", 0),
        ],
        start=1,
    ):
        stamp = datetime(2026, 1, day, tzinfo=UTC)
        book = _book(db_session, book_id=book_id, title=title, author=author)
        book.created_at = book.updated_at = stamp
        resource = _ready_resource(
            db_session, book_id=book_id, resource_id=f"{book_id}-pdf"
        )
        if progress:
            db_session.add(
                ReaderResourceProgressV5(
                    id=f"{book_id}-progress",
                    user_id=user.id,
                    resource_id=resource.id,
                    client_id="shelf-reader",
                    mutation_id=f"00000000-0000-4000-8000-{day:012d}",
                    locator_json="{}",
                    presentation_json=json.dumps(
                        {
                            "chapter": None,
                            "currentHref": None,
                            "displayPercent": progress,
                            "page": None,
                            "playback": None,
                            "totalProgression": progress / 100,
                        }
                    ),
                    display_percent=progress,
                    total_progression=progress / 100,
                    captured_at=stamp,
                    updated_at=stamp,
                    revision=1,
                )
            )
    db_session.commit()
    members = (
        {"bookIds": ["a", "b", "c", "d"]}
        if kind == "STATIC"
        else {"rules": {"authors": ["Zulu"], "includedBookIds": ["d", "a", "b"]}}
    )
    created = client.post(
        "/api/shelves", json={"name": "Selected", "kind": kind, **members}
    )
    assert created.status_code == 201, created.text
    shelf = created.json()["data"]["shelf"]
    endpoint = f"/api/shelves/{shelf['id']}"

    def detail(**params):
        response = client.get(endpoint, params={"includeBookIds": False, **params})
        assert response.status_code == 200, response.text
        result = response.json()["data"]["shelf"]
        if not params.get("includeBookIds"):
            assert "bookIds" not in result
        return result

    def ids(**params):
        return [book["id"] for book in detail(**params)["books"]]

    original = ids()
    assert original == (
        ["a", "b", "c", "d"] if kind == "STATIC" else ["c", "a", "d", "b"]
    )
    assert ids(sort="title") == ["b", "c", "d", "a"]
    assert ids(sort="author") == ["d", "b", "c", "a"]
    assert ids(sort="recent_import") == ["d", "c", "b", "a"]
    assert ids(sort="recent_read") == ["c", "b", "a", "d"]
    assert ids(status="UNREAD") == ["a", "d"]
    assert ids(status="READING") == ["b"]
    assert ids(status="FINISHED") == ["c"]
    for page, expected in enumerate(("d", "a"), start=1):
        result = detail(status="UNREAD", sort="title", page=page, pageSize=1)
        assert result["bookCount"] == result["total"] == result["totalPages"] == 2
        assert [book["id"] for book in result["books"]] == [expected]
    full = detail(status="UNREAD", sort="title", pageSize=1, includeBookIds=True)
    assert full["bookIds"] == ["d", "a"]
    assert [book["id"] for book in full["books"]] == ["d"]
    assert ids() == original
    assert detail()["rules"] == shelf["rules"]
    assert client.get("/api/shelves").json()["data"]["shelves"][0]["bookCount"] == 4

    user.role = "member"
    db_session.commit()
    restricted = detail(sort="title", status="UNREAD")
    assert restricted["books"] == []
    assert restricted["total"] == restricted["bookCount"] == 0
    assert restricted["totalPages"] == 1
