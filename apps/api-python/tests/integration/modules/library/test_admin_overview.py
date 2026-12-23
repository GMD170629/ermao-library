from datetime import UTC, datetime, timedelta
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import event, insert
from sqlalchemy.orm import Session

from app.bootstrap.library import admin_overview
from app.core.auth import create_session
from app.core.authorization import authorization_context
from app.models import (
    Library,
    LibraryBook,
    LibraryBookMetadata,
    LibraryImportTask,
    LibraryReadableResource,
    LibraryResourceAsset,
    LibrarySourceNode,
    OrganizeJob,
)
from app.models.auth import User, UserLibraryAccess

BASE = "/api/management/library"
ROUTES = ("summary", "changes", "issue-counts", "issues?kind=import", "storage")


def _login(client: TestClient, db: Session, *, admin=False, manager=False) -> User:
    user = User(
        account="tester",
        name="Tester",
        role="admin" if admin else "member",
        password_hash="unused",
        can_manage_system=manager,
    )
    db.add(user)
    db.flush()
    _, token = create_session(db, user.id)
    db.commit()
    client.cookies.set("shuku_session", token)
    return user


def _data(client: TestClient, path: str):
    response = client.get(f"{BASE}/{path}")
    assert response.status_code == 200, response.text
    assert response.json()["ok"] is True
    return response.json()["data"]


def _book(
    db: Session,
    number: int,
    *,
    library="test-library",
    hidden=False,
    author=None,
    days=1,
):
    then = datetime.now(UTC) - timedelta(days=days)
    node = LibrarySourceNode(
        id=f"n{number}",
        library_id=library,
        name=f"book-{number}",
        relative_path=f"book-{number}",
        path_key=f"v1:{number:064x}",
        physical_kind="REGULAR_FILE",
        observed_size_bytes=number * 100,
        observed_at=then,
        observed_mtime_ns=1,
    )
    db.add(node)
    db.flush()
    book = LibraryBook(
        id=f"b{number}",
        library_id=library,
        source_node_id=node.id,
        created_at=then,
        updated_at=then,
        visibility_state="HIDDEN" if hidden else "VISIBLE",
    )
    db.add(book)
    db.flush()
    db.add(
        LibraryBookMetadata(
            book_id=book.id,
            title=f"Book {number}",
            normalized_title=f"book {number}",
            author=author,
            created_at=then,
            updated_at=then,
        )
    )
    db.flush()
    return book


def _resource(
    db: Session, book: LibraryBook, index: int, node_id: str, *, enabled=True
):
    resource = LibraryReadableResource(
        id=f"r{index}",
        library_id=book.library_id,
        book_id=book.id,
        source_node_id=node_id,
        adapter_id="book-file",
        adapter_version="1",
        format="EPUB",
        import_state="READY",
        enablement_state="ENABLED" if enabled else "DISABLED",
    )
    db.add(resource)
    db.flush()
    db.add(
        LibraryResourceAsset(
            id=f"a{index}",
            library_id=book.library_id,
            resource_id=resource.id,
            source_node_id=book.source_node_id,
            role="PRIMARY",
            import_state="READY",
        )
    )
    db.flush()


def _scan(db: Session, key: str, status: str, age: int, *, library="test-library"):
    then = datetime.now(UTC) - timedelta(minutes=age)
    db.add(
        LibraryImportTask(
            id=key,
            kind="SCAN_LIBRARY",
            library_id=library,
            state=status,
            created_at=then,
            finished_at=then if status in {"FAILED", "SUCCEEDED"} else None,
            error_summary="/private/path" if status == "FAILED" else None,
        )
    )


def test_overview_requires_system_privileges(client, db_session):
    for route in ROUTES:
        assert client.get(f"{BASE}/{route}").status_code == 401
    member = _login(client, db_session)
    for route in ROUTES:
        assert client.get(f"{BASE}/{route}").status_code == 403
    with pytest.raises(PermissionError):
        admin_overview(db_session, authorization_context(db_session, member))


