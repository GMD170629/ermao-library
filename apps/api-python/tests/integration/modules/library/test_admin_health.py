"""Library health checks over real SQL projections and isolated originals."""

from concurrent.futures import Future, ThreadPoolExecutor
from dataclasses import replace
from datetime import UTC, datetime
from threading import Event

import pytest
from sqlalchemy import event, update
from sqlalchemy.orm import Session

from app.bootstrap.library import admin_health
from app.core.authorization import AuthorizationContext, authorization_context
from app.models import Library, LibraryBookFacet, LibraryFacet
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryReadableResource as Resource
from app.models import LibraryReadableResourceMetadata as Details
from app.models import LibraryResourceAsset as Asset
from app.models import LibrarySourceNode as Node
from app.models.auth import UserLibraryAccess
from app.modules.library.application.admin_health import FILE_BATCH_SIZE, HealthQuery
from app.modules.library.infrastructure import concurrent_reads
from tests.integration.modules.library.test_admin_catalog import _with_resource
from tests.integration.modules.library.test_admin_overview import (
    BASE,
    _book,
    _data,
    _login,
)
from tests.integration.modules.library.test_dashboard_query_scaling import (
    _seed_manual_library,
    _sqlite_vm_steps,
)
from tests.support.sqlalchemy import StatementRecorder

MANAGER = AuthorizationContext(
    user_id="admin",
    is_admin=True,
    can_manage_system=True,
    can_view_manual_imports=True,
    library_ids=(),
    authz_version=1,
)
ENDPOINTS = (
    "duplicates",
    "duplicates?match=isbn",
    "gaps",
    "incomplete",
    "quality",
    "files",
)


def _get(client, path):
    return _data(client, "health/" + path)


def _details(db, number, **values):
    db.add(Details(resource_id=f"r{number}", title=f"Volume {number}", **values))
    db.flush()


def test_single_book_edit_updates_series_and_author_in_same_transaction(
    client, db_session
):
    _login(client, db_session, admin=True)
    _with_resource(db_session, 1)
    db_session.commit()
    response = client.patch(
        "/api/books/b1",
        json={"seriesName": "Voyage", "seriesIndex": 3, "author": "Marco"},
    )
    assert response.status_code == 200, response.text
    for kind, name in (("SERIES", "Voyage"), ("AUTHOR", "Marco")):
        facets = client.get("/api/library/facets", params={"kind": kind}).json()[
            "data"
        ]["facets"]
        assert [(item["name"], item["bookCount"]) for item in facets] == [(name, 1)]


def test_series_clear_keeps_omitted_fields_and_updates_gaps_and_facets(
    client, db_session
):
    _login(client, db_session, admin=True)
    for number in (1, 3):
        _with_resource(db_session, number)
    db_session.commit()

    def edit(number, **values):
        response = client.patch(f"/api/books/b{number}", json=values)
        assert response.status_code == 200, response.text
        return response.json()["data"]["book"]

    for number in (1, 3):
        edit(number, seriesName="Voyage", seriesIndex=number)
    updated = edit(3, description="Updated")
    assert (updated["seriesName"], updated["seriesIndex"]) == ("Voyage", 3)
    assert len(_get(client, "gaps?source=series")["items"]) == 1

    updated = edit(3, seriesIndex=None)
    assert updated["seriesName"] == "Voyage" and updated["seriesIndex"] is None
    assert _get(client, "gaps?source=series")["items"] == []

    edit(3, seriesIndex=3)
    updated = edit(3, seriesName=None, seriesIndex=None)
    assert updated["seriesName"] is None and updated["seriesIndex"] is None
    facets = client.get("/api/library/facets", params={"kind": "SERIES"}).json()[
        "data"
    ]["facets"]
    assert [(item["name"], item["bookCount"]) for item in facets] == [("Voyage", 1)]
    assert _get(client, "gaps?source=series")["items"] == []


def test_requires_manager_and_rejects_unknown_filters(client, db_session):
    for path in ENDPOINTS:
        assert client.get(f"{BASE}/health/{path}").status_code == 401
    user = _login(client, db_session)
    for path in ENDPOINTS:
        assert client.get(f"{BASE}/health/{path}").status_code == 403
    with pytest.raises(PermissionError):
        admin_health(db_session, authorization_context(db_session, user))


