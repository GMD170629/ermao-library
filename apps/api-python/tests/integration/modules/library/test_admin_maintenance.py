"""Maintenance queries, reversible book selection, and the existing undo contract."""

import sys
from datetime import UTC, datetime, timedelta

import pytest

from app.bootstrap.library import admin_maintenance
from app.core.authorization import authorization_context, can_access_asset
from app.models import Library, LibraryBook, LibraryOperation, LibraryReadableResource
from app.models.auth import UserLibraryAccess
from app.modules.library.infrastructure.operations import create_operation
from tests.integration.modules.library.test_admin_catalog import _list, _with_resource
from tests.integration.modules.library.test_admin_overview import (
    BASE,
    _data,
    _login,
    _scan,
)

TRASH = f"{BASE}/trash"


def _change(client, *ids, action="trash"):
    return client.post(TRASH, json={"bookIds": list(ids), "action": action})


def test_maintenance_requires_manager(client, db_session):
    for status in (401, 403):
        if status == 403:
            user = _login(client, db_session)
            with pytest.raises(PermissionError):
                admin_maintenance(db_session, authorization_context(db_session, user))
        for route in ("index", "trash", "history"):
            assert client.get(f"{BASE}/{route}").status_code == status
        assert _change(client, "b1").status_code == status


@pytest.mark.parametrize("reader", [True, False])
def test_trashed_books_cannot_be_opened_or_edited_until_restored(
    client, db_session, reader
):
    actor = _login(client, db_session, admin=True)
    db_session.add(UserLibraryAccess(user_id=actor.id, library_id="test-library"))
    _with_resource(db_session, 1, title="Original")
    db_session.commit()
    paths = (
        "/api/books/b1",
        "/api/books/b1/resources",
        "/api/resources/r1",
        "/api/resources/r1/assets",
    )
    for path in paths:
        assert client.get(path).status_code == 200, path
    assert can_access_asset(db_session, actor, "a1")
    assert _change(client, "b1").status_code == 200
    if reader:
        actor.role = "member"
        db_session.commit()
    for path in paths:
        assert client.get(path).status_code == 404, path
    assert not can_access_asset(db_session, actor, "a1")
    update = client.patch(
        "/api/books/b1", json={"visibilityState": "VISIBLE", "title": "Stale edit"}
    )
    assert update.status_code == 404
    if reader:
        actor.role = "admin"
        db_session.commit()
    assert _data(client, "trash")["total"] == 1
    assert _change(client, "b1", action="restore").status_code == 200
    for path in paths:
        assert client.get(path).status_code == 200, path
    assert can_access_asset(db_session, actor, "a1")
    assert client.get("/api/books/b1").json()["data"]["book"]["title"] == "Original"


def test_book_editor_can_toggle_ignore_but_cannot_send_books_to_trash(client, db_session):
    user = _login(client, db_session)
    db_session.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    _with_resource(db_session, 1)
    db_session.commit()
    path = "/api/books/b1"
    for state in ("HIDDEN", "VISIBLE"):
        saved = client.patch(path, json={"visibilityState": state})
        assert saved.status_code == 200
        assert saved.json()["data"]["book"]["visibilityState"] == state
    assert client.patch(path, json={"visibilityState": "TRASHED"}).status_code == 422
    assert client.get(path).json()["data"]["book"]["visibilityState"] == "VISIBLE"


def test_reject_invalid_requests(client, db_session):
    _login(client, db_session, admin=True)
    for route in (
        "trash?pageSize=51",
        "history?status=unknown",
        "history?page=0",
        "index?libraryId=",
    ):
        assert client.get(f"{BASE}/{route}").status_code == 422
    for ids in ([], [" "], ["b"] * 501):
        assert _change(client, *ids).status_code == 422
    assert _change(client, "b1", action="delete").status_code == 422
    assert _change(client, "b1", "b1").status_code == 409


