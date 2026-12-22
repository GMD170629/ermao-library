"""Library analytics calculations, authorization and navigation contracts."""

from datetime import UTC, datetime, timedelta

import pytest

from app.bootstrap.library import admin_analytics
from app.core.authorization import authorization_context
from app.models import (
    Library,
    LibraryBookFacet,
    LibraryFacet,
    LibraryResourceAsset,
    LibrarySourceNode,
    ReaderResourceProgressV5,
    ReaderResourceReadingStatusV5,
)
from app.models.auth import User, UserLibraryAccess
from tests.integration.modules.library import (
    test_recent_read_progress_query_scaling as reading_fixture,
)
from tests.integration.modules.library.test_admin_catalog import _with_resource
from tests.integration.modules.library.test_admin_overview import (
    BASE,
    _book,
    _data,
    _login,
    _resource,
)
from tests.integration.modules.library.test_dashboard_query_scaling import (
    _seed_manual_library,
    _sqlite_vm_steps,
)
from tests.support.sqlalchemy import StatementRecorder

analytics_db = reading_fixture.recent_read_session

ROOT = f"{BASE}/analytics"
ROUTES = ("stats", "trends", "reading", "space")


def test_analytics_require_manager(client, db_session):
    for route in ROUTES:
        assert client.get(f"{ROOT}/{route}").status_code == 401
    user = _login(client, db_session)
    for route in ROUTES:
        assert client.get(f"{ROOT}/{route}").status_code == 403
    with pytest.raises(PermissionError):
        admin_analytics(db_session, authorization_context(db_session, user))


def test_analytics_reject_invalid_parameters(client, db_session):
    _login(client, db_session, admin=True)
    for path in (
        "stats?libraryId=",
        "trends?period=365d",
        "trends?timeZone=Not/AZone",
        "trends?timeZone=../UTC",
        "trends?bucket=2025-02-30",
        "reading?status=all",
        "space?band=huge",
        "reading?page=0",
        "space?pageSize=51",
    ):
        assert client.get(f"{ROOT}/{path}").status_code == 422, path


def test_scope_hidden_books_and_retired_libraries(client, db_session):
    user = _login(client, db_session, manager=True)
    for key in ("private", "retired"):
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
        _with_resource(db_session, 2 if key == "retired" else 3, library=key, title=key)
    for key in ("test-library", "retired"):
        db_session.add(UserLibraryAccess(library_id=key, user_id=user.id))
    _with_resource(db_session, 1)
    _with_resource(db_session, 4, hidden=True)
    db_session.commit()
    assert not _data(client, "resources?state=readable&sourceNodeId=n3")["items"]
    assert not _data(client, "resource-formats?sourceNodeId=n3")
    for route in ROUTES:
        result = _data(client, f"analytics/{route}")
        assert "private" not in str(result) and "retired" not in str(result)
        assert result == _data(client, f"analytics/{route}?libraryId=test-library")
        empty = _data(client, f"analytics/{route}?libraryId=missing")
        for key in ("retired", "private"):
            assert _data(client, f"analytics/{route}?libraryId={key}") == empty
        if route == "stats":
            assert result["libraries"][0]["books"] == 1
            assert empty["libraries"] == empty["formats"] == []
        else:
            assert len(result["items"]) == 1
            assert not empty["items"]
        if route == "trends":
            assert result["points"][-1]["cumulative"] == 1
            assert not any(point["cumulative"] for point in empty["points"])
        if route == "reading":
            assert result["libraries"][0]["unread"] == 1 and not empty["libraries"]
        if route == "space":
            assert result["largestBytes"] == 100 and empty["largestBytes"] == 0