def test_invalid_request_boundaries(client, db_session):
    _login(client, db_session, admin=True)
    for path in (
        "duplicates?match=isbnx",
        "duplicates?group=",
        "gaps?source=shelf",
        "incomplete?issue=failed",
        "quality?issue=cover",
        "files?after=",
        "quality?pageSize=51",
        "gaps?page=0",
        "incomplete?search=" + "a" * 257,
    ):
        assert client.get(f"{BASE}/health/{path}").status_code == 422


def test_health_excludes_unauthorized_retired_hidden_and_nonexistent_books(
    client, db_session, tmp_path
):
    user = _login(client, db_session, manager=True)
    for key in ("private", "retired"):
        db_session.add(
            Library(
                id=key,
                name="Secret",
                root_path=str(tmp_path / key),
                organization_mode="FLAT",
                deletion_requested_at=datetime.now(UTC) if key == "retired" else None,
            )
        )
    db_session.flush()
    for key in ("test-library", "retired"):
        db_session.add(UserLibraryAccess(library_id=key, user_id=user.id))
    for i, library in enumerate(
        ("private", "retired", "test-library", "test-library"), start=1
    ):
        book = _with_resource(
            db_session, i, title="Book", author="P", library=library, hidden=i == 3
        )
        metadata = db_session.get(Metadata, book.id)
        metadata.series_name = "A"
        metadata.series_index = i * 2
        _details(db_session, i, isbn="9780306406157", page_count=0)
    db_session.get(Library, "test-library").root_path = str(tmp_path)
    db_session.commit()
    for path in ENDPOINTS[:3]:
        assert _get(client, path) == {"items": [], "hasMore": False}
    for path in ("incomplete", "quality", "files"):
        result = _get(client, path)
        assert result["total"] == 1
        assert result["items"][0].get("bookId", result["items"][0].get("id")) == "b4"
        assert "Secret" not in str(result) and str(tmp_path) not in str(result)
        for key in ("private", "retired", "unknown"):
            scoped = _get(client, path + "?libraryId=" + key)
            assert scoped["items"] == [] and scoped["total"] == 0
    assert not _get(client, "duplicates?group=b2")["items"]


def test_candidate_groups_pin_first_book_and_never_erase_distinct_numbers(
    client, db_session
):
    _login(client, db_session, admin=True)
    for i in range(1, 8):
        _with_resource(
            db_session,
            i,
            title=" Tome " if i == 1 else "TOME",
            author=" A " if i == 1 else "a",
        )
    _with_resource(db_session, 8, title="Tome", author="A")
    db_session.get(Metadata, "b8").series_index = 2
    _with_resource(db_session, 9, title="Tome!", author="A")
    for i, author in enumerate((None, "未知作者", "", "   ", "未知作者"), start=10):
        _with_resource(db_session, i, title="Tome", author=author)
    db_session.commit()
    result = _get(client, "duplicates?search=tome")
    assert not result["hasMore"]
    (group,) = result["items"]
    assert group["books"] == 7 and group["key"] == "b1"
    assert [row["id"] for row in group["members"]] == ["b1", "b2", "b3", "b4"]
    assert _get(client, "duplicates?group=b1")["hasMore"]
    second = _get(client, "duplicates?group=b1&page=2")
    assert not second["hasMore"]
    assert [row["id"] for row in second["items"][0]["members"]] == [
        "b1",
        "b5",
        "b6",
        "b7",
    ]
    assert not _get(client, "duplicates?group=b1&page=3")["items"]
    assert not _get(client, "duplicates?search=%25")["items"]


def test_isbn_groups_distinct_books_and_search_preserves_partners(client, db_session):
    _login(client, db_session, admin=True)
    for i, isbn in enumerate(
        (
            "978-0-306-40615-7",
            "978 0306406157",
            "9780306406157",
            "9780306406157",
            "n/a",
            "n/a",
            "080442957X",
            "080442957x",
        ),
        start=1,
    ):
        _with_resource(db_session, i, title=f"Book {i}")
        _details(db_session, i, isbn=isbn)
    db_session.get(Resource, "r3").enablement_state = "DISABLED"
    db_session.get(Resource, "r4").book_id = "b1"
    db_session.commit()
    assert len(_get(client, "duplicates?match=isbn")["items"]) == 2
    for search in ("Book%201", "978-03"):
        (group,) = _get(client, "duplicates?match=isbn&search=" + search)["items"]
        assert group["key"] == "9780306406157"
        assert [row["id"] for row in group["members"]] == ["b1", "b2"]
    assert not _get(client, "duplicates?match=isbn&search=invalid")["items"]