def test_scoped_index_and_atomic_trash(client, db_session):
    manager = _login(client, db_session, manager=True)
    db_session.add(UserLibraryAccess(library_id="test-library", user_id=manager.id))
    for name in ("private", "retired"):
        db_session.add(
            Library(
                id=name,
                name=name,
                root_path=f"/{name}",
                organization_mode="FLAT",
                deletion_requested_at=datetime.now(UTC) if name == "retired" else None,
            )
        )
    db_session.flush()
    db_session.add(UserLibraryAccess(library_id="retired", user_id=manager.id))
    _with_resource(db_session, 1, title="50% off", author="甲")
    _with_resource(db_session, 2, title="500 items", author="乙")
    _with_resource(db_session, 3, library="private")
    _with_resource(db_session, 4, library="retired")
    _with_resource(db_session, 5, hidden=True)
    _with_resource(db_session, 6)
    db_session.get_one(LibraryReadableResource, "r2").import_state = "FAILED"
    db_session.get_one(LibraryReadableResource, "r6").import_state = "PENDING"
    _scan(db_session, "old", "FAILED", 30)
    _scan(db_session, "new", "RUNNING", 5)
    db_session.commit()
    (index,) = _data(client, "index")["libraries"]
    assert index["id"] == "test-library" and index["books"] == 3
    assert index["files"] == 4
    assert (index["ready"], index["failed"], index["pending"]) == (1, 1, 1)
    assert index["activeTasks"] == 1
    assert index["scanTaskId"] == "new" and index["scanState"] == "RUNNING"
    for key in ("private", "retired", "missing"):
        assert not _data(client, f"index?libraryId={key}")["libraries"]
    for key in ("b3", "b4", "b5", "missing"):
        assert _change(client, "b1", key).status_code == 409
    assert _list(client)["total"] == 3
    assert _data(client, "history")["total"] == 0
    assert _change(client, "b1", "b2").json()["data"]["changed"] == 2
    assert _list(client)["total"] == 1
    assert _data(client, "index")["libraries"][0]["ready"] == 0
    assert _data(client, "trash?libraryId=private")["total"] == 0
    assert _data(client, "trash?search=50%25")["total"] == 1
    assert _data(client, "trash?search=甲")["items"][0]["id"] == "b1"
    assert _data(client, "trash?page=2&pageSize=1")["total"] == 2
    assert _change(client, "b1", "b6").status_code == 409
    assert _change(client, "b1", "b5", action="restore").status_code == 409
    assert _data(client, "trash")["total"] == 2
    assert _change(client, "b1", "b2", action="restore").status_code == 200
    assert _change(client, "b1", action="restore").status_code == 409
    assert _list(client)["total"] == 3
    assert not _data(client, "trash")["items"]
    db_session.expire_all()
    assert db_session.get_one(LibraryBook, "b5").visibility_state == "HIDDEN"
    assert db_session.get_one(LibraryReadableResource, "r1").import_state == "READY"
    history = _data(client, "history")
    assert history["ownOnly"] and history["total"] == 2
    assert history["actions"] == ["RESTORE_BOOKS", "TRASH_BOOKS"]
    assert _data(client, "history?search=50%25%20off")["total"] == 2
    assert "500 items" in history["items"][0]["summary"]
    assert _data(client, "history?action=RESTORE_BOOKS")["total"] == 1
    assert not _data(client, "history?status=available")["items"]


@pytest.mark.parametrize("admin", [False, True])
def test_history_actor_scope_paging_status_and_privacy(client, db_session, admin):
    user = _login(client, db_session, admin=admin, manager=True)
    now = datetime.now(UTC)
    for index, (actor, action, age) in enumerate(
        (
            (None, "DELETE_FACET", 1),
            (user.id, "BULK_FIND_REPLACE", 8),
            (user.id, "MOVE_FILES", 2),
            (user.id, "BULK_UPDATE_METADATA", 1),
        )
    ):
        operation = create_operation(
            db_session,
            user_id=actor,
            action=action,
            target_type="BOOKS",
            target_id=None,
            summary=f"Edit {index}",
            payload={"private": "sensitive"},
            inverse={"private": "sensitive"},
            now=now - timedelta(days=age),
        )
    db_session.commit()
    history = _data(client, "history?pageSize=1")
    assert history["ownOnly"] is not admin
    assert "sensitive" not in str(history)
    assert len(history["items"]) == 1 and history["total"] == (4 if admin else 3)
    assert ("DELETE_FACET" in history["actions"]) is admin
    assert _data(client, "history?search=Tester")["total"] == 3
    assert _data(client, "history?status=closed")["total"] == 2
    (row,) = _data(client, "history?status=available&search=EDIT%203")["items"]
    assert row["id"] == operation["id"]
    assert row["actor"] == "Tester" and row["expiresAt"]
    undo = client.post(f"/api/library/operations/{row['id']}/undo")
    assert undo.status_code == 200, undo.text
    (undone,) = _data(client, "history?status=undone")["items"]
    assert undone["undoneAt"] and undone["id"] == row["id"]
    db_session.expire_all()
    assert db_session.get_one(LibraryOperation, row["id"]).status == "UNDONE"