def test_collection_ranks_and_counts_different_entities(client, db_session):
    _login(client, db_session, admin=True)
    first = _with_resource(db_session, 1)
    _book(db_session, 2)
    _book(db_session, 3, hidden=True)
    _resource(db_session, first, 2, "n2")
    _resource(db_session, first, 3, "n3", enabled=False)
    for index in range(12):
        name = f"author-{index:02d}"
        db_session.add(
            LibraryFacet(id=name, kind="AUTHOR", name=name, normalized_name=name)
        )
        db_session.flush()
        db_session.add(
            LibraryBookFacet(facet_id=name, book_id="b3" if index == 11 else "b1")
        )
        if index == 10:
            db_session.add(LibraryBookFacet(facet_id=name, book_id="b2"))
    for key in ("TAG", "SERIES"):
        db_session.add(LibraryFacet(id=key, kind=key, name=key, normalized_name=key))
        db_session.flush()
        db_session.add(LibraryBookFacet(facet_id=key, book_id="b2"))
    db_session.commit()
    stats = _data(client, "analytics/stats")
    assert stats["libraries"] == [
        {"id": "test-library", "name": "Test Library", "books": 2}
    ]
    assert stats["formats"] == [{"format": "EPUB", "count": 2}]
    assert stats["authors"]["total"] == 11
    assert len(stats["authors"]["top"]) == 8
    assert stats["authors"]["top"][0] == {
        "id": "author-10",
        "name": "author-10",
        "books": 2,
    }
    assert stats["authors"]["top"][1]["id"] == "author-00"
    assert stats["tags"]["top"][0]["id"] == "TAG"
    assert stats["series"]["top"][0]["id"] == "SERIES"


def _set_dates(db, values):
    for number, value in enumerate(values, start=1):
        _book(db, number).created_at = datetime.fromisoformat(value).replace(tzinfo=UTC)
    db.commit()


def test_daily_additions_use_local_midnight_and_keep_zero_buckets(
    client, db_session, monkeypatch
):
    _login(client, db_session, admin=True)
    monkeypatch.setattr(
        "app.bootstrap.library.db_timestamp",
        lambda: datetime(2026, 3, 10, 3, tzinfo=UTC),
    )
    _set_dates(
        db_session,
        [
            "2025-12-31",
            "2026-02-24T16:00",
            "2026-03-02T15:59:59.999",
            "2026-03-02T16:00",
            "2026-03-02T16:00",
            "2026-03-09T16:00",
            "2026-03-10T04:00",
        ],
    )
    path = "analytics/trends?period=7d&timeZone=Asia/Shanghai"
    result = _data(client, path)
    assert result["previous"] == 4
    assert [row["added"] for row in result["points"]] == [0, 0, 0, 0, 0, 0, 1]
    assert result["points"][-1] == {"start": "2026-03-10", "added": 1, "cumulative": 6}
    assert [row["id"] for row in result["items"]] == ["b6"]
    assert _data(client, path + "&bucket=2026-03-07")["items"] == []
    assert _data(client, path + "&bucket=2025-01-01")["selected"] is None
    path = "analytics/trends?period=30d&timeZone=Asia/Shanghai&bucket=2026-03-03&pageSize=1"
    assert _data(client, path)["items"][0]["id"] == "b5"
    assert _data(client, path + "&page=2")["items"][0]["id"] == "b4"
    assert not _data(client, path + "&page=3")["items"]


def test_monthly_additions_and_dst_change(client, db_session, monkeypatch):
    _login(client, db_session, admin=True)
    monkeypatch.setattr(
        "app.bootstrap.library.db_timestamp",
        lambda: datetime(2026, 3, 10, 15, tzinfo=UTC),
    )
    _set_dates(
        db_session,
        [
            "2024-04-01T04:00",
            "2025-04-01T04:00",
            "2026-03-08T04:59:59.999",
            "2026-03-08T05:00",
            "2026-03-09T03:59:59.999",
            "2026-03-09T04:00",
        ],
    )
    path = "analytics/trends?timeZone=America/New_York"
    year = _data(client, path + "&period=12m&bucket=2025-04-01")
    assert year["previous"] == 1
    assert year["points"][0] == {"start": "2025-04-01", "added": 1, "cumulative": 2}
    assert len(year["points"]) == 12 and year["points"][-1]["added"] == 4
    assert [row["id"] for row in year["items"]] == ["b2"]
    week = _data(client, path + "&period=7d&bucket=2026-03-08")
    assert [row["added"] for row in week["points"]][-4:] == [1, 2, 1, 0]
    assert [row["id"] for row in week["items"]] == ["b5", "b4"]