def test_missing_field_counts_match_filtered_books(client, db_session):
    _login(client, db_session, admin=True)
    one = _with_resource(db_session, 1, author="未知作者")
    _with_resource(db_session, 2, title=" complete ", author="Someone")
    _with_resource(db_session, 3, title=" ", author="Someone")
    db_session.add(
        LibraryFacet(id="tag1", kind="TAG", name="Sci-fi", normalized_name="scifi")
    )
    db_session.flush()
    db_session.add(LibraryBookFacet(facet_id="tag1", book_id="b2"))
    missing = db_session.get(Metadata, one.id)
    missing.series_name = "Saga"
    missing.cover_path = "/default-book-cover-2.webp"
    missing.cover_status = "READY"
    missing.description = " \n"
    complete = db_session.get(Metadata, "b2")
    complete.cover_path = "cover.jpg"
    complete.cover_status = "READY"
    complete.description = "A description"
    db_session.commit()
    data = _get(client, "incomplete?issue=seriesIndex&pageSize=1")
    assert data["affected"] == 2 and data["total"] == 1
    assert data["items"][0]["issues"] == [
        "author",
        "cover",
        "description",
        "tags",
        "seriesIndex",
    ]
    counts = {row["issue"]: row["count"] for row in data["counts"]}
    assert counts == {
        "author": 1,
        "cover": 2,
        "title": 1,
        "description": 2,
        "tags": 2,
        "seriesIndex": 1,
    }
    for issue in ("author", "cover"):
        assert _get(client, f"incomplete?issue={issue}")["total"] == counts[issue]
    assert client.get(f"{BASE}/issue-counts").status_code == 404
    assert _get(client, "incomplete?search=complete")["affected"] == 0
    assert _get(client, "incomplete?pageSize=1&page=2")["items"][0]["id"] == "b3"


def test_quality_keeps_pending_unknown_and_failed_states_distinct(client, db_session):
    _login(client, db_session, admin=True)
    for i in range(1, 9):
        _with_resource(db_session, i)
    _details(db_session, 1)
    db_session.get(Resource, "r2").import_state = "PENDING"
    db_session.get(Resource, "r3").import_state = "FAILED"
    db_session.get(Asset, "a4").import_state = "FAILED"
    _details(db_session, 5, page_count=0)
    _details(db_session, 6, duration_ms=0, track_count=2)
    _details(db_session, 7, duration_ms=0)
    db_session.get(Resource, "r7").enablement_state = "DISABLED"
    db_session.get(Asset, "a8").role = "SIDECAR"
    db_session.commit()
    result = _get(client, "quality")
    assert result["affected"] == result["total"] == 7
    assert {item["id"]: item["issues"] for item in result["items"]} == {
        "b2": ["unreadable"],
        "b3": ["unreadable", "failed"],
        "b4": ["failed", "empty"],
        "b5": ["pages"],
        "b6": ["audio"],
        "b7": ["unreadable"],
        "b8": ["empty"],
    }
    assert _get(client, "quality?issue=failed")["total"] == 2


def test_gaps_are_interior_ranges_within_current_scope_only(client, db_session):
    _login(client, db_session, admin=True)
    db_session.add(
        Library(
            id="other", name="Other", root_path="/other", organization_mode="VOLUMES"
        )
    )
    db_session.flush()
    for i, index in enumerate((0, -1, 2, 2.5, 2, 5, 6, None, 3, 4), start=1):
        book = _book(
            db_session, i, hidden=i == 9, library="other" if i == 10 else "test-library"
        )
        meta = db_session.get(Metadata, book.id)
        meta.series_name = " Voyage " if i == 3 else "VOYAGE"
        meta.series_index = index
    for i, number in enumerate((1, 3, 4, 8, 2, 5, 5.5), start=11):
        _with_resource(db_session, i, title="Comic", library="other")
        if i > 11:
            db_session.get(Resource, f"r{i}").book_id = "b11"
        _details(db_session, i, resource_index=number)
    db_session.get(Resource, "r15").enablement_state = "DISABLED"
    db_session.get(Resource, "r16").import_state = "FAILED"
    db_session.commit()
    result = _get(client, "gaps?source=series&search=Voy")
    assert [(row["previous"], row["following"]) for row in result["items"]] == [(2, 4)]
    assert result["items"][0]["bookId"] is None
    result = _get(client, "gaps?libraryId=test-library")
    assert [(row["previous"], row["following"]) for row in result["items"]] == [(2, 5)]
    result = _get(client, "gaps?source=volumes&pageSize=1")
    assert result["hasMore"] and result["items"][0]["bookId"] == "b11"
    result = _get(client, "gaps?source=volumes&pageSize=1&page=2")
    assert not result["hasMore"]
    assert result["items"][0]["previous"] == 4 and result["items"][0]["following"] == 8
    assert _get(client, "gaps?search=%25")["items"] == []


