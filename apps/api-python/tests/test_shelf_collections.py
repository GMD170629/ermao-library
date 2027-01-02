from __future__ import annotations

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import event
from sqlalchemy.orm import Session

from app.core.auth import hash_password
from app.models.auth import User


def _login(client: TestClient, db: Session) -> User:
    user = User(
        account="collection-owner@example.com",
        name="合集用户",
        password_hash=hash_password("starshipnas"),
        role="admin",
    )
    db.add(user)
    db.commit()
    response = client.post(
        "/api/auth/login",
        json={
            "account": "collection-owner@example.com",
            "password": "starshipnas",
        },
    )
    assert response.status_code == 200
    return user


def _create_shelf(
    client: TestClient,
    *,
    name: str,
    kind: str = "STATIC",
    member_shelf_ids: list[str] | None = None,
) -> dict[str, object]:
    payload: dict[str, object] = {"name": name, "kind": kind}
    if member_shelf_ids is not None:
        payload["memberShelfIds"] = member_shelf_ids
    response = client.post("/api/shelves", json=payload)
    assert response.status_code == 201, response.text
    return response.json()["data"]["shelf"]


def test_collection_membership_is_many_to_many_and_exposed_in_views(
    client: TestClient,
    db_session: Session,
) -> None:
    _login(client, db_session)
    static_shelf = _create_shelf(client, name="普通书架")
    smart_shelf = _create_shelf(client, name="智能书架", kind="SMART")
    first_collection = _create_shelf(
        client,
        name="第一合集",
        kind="COLLECTION",
        member_shelf_ids=[str(static_shelf["id"]), str(smart_shelf["id"])],
    )
    second_collection = _create_shelf(
        client,
        name="第二合集",
        kind="COLLECTION",
        member_shelf_ids=[str(static_shelf["id"])],
    )

    listed = client.get("/api/shelves").json()["data"]["shelves"]
    by_id = {shelf["id"]: shelf for shelf in listed}
    assert by_id[first_collection["id"]]["kind"] == "COLLECTION"
    assert by_id[first_collection["id"]]["shelfCount"] == 2
    assert by_id[static_shelf["id"]]["collectionIds"] == [
        first_collection["id"],
        second_collection["id"],
    ]
    assert by_id[smart_shelf["id"]]["collectionIds"] == [first_collection["id"]]

    detail = client.get(f"/api/shelves/{first_collection['id']}?page=1&pageSize=1")
    assert detail.status_code == 200
    collection = detail.json()["data"]["shelf"]
    assert collection["memberShelfIds"] == [
        static_shelf["id"],
        smart_shelf["id"],
    ]
    assert collection["shelfCount"] == 2
    assert collection["totalPages"] == 2
    assert len(collection["shelves"]) == 1
    assert "books" not in collection
    with_book_options = client.get(
        f"/api/shelves/{first_collection['id']}",
        params={"pageSize": 1, "sort": "title", "status": "READING"},
    )
    assert with_book_options.json()["data"]["shelf"] == collection

    updated = client.patch(
        f"/api/shelves/{static_shelf['id']}",
        json={"collectionIds": [second_collection["id"]]},
    )
    assert updated.status_code == 200
    assert updated.json()["data"]["shelf"]["collectionIds"] == [second_collection["id"]]
    first_detail = client.get(f"/api/shelves/{first_collection['id']}").json()["data"][
        "shelf"
    ]
    assert first_detail["memberShelfIds"] == [smart_shelf["id"]]


def test_collection_rejects_book_nesting_and_nonempty_deletion(
    client: TestClient,
    db_session: Session,
) -> None:
    _login(client, db_session)
    member = _create_shelf(client, name="成员书架")

    with_books = client.post(
        "/api/shelves",
        json={
            "name": "非法合集",
            "kind": "COLLECTION",
            "bookIds": ["book-does-not-matter"],
        },
    )
    assert with_books.status_code == 400
    assert with_books.json()["error"]["code"] == "COLLECTION_CANNOT_CONTAIN_BOOKS"

    collection = _create_shelf(
        client,
        name="有效合集",
        kind="COLLECTION",
        member_shelf_ids=[member["id"]],
    )
    nested = client.post(
        "/api/shelves",
        json={
            "name": "嵌套合集",
            "kind": "COLLECTION",
            "memberShelfIds": [collection["id"]],
        },
    )
    assert nested.status_code == 400
    assert nested.json()["error"]["code"] == "INVALID_COLLECTION_MEMBER"

    blocked = client.delete(f"/api/shelves/{collection['id']}")
    assert blocked.status_code == 409
    assert blocked.json()["error"]["code"] == "SHELF_COLLECTION_NOT_EMPTY"

    # The removed bulk-book bridge must not be reintroduced just to mutate a shelf.
    bulk_bridge = client.post(
        "/api/books/bulk",
        json={
            "ids": ["book-does-not-matter"],
            "action": "add_to_shelf",
            "shelfId": collection["id"],
        },
    )
    assert bulk_bridge.status_code in {404, 405}

    member_deleted = client.delete(f"/api/shelves/{member['id']}")
    assert member_deleted.status_code == 200
    emptied = client.get(f"/api/shelves/{collection['id']}").json()["data"]["shelf"]
    assert emptied["shelfCount"] == 0
    assert emptied["memberShelfIds"] == []
    deleted = client.delete(f"/api/shelves/{collection['id']}")
    assert deleted.status_code == 200
    assert deleted.json()["data"]["deleted"] is True


@pytest.mark.parametrize("role", ["admin", "member"])
def test_shelf_navigation_only_reads_owned_names_and_collection_links(
    client, db_session, role
):
    from app.models.shelf import Shelf

    user = _login(client, db_session)
    user.role = role
    db_session.commit()
    first = _create_shelf(client, name="Ordinary")
    smart = _create_shelf(client, name="Smart", kind="SMART")
    collection = _create_shelf(
        client,
        name="Collection",
        kind="COLLECTION",
        member_shelf_ids=[str(first["id"]), str(smart["id"])],
    )
    other = User(
        id="navigation-other",
        account="navigation-other@example.test",
        name="Other",
        password_hash="unused",
        role="member",
    )
    db_session.add(other)
    db_session.flush()
    db_session.add(
        Shelf(
            id="foreign-navigation",
            owner_user_id=other.id,
            name="Foreign",
            kind="SMART",
            rules_json="{}",
            pinned=True,
        )
    )
    db_session.commit()
    statements = []

    def before(_c, _cursor, sql, _parameters, _context, _many):
        statements.append(sql)

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        response = client.get("/api/shelves/navigation")
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert response.status_code == 200, response.text
    items = {item["id"]: item for item in response.json()["data"]["shelves"]}
    assert set(items) == {first["id"], smart["id"], collection["id"]}
    assert (
        items[first["id"]]["collectionIds"]
        == items[smart["id"]]["collectionIds"]
        == [collection["id"]]
    )
    assert items[collection["id"]]["collectionIds"] == []
    assert all(
        set(item) == {"id", "name", "kind", "collectionIds"} for item in items.values()
    )
    assert not any(
        "LibraryBook" in sql
        or "LibraryReadableResource" in sql
        or "ShelfBook" in sql
        or "rulesJson" in sql
        or "description" in sql
        for sql in statements
    )


def test_shelf_navigation_requires_login(client):
    assert client.get("/api/shelves/navigation").status_code == 401