def test_manager_library_grants_and_retirement_apply_to_every_projection(
    client, db_session
):
    user = _login(client, db_session, manager=True)
    assert _data(client, "summary") == []
    for key in ("private", "retired"):
        db_session.add(
            Library(
                id=key,
                name=key,
                root_path=f"/{key}",
                organization_mode="VOLUMES",
                deletion_requested_at=datetime.now(UTC) if key == "retired" else None,
            )
        )
        db_session.flush()
        _book(db_session, 2 if key == "retired" else 1, library=key)
        _scan(db_session, key, "FAILED", 2, library=key)
    for key in ("test-library", "retired"):
        db_session.add(UserLibraryAccess(library_id=key, user_id=user.id))
    _book(db_session, 3)
    db_session.commit()
    for route in ROUTES:
        payload = _data(client, route)
        assert "private" not in str(payload) and "retired" not in str(payload)
    assert [item["id"] for item in _data(client, "summary")] == ["test-library"]
    assert [item["id"] for item in _data(client, "changes")["items"]] == ["b3"]
    assert _data(client, "issue-counts")["failed"] == 0
    for key in ("private", "retired", "unknown"):
        assert _data(client, f"changes?libraryId={key}")["items"] == []
        assert not any(_data(client, f"issue-counts?libraryId={key}").values())
        assert _data(client, f"issues?kind=author&libraryId={key}")["items"] == []


def test_overview_summary_and_file_identity(client, db_session, tmp_path: Path):
    _login(client, db_session, admin=True)
    db_session.add(
        Library(
            id="empty",
            name="Empty",
            enabled=False,
            root_path=str(tmp_path),
            organization_mode="FLAT",
        )
    )
    db_session.flush()
    book = _book(db_session, 1)
    _book(db_session, 2, hidden=True)
    _book(db_session, 3, days=10)
    _resource(db_session, book, 1, "n1")
    _resource(db_session, book, 2, "n2")
    _resource(db_session, book, 3, "n3", enabled=False)
    _scan(db_session, "old", "SUCCEEDED", 10)
    _scan(db_session, "latest", "RUNNING", 1)
    db_session.commit()
    summary = {row["id"]: row for row in _data(client, "summary")}
    assert summary["test-library"]["books"] == 2
    assert summary["test-library"]["added"] == 1
    assert summary["test-library"]["formats"] == [{"format": "EPUB", "count": 2}]
    assert summary["test-library"]["scanState"] == "RUNNING"
    assert summary["test-library"]["scanTaskId"] == "latest"
    assert summary["empty"]["scanTaskId"] is None
    assert summary["empty"]["books"] == 0 and summary["empty"]["lastScan"] is None
    storage = _data(client, "storage")
    assert storage[0] == {
        "id": "test-library",
        "name": "Test Library",
        "files": 1,
        "sizeBytes": 100,
        "disk": None,
    }
    assert storage[1]["sizeBytes"] == 0
    assert storage[1]["disk"]["totalBytes"] >= storage[1]["disk"]["freeBytes"] >= 0
    assert str(tmp_path) not in str(storage)


def test_overview_formats_require_visible_parent_and_ready_resource(client, db_session):
    _login(client, db_session, admin=True)
    visible = _book(db_session, 1)
    hidden = _book(db_session, 2, hidden=True)
    _book(db_session, 3)
    _resource(db_session, visible, 1, "n1")
    _resource(db_session, hidden, 2, "n2")
    _resource(db_session, visible, 3, "n3", enabled=False)
    db_session.commit()
    assert _data(client, "summary")[0]["formats"] == [{"format": "EPUB", "count": 1}]
    visible.visibility_state = "TRASHED"
    db_session.commit()
    assert _data(client, "summary")[0]["formats"] == []