def test_reader_status_progress_and_privacy(client, db_session):
    actor = _login(client, db_session, admin=True)
    other = User(account="another", name="Other", password_hash="unused", role="member")
    db_session.add(other)
    db_session.flush()
    for i in range(1, 7):
        _with_resource(db_session, i, title=f"Book {i}")
    volume = _book(db_session, 7)
    _book(db_session, 8)
    _book(db_session, 9)
    disabled = _book(db_session, 10)
    _resource(db_session, volume, 7, "n7")
    _resource(db_session, volume, 8, "n8")
    _resource(db_session, disabled, 10, "n10", enabled=False)
    now = datetime.now(UTC)
    for i, user, percent in [
        (1, actor, 20.5),
        (2, actor, 100),
        (3, actor, 88),
        (4, other, 99),
        (5, actor, 0),
    ]:
        when = now + timedelta(minutes=i)
        db_session.add(
            ReaderResourceProgressV5(
                user_id=user.id,
                resource_id=f"r{i}",
                client_id="test-reader",
                mutation_id=f"00000000-0000-4000-8000-{i:012d}",
                locator_json="{}",
                presentation_json="{}",
                display_percent=percent,
                total_progression=percent / 100,
                revision=1,
                captured_at=when,
                updated_at=when,
            )
        )
    for i, status in [(3, "UNREAD"), (6, "FINISHED"), (7, "FINISHED")]:
        db_session.add(
            ReaderResourceReadingStatusV5(
                user_id=actor.id, resource_id=f"r{i}", status=status
            )
        )
    db_session.commit()
    data = _data(client, "analytics/reading")
    library = data["libraries"][0]
    assert (library["reading"], library["unread"], library["finished"]) == (2, 3, 2)
    assert [row["id"] for row in data["items"][:2]] == ["b2", "b1"]
    items = {row["id"]: row for row in data["items"]}
    assert len(data["items"]) == len(items) == 7
    assert items["b1"]["progressPercent"] == 20.5
    assert items["b2"]["status"] == items["b6"]["status"] == "FINISHED"
    for key in ("b3", "b4", "b5"):
        assert items[key]["status"] == "UNREAD"
        assert (
            items[key]["progressAt"] is None and items[key]["progressPercent"] is None
        )
    assert items["b7"]["status"] == "READING" and items["b7"]["progressPercent"] is None
    for page, key in ((1, "b1"), (2, "b7"), (3, None)):
        filtered = _data(
            client, f"analytics/reading?status=READING&page={page}&pageSize=1"
        )
        assert filtered["libraries"] == data["libraries"]
        assert filtered["items"] == ([items[key]] if key else [])


def test_file_drilldown_includes_every_visible_book_using_the_same_original(
    client, db_session
):
    _login(client, db_session, admin=True)
    for i in range(1, 5):
        _with_resource(db_session, i, hidden=i == 3)
        if i > 1:
            db_session.add(
                LibraryResourceAsset(
                    id=f"shared-{i}",
                    resource_id=f"r{i}",
                    library_id="test-library",
                    source_node_id="n1",
                    role="SUPPLEMENT",
                    import_state="FAILED" if i == 4 else "READY",
                )
            )
    db_session.commit()
    space = _data(client, "analytics/space")
    assert space["libraries"][0]["sizeBytes"] == 700
    shared = next(file for file in space["items"] if file["sourceNodeId"] == "n1")
    assert shared["resources"] == 2
    result = _data(client, "resources?sourceNodeId=n1&state=readable")
    assert {item["bookId"] for item in result["items"]} == {"b1", "b2"}
    formats = _data(client, "analytics/stats")["formats"]
    assert formats == [{"format": "EPUB", "count": 3}]
    assert len(_data(client, "resources?format=EPUB&state=readable")["items"]) == 3