def test_file_checks_probe_one_visible_owner_and_seek_after_a_cursor(db_session):
    _seed_manual_library(db_session, book_count=2_000)
    reader = admin_health(db_session, MANAGER).reader
    for scope in (None, "test-library"):
        (first, total), count_steps = _sqlite_vm_steps(
            db_session,
            lambda scope=scope: reader.files(scope, None, FILE_BATCH_SIZE + 1),
        )
        assert total == 2_000 and len(first) == FILE_BATCH_SIZE + 1
        # A scan of all visible books for each asset takes millions of VM steps.
        assert count_steps < 300_000
        (last, total), seek_steps = _sqlite_vm_steps(
            db_session,
            lambda scope=scope: reader.files(
                scope, "scale-resource-node-001990", FILE_BATCH_SIZE + 1
            ),
        )
        assert total is None and len(last) == 9
        assert seek_steps < 10_000


def test_file_cursor_deduplicates_nodes_and_releases_sql_before_io(
    db_session, tmp_path
):
    db_session.get(Library, "test-library").root_path = str(tmp_path)
    size = FILE_BATCH_SIZE + 2
    for i in range(1, size + 2):
        _with_resource(db_session, i)
    db_session.get(Asset, f"a{size + 1}").source_node_id = "n1"
    db_session.commit()
    inspected = []

    def inspect(file):
        assert not db_session.in_transaction()
        inspected.append(file.node_id)
        return "missing"

    service = replace(
        admin_health(db_session, MANAGER),
        inspect=inspect,
    )
    with StatementRecorder(db_session.connection()) as sql:
        first = service.files(None, None)
        assert first.total == size and first.checked == FILE_BATCH_SIZE
        assert first.next_cursor == inspected[-1]
        assert len(first.items) == FILE_BATCH_SIZE
        assert sql.statement_count == 2 and sql.dml_count == 0
    with StatementRecorder(db_session.connection()) as sql:
        second = service.files(None, first.next_cursor)
        assert (
            second.total is None and second.checked == 2 and second.next_cursor is None
        )
        assert sql.statement_count == 1 and sql.dml_count == 0
    assert inspected == sorted({f"n{i}" for i in range(1, size + 1)})


def test_file_inspection_does_not_mutate_index_or_originals(
    client, db_session, tmp_path
):
    _login(client, db_session, admin=True)
    tmp_path = tmp_path / "originals"
    tmp_path.mkdir()
    db_session.get(Library, "test-library").root_path = str(tmp_path)
    for i in range(1, 5):
        _with_resource(db_session, i)
    db_session.get(Resource, "r3").import_state = "FAILED"
    for i, (name, content) in enumerate(
        (
            ("normal.txt", b"hello"),
            ("empty.epub", b""),
            ("broken.pdf", b"test"),
            ("absent.cbz", None),
        ),
        start=1,
    ):
        node = db_session.get(Node, f"n{i}")
        node.relative_path = node.name = name
        if content is not None:
            path = tmp_path / name
            path.write_bytes(content)
            node.observed_size_bytes = len(content)
            node.observed_mtime_ns = path.stat().st_mtime_ns
    db_session.commit()
    original = {p.name: p.read_bytes() for p in tmp_path.iterdir()}
    result = _get(client, "files")
    assert result["total"] == result["checked"] == 4 and result["nextCursor"] is None
    assert result["textSamples"] == 1
    assert [finding["issue"] for finding in result["items"]] == [
        "empty",
        "pdf",
        "missing",
    ]
    assert str(tmp_path) not in str(result)
    assert _get(client, "files") == result
    assert {p.name: p.read_bytes() for p in tmp_path.iterdir()} == original
    db_session.expire_all()
    assert db_session.get(Node, "n4") is not None
    assert db_session.get(Resource, "r3").import_state == "FAILED"