def test_index_rechecks_projection_only_and_scopes_repairs(client, db_session):
    from sqlalchemy import delete, update

    from app.models import LibraryBookMetadata, book_search_index

    user = _login(client, db_session, manager=True)
    db_session.add(UserLibraryAccess(library_id="test-library", user_id=user.id))
    db_session.add(
        Library(
            id="secret", name="Secret", root_path="/secret", organization_mode="FLAT"
        )
    )
    db_session.flush()
    for key in range(1, 6):
        _with_resource(
            db_session,
            key,
            title=f"Catalog {key}",
            hidden=key == 4,
            library="secret" if key == 5 else "test-library",
        )
    # Model both possible projection faults in the fixture, without changing the source.
    db_session.execute(
        delete(book_search_index).where(
            book_search_index.c.bookId.in_(("b1", "b4", "b5"))
        )
    )
    db_session.execute(
        update(book_search_index)
        .where(book_search_index.c.bookId == "b2")
        .values(title="wrong")
    )
    db_session.commit()
    check = "index/check?libraryId=test-library"
    repair = f"{BASE}/index/repair"
    assert client.get(f"{BASE}/index/check?libraryId=secret").status_code == 404
    assert (
        client.post(repair, json={"libraryId": "secret", "bookIds": ["b5"]}).status_code
        == 404
    )
    assert (
        client.post(
            repair, json={"libraryId": "test-library", "bookIds": ["b1"] * 101}
        ).status_code
        == 422
    )
    assert _list(client, search="Catalog")["total"] == 1
    assert _list(client, search="wrong")["total"] == 1
    assert _data(client, check) == {
        "checked": 3,
        "staleIds": ["b1", "b2"],
        "nextAfter": None,
    }
    assert _data(client, check + "&after=b1")["staleIds"] == ["b2"]
    batch = {"libraryId": "test-library", "bookIds": ["b1", "b2", "b3", "b4", "b5"]}
    response = client.post(repair, json=batch)
    assert response.status_code == 200, response.text
    assert response.json()["data"]["repaired"] == 2
    assert not _data(client, check)["staleIds"]
    assert client.post(repair, json=batch).json()["data"]["repaired"] == 0
    assert _data(client, "history?action=REPAIR_SEARCH_INDEX")["total"] == 1
    db_session.expire_all()
    assert db_session.get_one(LibraryBookMetadata, "b2").title == "Catalog 2"
    assert _list(client, search="Catalog")["total"] == 3
    assert _list(client, search="wrong")["total"] == 0


@pytest.mark.skipif(
    sys.platform not in {"linux", "darwin"}, reason="native file move runtime"
)
def test_move_history_paths_require_an_owned_accessible_move(
    client, db_session, tmp_path
):
    from app.bootstrap.file_moves import build_file_move_worker
    from app.core.auth import create_session
    from app.models.auth import User
    from tests.integration.modules.library.test_admin_folders import (
        KEY,
        _preview,
        _source,
        _submit,
    )

    user = _login(client, db_session, manager=True)
    grant = UserLibraryAccess(user_id=user.id, library_id=KEY)
    db_session.add(grant)
    source = _source(db_session, tmp_path / "journal")
    plan = _preview(client).json()["data"]
    move_id = _submit(client, plan["planId"])
    assert build_file_move_worker(db_session).process_once()
    (entry,) = _data(client, "history?search=new%20name")["items"]
    assert entry["summary"] == f"{source.name} → history/new name.epub"
    assert entry["moveId"] == move_id
    assert str(tmp_path) not in str(entry)
    assert _data(client, "history?search=a%20book")["total"] == 1
    assert (
        _data(client, f"folders/moves?operationId={move_id}")["items"][0]["id"]
        == move_id
    )
    db_session.delete(grant)
    db_session.commit()
    assert _data(client, "history?search=new%20name")["total"] == 0
    (hidden,) = _data(client, "history?action=MOVE_FILES")["items"]
    assert hidden["moveId"] is None and "epub" not in str(hidden)

    # Global history is readable by another administrator. The actor's own
    # move listing and its paths remain private even in the global journal.
    other = User(account="second", name="Second", role="admin", password_hash="unused")
    db_session.add(other)
    db_session.flush()
    _, session = create_session(db_session, other.id)
    db_session.commit()
    client.cookies.set("shuku_session", session)
    (foreign,) = _data(client, "history?action=MOVE_FILES")["items"]
    assert foreign["actor"] == "Tester" and foreign["moveId"] is None
    assert "epub" not in str(foreign)
    assert _data(client, "history?search=new%20name")["total"] == 0