def test_space_bytes_bands_unique_files_and_pages(client, db_session):
    actor = _login(client, db_session, admin=True)
    mib = 1024 * 1024
    sizes = [0, mib - 1, mib, 10 * mib, 100 * mib, 1024 * mib, 1024 * mib]
    first = _with_resource(db_session, 1)
    for i in range(2, 8):
        _with_resource(db_session, i)
    _with_resource(db_session, 8, hidden=True)
    disabled = _book(db_session, 9)
    _resource(db_session, disabled, 9, "n9", enabled=False)
    _book(db_session, 10)
    _resource(db_session, first, 10, "n10")
    for i, value in enumerate(sizes, start=1):
        db_session.get(LibrarySourceNode, f"n{i}").observed_size_bytes = value
    db_session.commit()
    stats = _data(client, "analytics/space")
    assert stats["largestBytes"] == 1024 * mib
    source_node_id = stats["items"][-1]["sourceNodeId"]
    assert source_node_id == "n1"
    resources = _data(client, f"resources?sourceNodeId={source_node_id}&state=readable")
    assert {row["id"] for row in resources["items"]} == {"r1", "r10"}
    assert not _data(
        client, f"resources?libraryId=private&sourceNodeId={source_node_id}"
    )["items"]
    assert stats["libraries"] == [
        {
            "id": "test-library",
            "name": "Test Library",
            "files": 7,
            "sizeBytes": sum(sizes),
        }
    ]
    assert [band["files"] for band in stats["bands"]] == [2, 1, 1, 1, 2]
    assert [band["minBytes"] for band in stats["bands"]] == [
        0,
        mib,
        10 * mib,
        100 * mib,
        1024 * mib,
    ]
    assert [row["sizeBytes"] for row in stats["items"]] == sizes[::-1]
    assert (
        stats["items"][-1]["resources"] == 2 and stats["items"][-1]["path"] == "book-1"
    )
    assert _data(client, "analytics/space?band=xl&pageSize=1&page=2")["items"] == [
        stats["items"][1]
    ]
    assert _data(client, "analytics/space?band=md&page=2")["items"] == []
    manager = admin_analytics(db_session, authorization_context(db_session, actor))
    with StatementRecorder(db_session.get_bind()) as queries:
        manager.space(None, None, 1, 5)
        manager.reading(None, None, 1, 5)
        manager.stats(None)
    assert queries.statement_count <= 5 and queries.dml_count == 0


def test_reading_comparison_keeps_libraries_with_no_matching_rows(client, db_session):
    user = _login(client, db_session, admin=True)
    db_session.add(
        Library(id="extra", name="Extra", root_path="/extra", organization_mode="FLAT")
    )
    db_session.flush()
    _with_resource(db_session, 1)
    _with_resource(db_session, 2, library="extra")
    _with_resource(db_session, 3, library="extra")
    db_session.add(
        ReaderResourceReadingStatusV5(
            user_id=user.id, resource_id="r1", status="FINISHED"
        )
    )
    db_session.commit()
    data = _data(client, "analytics/reading?status=FINISHED")
    assert data["libraries"] == [
        {"id": "extra", "name": "Extra", "unread": 2, "reading": 0, "finished": 0},
        {
            "id": "test-library",
            "name": "Test Library",
            "unread": 0,
            "reading": 0,
            "finished": 1,
        },
    ]
    assert [item["id"] for item in data["items"]] == ["b1"]
    assert len(_data(client, "analytics/reading?libraryId=extra")["items"]) == 2
    usage = _data(client, "analytics/space?pageSize=1")
    assert [item["sizeBytes"] for item in usage["libraries"]] == [500, 100]
    assert usage["bands"][0]["files"] == 3 and usage["bands"][0]["sizeBytes"] == 600


def test_deep_analytics_pages_do_not_rescan_all_progress_per_book(
    analytics_db, record_property
):
    db = analytics_db
    user = reading_fixture._actor(db)
    _seed_manual_library(db, book_count=10_000)
    start = datetime(2026, 1, 1, tzinfo=UTC)
    for index in range(8_000):
        reading_fixture._progress(
            db, user_id=user.id, index=index, when=start + timedelta(seconds=index)
        )
    db.commit()
    manager = admin_analytics(db, authorization_context(db, user))
    progress, steps = _sqlite_vm_steps(
        db, lambda: manager.reading(None, "READING", 160, 50)
    )
    record_property("reading_vm_steps", steps)
    assert (progress.libraries[0].reading, progress.libraries[0].unread) == (
        8_000,
        2_000,
    )
    assert len(progress.items) == 50 and progress.items[-1].id == "scale-book-000000"
    assert progress.items[0].progress_percent == 40
    assert 0 < steps < 10_000_000
    space, steps = _sqlite_vm_steps(db, lambda: manager.space(None, "xs", 200, 50))
    record_property("space_vm_steps", steps)
    assert space.libraries[0].size_bytes == 100_000
    assert (
        len(space.items) == 50
        and space.items[-1].source_node_id == "scale-resource-node-009999"
    )
    assert 0 < steps < 5_000_000