def test_changes_pagination_dates_and_metadata_updates(client, db_session):
    _login(client, db_session, admin=True)
    book = _book(db_session, 1, days=60)
    _book(db_session, 2, author="Author")
    _book(db_session, 3, hidden=True)
    db_session.get(LibraryBookMetadata, book.id).title = "Changed"
    _scan(db_session, "failed", "FAILED", 20)
    _scan(db_session, "ok", "SUCCEEDED", 10)
    db_session.commit()
    first = _data(client, "changes?pageSize=2")
    second = _data(client, "changes?pageSize=2&page=2")
    assert first["hasMore"] and not second["hasMore"]
    assert [r["kind"] for r in first["items"] + second["items"]] == [
        "metadata",
        "scanned",
        "scan_failed",
        "added",
    ]
    assert _data(client, "changes?kind=metadata")["items"][0]["title"] == "Changed"
    assert len(_data(client, "changes?kind=added&days=0")["items"]) == 2
    assert [r["id"] for r in _data(client, "changes?kind=scan")["items"]] == [
        "ok",
        "failed",
    ]
    for query in (
        "changes?page=0",
        "changes?pageSize=51",
        "issues?kind=unknown",
        "changes?days=-1",
    ):
        assert client.get(f"{BASE}/{query}").status_code == 422


def test_issue_totals_match_details_and_hide_resolved_failures(client, db_session):
    _login(client, db_session, admin=True)
    _book(db_session, 1, author="未知作者")
    book = _book(db_session, 2, author="Writer")
    _resource(db_session, book, 1, book.source_node_id)
    _book(db_session, 3, hidden=True)
    meta = db_session.get(LibraryBookMetadata, book.id)
    meta.cover_path = "covers/example.webp"
    meta.cover_status = "READY"
    db_session.add(
        OrganizeJob(
            id="job",
            book_id=book.id,
            trigger="MANUAL",
            status="REVIEWING",
            issue_codes="[]",
        )
    )
    _scan(db_session, "failed", "FAILED", 5)
    _scan(db_session, "newer", "FAILED", 3)
    db_session.commit()
    assert _data(client, "issue-counts") == {
        "failed": 1,
        "review": 1,
        "unreadable": 1,
        "author": 1,
        "cover": 1,
    }
    for kind, expected in {
        "import": "newer",
        "unreadable": "b1",
        "author": "b1",
        "cover": "b1",
        "review": "job",
    }.items():
        page = _data(client, f"issues?kind={kind}")
        assert page["kind"] == kind and not page["hasMore"]
        assert [row["id"] for row in page["items"]] == [expected]
        assert "/private/" not in str(page)
    _scan(db_session, "success", "SUCCEEDED", 1)
    db_session.commit()
    assert _data(client, "issue-counts")["failed"] == 0
    assert not _data(client, "issues?kind=import")["items"]


def test_many_import_failures_do_not_rescan_unrelated_task_history(client, db_session):
    from tests.integration.modules.library.test_dashboard_query_scaling import (
        _seed_manual_library,
    )

    user = _login(client, db_session, admin=True)
    size = 1_000
    _seed_manual_library(db_session, book_count=size)
    start = datetime.now(UTC) - timedelta(hours=2)
    db_session.execute(
        insert(LibraryImportTask),
        [
            {
                "id": f"task-{index}-{attempt}",
                "source_node_id": f"scale-book-node-{index:06d}",
                "kind": "CONTINUE_SOURCE",
                "library_id": "test-library",
                "state": "FAILED" if attempt == 0 else "SUCCEEDED",
                "created_at": start + timedelta(minutes=attempt),
                "finished_at": start + timedelta(minutes=attempt, seconds=1),
            }
            for index in range(size)
            for attempt in range(1 + index % 2)
        ],
    )
    db_session.commit()
    overview = admin_overview(db_session, authorization_context(db_session, user))
    statements = []

    def capture(_connection, _cursor, sql, parameters, _context, _many):
        statements.append((sql, parameters))

    # The application also maintains SystemSetting on a separate connection.
    # Measure only the connection running these two read projections.
    connection = db_session.connection()
    event.listen(connection, "after_cursor_execute", capture)
    try:
        counts = overview.issue_counts(None)
        page, more = overview.issue_items(None, "import", 1, 12)
    finally:
        event.remove(connection, "after_cursor_execute", capture)
    assert counts.failed == size // 2
    assert len(page) == 12 and more
    assert all(int(row.id.split("-")[1]) % 2 == 0 for row in page)
    assert len(statements) == 2
    for sql, parameters in statements:
        plan = db_session.connection().exec_driver_sql(
            "EXPLAIN QUERY PLAN " + sql, parameters
        )
        assert any("sourceNodeId=?" in row[3] for row in plan)