def test_report_query_count_does_not_grow_per_result(db_session):
    for i in range(1, 29):
        _with_resource(db_session, i, title=f"Grouped{i // 2}", author="Someone")
        db_session.get(Resource, f"r{i}").import_state = "FAILED"
    db_session.commit()
    service = admin_health(db_session, MANAGER)
    with StatementRecorder(db_session.connection()) as sql:
        groups, more = service.duplicates(None, "", 1, "identity", None)
        assert len(groups) == 10 and more
        assert len(service.duplicates(None, "", 2, "identity", None)[0]) == 3
        query = HealthQuery(None, "", 1, 25)
        assert len(service.incomplete(query, "all").items) == 25
        assert len(service.quality(query, "failed").items) == 25
        assert sql.statement_count == 4 and sql.dml_count == 0


def test_offline_mount_is_probed_once_per_batch_and_does_not_hide_other_libraries(
    db_session, tmp_path
):
    first = db_session.get(Library, "test-library")
    first.root_path = str(tmp_path / "offline")
    db_session.add(
        Library(
            id="online",
            name="Online",
            root_path=str(tmp_path / "online"),
            organization_mode="FLAT",
        )
    )
    db_session.flush()
    for i in range(1, 5):
        _with_resource(db_session, i, library="online" if i == 3 else "test-library")
        node = db_session.get(Node, f"n{i}")
        node.name = node.relative_path = f"file-{i}.TXT"
    db_session.commit()
    seen = []

    def probe(file):
        seen.append(file.node_id)
        return "root" if file.node_id != "n3" else "blank"

    service = replace(admin_health(db_session, MANAGER), inspect=probe)
    result = service.files(None, None)
    assert seen == ["n1", "n3"]
    assert result.checked == 4 and result.text_samples == 1
    assert [row.issue for row in result.items] == ["root", "root", "blank", "root"]
    service.files(None, None)
    assert seen == ["n1", "n3", "n1", "n3"]


def test_overlapping_health_reads_isolate_actor_scope_filters_and_writes(
    db_session, monkeypatch
):
    _with_resource(db_session, 1, title="First")
    db_session.commit()
    engine = db_session.get_bind()
    started, waiting, release = Event(), Event(), Event()
    query = HealthQuery(None, "", 1, 10)

    class WaitingFuture(Future):
        def result(self, timeout=None):
            waiting.set()
            return super().result(timeout=5)

    monkeypatch.setattr(concurrent_reads, "Future", WaitingFuture)

    def hold_first(*args):
        if not started.is_set():
            started.set()
            assert release.wait(10)

    def request(actor=MANAGER, filters=query):
        with Session(engine) as db:
            return admin_health(db, actor).quality(filters, "all")

    event.listen(engine, "before_cursor_execute", hold_first)
    try:
        with (
            StatementRecorder(engine) as reads,
            ThreadPoolExecutor(max_workers=2) as pool,
        ):
            first = pool.submit(request)
            try:
                assert started.wait(5)
                same = pool.submit(request)
                assert waiting.wait(5)
                restricted = replace(MANAGER, is_admin=False, library_ids=())
                assert request(restricted).total == 0
                reads.reset_after_warmup()
                request(replace(MANAGER, user_id="other"))
                request(replace(MANAGER, authz_version=MANAGER.authz_version + 1))
                request(filters=replace(query, library_id="test-library"))
                request(filters=replace(query, page=2))
                assert reads.statement_count == 4
                with Session(engine) as writer:
                    writer.execute(update(Resource).values(import_state="FAILED"))
                    assert (
                        admin_health(writer, MANAGER).quality(query, "all").total == 1
                    )
                    writer.rollback()
            finally:
                release.set()
            assert same.result(timeout=5) is first.result(timeout=5)
            assert first.result().total == 0
        with StatementRecorder(engine) as reads:
            assert request().total == 0
            assert reads.statement_count == 1
    finally:
        event.remove(engine, "before_cursor_execute", hold_first)
