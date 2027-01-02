"""Contract tests for canonical auditable multi-Book operations."""

from __future__ import annotations

import hashlib
from datetime import UTC, datetime
from io import BytesIO

import pytest
from PIL import Image
from sqlalchemy import event, select

from app.bootstrap.library import bulk_shelf_membership
from app.bootstrap.library_resource_actions import bulk_covers
from app.core.auth import hash_password
from app.core.authorization import authorization_context
from app.models import (
    Library,
    LibraryBook,
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryImportTask,
    LibraryOperation,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibrarySourceNode,
    LibrarySourceNodeMetadata,
    ReaderResourceReadingStatusV5,
)
from app.models.auth import User, UserLibraryAccess
from app.models.shelf import Shelf, ShelfBook
from app.modules.library.application.bulk_operations import (
    BookShelfChanges,
    BulkBookAccessError,
    BulkCoverCommand,
)
from app.modules.library.infrastructure import operations as operation_store
from app.modules.library.infrastructure.source_node_cover import (
    FilesystemSourceNodeCoverPublication,
)

PASSWORD = "BulkContract123!"


def _path_key(relative_path: str) -> str:
    return "v1:" + hashlib.sha256(relative_path.encode()).hexdigest()


def _login(client, db_session, *, role: str = "admin") -> User:
    user = User(
        id=f"bulk-{role}",
        account=f"bulk-{role}@example.com",
        name=f"Bulk {role}",
        password_hash=hash_password(PASSWORD),
        role=role,
    )
    db_session.add(user)
    db_session.flush()
    if role != "admin":
        db_session.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    db_session.commit()
    response = client.post(
        "/api/auth/login",
        json={"account": user.account, "password": PASSWORD},
    )
    assert response.status_code == 200
    return user


def _add_book(db_session, *, index: int) -> None:
    book_id = f"bulk-book-{index}"
    relative_path = f"{book_id}.epub"
    node = LibrarySourceNode(
        id=f"{book_id}-node",
        library_id="test-library",
        relative_path=relative_path,
        path_key=_path_key(relative_path),
        name=relative_path,
        physical_kind="REGULAR_FILE",
        observed_size_bytes=100,
        observed_mtime_ns=0,
        observed_at=datetime.now(UTC),
    )
    db_session.add(node)
    db_session.flush()
    db_session.add(
        LibraryBook(
            id=book_id,
            library_id="test-library",
            source_node_id=node.id,
        )
    )
    db_session.flush()
    db_session.add(
        LibraryBookMetadata(
            book_id=book_id,
            title=f"旧书名 {index}",
            normalized_title=f"旧书名{index}",
            author="旧作者",
            normalized_author="旧作者",
        )
    )
    db_session.flush()
    resource_id = f"bulk-resource-{index}"
    db_session.add(
        LibraryReadableResource(
            id=resource_id,
            library_id="test-library",
            book_id=book_id,
            source_node_id=node.id,
            adapter_id="epub-file",
            adapter_version="1",
            format="EPUB",
            import_state="READY",
        )
    )
    db_session.flush()
    db_session.add(
        LibraryReadableResourceMetadata(
            resource_id=resource_id,
            title=f"第 {index} 卷",
            resource_index=index,
        )
    )


def _seed_books(db_session) -> tuple[str, str]:
    _add_book(db_session, index=1)
    _add_book(db_session, index=2)
    db_session.flush()
    tag = LibraryFacet(
        id="bulk-tag-old",
        kind="TAG",
        name="临时",
        normalized_name="临时",
        aliases="[]",
    )
    db_session.add(tag)
    db_session.flush()
    db_session.add_all(
        [
            LibraryBookFacet(
                facet_id=tag.id,
                book_id="bulk-book-1",
                sort_order=0,
            ),
            LibraryBookFacet(
                facet_id=tag.id,
                book_id="bulk-book-2",
                sort_order=0,
            ),
        ]
    )
    db_session.commit()
    return "bulk-book-1", "bulk-book-2"


def _png_cover() -> bytes:
    output = BytesIO()
    Image.new("RGB", (80, 120), color=(202, 92, 48)).save(output, format="PNG")
    return output.getvalue()


def _configure_local_covers(db_session, test_settings) -> dict[str, bytes]:
    library = db_session.get(Library, "test-library")
    assert library is not None
    root = test_settings.resolved_library_root
    root.mkdir(parents=True, exist_ok=True)
    library.root_path = str(root)
    covers: dict[str, bytes] = {}
    for index in (1, 2):
        book_id = f"bulk-book-{index}"
        node = db_session.get(LibrarySourceNode, f"{book_id}-node")
        resource = db_session.get(
            LibraryReadableResource,
            f"bulk-resource-{index}",
        )
        assert node is not None and resource is not None
        source = root / node.relative_path
        source.write_bytes(b"local publication")
        cover = _png_cover()
        cover_name = f"local-cover-{index}.png"
        (root / cover_name).write_bytes(cover)
        source.with_suffix(".opf").write_text(
            f'''<package xmlns="http://www.idpf.org/2007/opf"
 xmlns:dc="http://purl.org/dc/elements/1.1/" version="3.0">
 <metadata><dc:title>本地标题 {index}</dc:title></metadata>
 <manifest><item id="cover" href="{cover_name}" media-type="image/png"
 properties="cover-image"/></manifest>
</package>''',
            encoding="utf-8",
        )
        resource.adapter_id = "epub"
        covers[book_id] = cover
    db_session.commit()
    return covers


def test_bulk_metadata_updates_facets_and_writes_library_operation(
    client, db_session
) -> None:
    user = _login(client, db_session)
    book_ids = _seed_books(db_session)

    response = client.post(
        "/api/library/operations/books/metadata",
        json={
            "ids": list(book_ids),
            "fields": {"author": "新作者", "seriesName": "新丛书"},
            "addTags": ["科幻"],
            "removeTags": ["临时"],
        },
    )

    assert response.status_code == 200, response.text
    payload = response.json()["data"]
    assert payload["updated"] == 2
    assert payload["operation"]["action"] == "BULK_UPDATE_METADATA"
    refreshed = client.get(f"/api/books/{book_ids[0]}")
    assert refreshed.status_code == 200, refreshed.text
    assert refreshed.json()["data"]["book"]["tags"] == ["科幻"]
    operation = db_session.get(LibraryOperation, payload["operation"]["id"])
    assert operation is not None and operation.user_id == user.id
    for book_id in book_ids:
        metadata = db_session.get(LibraryBookMetadata, book_id)
        assert metadata is not None
        assert metadata.author == "新作者"
        assert metadata.series_name == "新丛书"
        facets = set(
            db_session.scalars(
                select(LibraryFacet.name)
                .join(
                    LibraryBookFacet,
                    LibraryBookFacet.facet_id == LibraryFacet.id,
                )
                .where(LibraryBookFacet.book_id == book_id)
            ).all()
        )
        assert facets == {"新作者", "新丛书", "科幻"}

    undone = client.post(f"/api/library/operations/{payload['operation']['id']}/undo")
    assert undone.status_code == 200, undone.text
    assert undone.json()["data"]["operation"]["status"] == "UNDONE"
    db_session.expire_all()
    for book_id in book_ids:
        metadata = db_session.get(LibraryBookMetadata, book_id)
        assert metadata is not None
        assert metadata.author == "旧作者"
        assert metadata.series_name is None
        facets = set(
            db_session.scalars(
                select(LibraryFacet.name)
                .join(LibraryBookFacet, LibraryBookFacet.facet_id == LibraryFacet.id)
                .where(LibraryBookFacet.book_id == book_id)
            ).all()
        )
        assert facets == {"临时"}
    restored = client.get(f"/api/books/{book_ids[0]}")
    assert restored.status_code == 200, restored.text
    assert restored.json()["data"]["book"]["tags"] == ["临时"]
    repeated = client.post(f"/api/library/operations/{payload['operation']['id']}/undo")
    assert repeated.status_code == 409


def test_bulk_find_replace_previews_and_updates_resource_titles(
    client, db_session
) -> None:
    _login(client, db_session)
    book_ids = _seed_books(db_session)
    request = {
        "ids": list(book_ids),
        "field": "resourceTitle",
        "find": "卷",
        "replacement": "册",
        "regex": False,
        "caseSensitive": False,
        "startNumber": 1,
    }

    preview = client.post(
        "/api/library/operations/books/find-replace-preview",
        json=request,
    )
    assert preview.status_code == 200, preview.text
    assert preview.json()["data"]["changedBooks"] == 2
    assert preview.json()["data"]["changedValues"] == 2

    applied = client.post(
        "/api/library/operations/books/find-replace",
        json=request,
    )
    assert applied.status_code == 200, applied.text
    assert applied.json()["data"]["changedValues"] == 2
    assert (
        db_session.get(LibraryReadableResourceMetadata, "bulk-resource-1").title
        == "第 1 册"
    )
    assert (
        db_session.get(LibraryReadableResourceMetadata, "bulk-resource-2").title
        == "第 2 册"
    )

    undone = client.post(
        f"/api/library/operations/{applied.json()['data']['operation']['id']}/undo"
    )
    assert undone.status_code == 200, undone.text
    db_session.expire_all()
    assert (
        db_session.get(LibraryReadableResourceMetadata, "bulk-resource-1").title
        == "第 1 卷"
    )
    assert (
        db_session.get(LibraryReadableResourceMetadata, "bulk-resource-2").title
        == "第 2 卷"
    )


def _personal_shelves(db_session, user_id: str) -> None:
    other = User(
        id="shelf-owner",
        account="other@example.com",
        name="Other",
        password_hash="unused",
        role="member",
    )
    db_session.add(other)
    db_session.flush()
    db_session.add_all(
        [
            Shelf(id="first", name="First", owner_user_id=user_id, pinned=True),
            Shelf(id="second", name="第二个", owner_user_id=user_id),
            Shelf(id="smart", name="Smart", owner_user_id=user_id, kind="SMART"),
            Shelf(
                id="collection", name="Group", owner_user_id=user_id, kind="COLLECTION"
            ),
            Shelf(id="other", name="Other person's shelf", owner_user_id=other.id),
        ]
    )
    db_session.flush()
    db_session.add_all(
        [
            ShelfBook(shelf_id="first", book_id="bulk-book-1"),
            ShelfBook(shelf_id="second", book_id="bulk-book-2"),
            ShelfBook(shelf_id="other", book_id="bulk-book-1"),
        ]
    )
    db_session.commit()


@pytest.mark.parametrize("role", ["member", "admin"])
def test_book_shelf_navigation_only_reads_the_authorized_book_and_owned_static_shelves(
    client, db_session, role
) -> None:
    user = _login(client, db_session, role=role)
    book_id, _ = _seed_books(db_session)
    url = "/api/shelves/navigation"
    assert client.get(url, params={"bookId": book_id}).json()["data"] == {
        "memberships": []
    }
    _personal_shelves(db_session, user.id)
    statements = []

    def before(_connection, _cursor, sql, _parameters, _context, _many):
        statements.append(sql)

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        response = client.get(url, params={"bookId": book_id})
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert response.status_code == 200, response.text
    assert response.json()["data"] == {
        "memberships": [
            {"id": "first", "name": "First", "containsBook": True},
            {"id": "second", "name": "第二个", "containsBook": False},
        ]
    }
    assert (
        len([sql for sql in statements if '"Shelf"' in sql or '"ShelfBook"' in sql])
        == 1
    )
    assert not any(
        table in sql
        for sql in statements
        for table in (
            "LibraryBookMetadata",
            "LibraryReadableResource",
            "ShelfCollectionMembership",
            "rulesJson",
        )
    )


def test_book_shelf_edit_changes_only_selected_links_in_one_operation(
    client, db_session
) -> None:
    user = _login(client, db_session, role="member")
    book_id, other_id = _seed_books(db_session)
    _personal_shelves(db_session, user.id)
    # Another device added this shelf after the picker opened.
    db_session.add(Shelf(id="later", name="Later", owner_user_id=user.id))
    db_session.flush()
    db_session.add(ShelfBook(shelf_id="later", book_id=book_id))
    db_session.commit()
    path = f"/api/books/{book_id}/shelf-memberships"
    changes = {"addShelfIds": ["second"], "removeShelfIds": ["first"]}
    response = client.patch(path, json=changes)
    assert response.status_code == 200, response.text
    assert response.json()["data"] == {"updated": 2}
    operation = db_session.scalars(
        select(LibraryOperation).where(
            LibraryOperation.action == "BULK_SHELF_MEMBERSHIP"
        )
    ).one()
    assert (operation.user_id, operation.target_id, operation.status) == (
        user.id,
        book_id,
        "FINALIZED",
    )
    assert client.patch(path, json=changes).json()["data"] == {"updated": 0}
    assert list(db_session.scalars(select(LibraryOperation.id))) == [operation.id]
    assert set(db_session.execute(select(ShelfBook.shelf_id, ShelfBook.book_id))) == {
        ("second", book_id),
        ("second", other_id),
        ("later", book_id),
        ("other", book_id),
    }
    reloaded = client.get("/api/shelves/navigation", params={"bookId": book_id})
    assert {
        s["id"] for s in reloaded.json()["data"]["memberships"] if s["containsBook"]
    } == {
        "second",
        "later",
    }


def test_book_shelf_edit_rejects_non_owned_or_non_static_targets_without_partial_changes(
    client,
    db_session,
) -> None:
    user = _login(client, db_session)
    book_id, _ = _seed_books(db_session)
    _personal_shelves(db_session, user.id)
    path = f"/api/books/{book_id}/shelf-memberships"
    for target in ("missing", "other", "smart", "collection"):
        response = client.patch(
            path, json={"addShelfIds": ["second", target], "removeShelfIds": ["first"]}
        )
        assert response.status_code == 422
        assert response.json()["error"]["code"] == "INVALID_BULK_BOOK_OPERATION"
        assert response.json()["error"]["message"] == "STATIC_SHELF_REQUIRED"
    for add, remove in [
        ([], []),
        (["second", "second"], []),
        (["first"], ["first"]),
        ([" "], []),
        (["second"], ["first", "first"]),
    ]:
        assert (
            client.patch(
                path, json={"addShelfIds": add, "removeShelfIds": remove}
            ).status_code
            == 422
        )
    assert set(
        db_session.scalars(
            select(ShelfBook.shelf_id).where(ShelfBook.book_id == book_id)
        )
    ) == {"first", "other"}
    assert db_session.scalar(select(LibraryOperation.id)) is None


def test_book_shelf_permissions_hide_revoked_and_trashed_books(
    client, db_session
) -> None:
    book_id, other_id = _seed_books(db_session)
    path = "/api/shelves/navigation"
    changes = {"addShelfIds": ["second"], "removeShelfIds": []}
    assert client.get(path, params={"bookId": book_id}).status_code == 401
    assert (
        client.patch(
            f"/api/books/{book_id}/shelf-memberships", json=changes
        ).status_code
        == 401
    )
    user = _login(client, db_session, role="member")
    _personal_shelves(db_session, user.id)
    db_session.get(LibraryBook, book_id).visibility_state = "TRASHED"
    db_session.commit()
    assert client.get(path, params={"bookId": " "}).status_code == 422
    for target in (book_id, "missing", other_id):
        if target == other_id:
            db_session.delete(db_session.scalars(select(UserLibraryAccess)).one())
            db_session.commit()
        for result in (
            client.get(path, params={"bookId": target}),
            client.patch(f"/api/books/{target}/shelf-memberships", json=changes),
        ):
            assert result.status_code == 404
            assert result.json()["error"]["code"] == "BOOK_NOT_FOUND"
    assert db_session.scalar(select(LibraryOperation.id)) is None


def test_book_shelf_removal_failure_rolls_back_additions_and_history(
    client, db_session
) -> None:
    user = _login(client, db_session, role="member")
    book_id, _ = _seed_books(db_session)
    _personal_shelves(db_session, user.id)
    changes = BookShelfChanges(
        authorization_context(db_session, user), book_id, ("second",), ("first",)
    )
    engine = db_session.get_bind()

    def reject_delete(_connection, _cursor, sql, _parameters, _context, _many):
        if sql.startswith('DELETE FROM "ShelfBook"'):
            raise RuntimeError("shelf removal failed")

    event.listen(engine, "before_cursor_execute", reject_delete)
    try:
        with pytest.raises(RuntimeError, match="shelf removal failed"):
            bulk_shelf_membership(db_session).for_book(changes)
    finally:
        event.remove(engine, "before_cursor_execute", reject_delete)
    assert set(
        db_session.scalars(
            select(ShelfBook.shelf_id).where(ShelfBook.book_id == book_id)
        )
    ) == {"first", "other"}
    assert db_session.scalar(select(LibraryOperation.id)) is None


def test_book_shelf_edit_rechecks_the_authorization_version_before_writing(
    client, db_session
) -> None:
    user = _login(client, db_session, role="member")
    book_id, _ = _seed_books(db_session)
    _personal_shelves(db_session, user.id)
    stale = authorization_context(db_session, user)
    user.authz_version += 1
    db_session.commit()
    with pytest.raises(BulkBookAccessError):
        bulk_shelf_membership(db_session).for_book(
            BookShelfChanges(stale, book_id, ("second",), ("first",))
        )
    assert set(
        db_session.scalars(
            select(ShelfBook.shelf_id).where(ShelfBook.book_id == book_id)
        )
    ) == {"first", "other"}
    assert db_session.scalar(select(LibraryOperation.id)) is None


def test_large_shelf_edit_keeps_sql_bounded_and_rolls_back_all_chunks(
    client, db_session
) -> None:
    user = _login(client, db_session)
    book_id, _ = _seed_books(db_session)
    shelf_ids = tuple(f"shelf-{index}" for index in range(301))
    db_session.add_all(
        Shelf(id=shelf_id, name=shelf_id, owner_user_id=user.id)
        for shelf_id in shelf_ids
    )
    db_session.commit()
    engine = db_session.get_bind()
    changes = BookShelfChanges(
        authorization_context(db_session, user), book_id, shelf_ids, ()
    )
    inserts = []

    def interrupt_second_chunk(_connection, _cursor, sql, parameters, _context, _many):
        if sql.startswith('INSERT INTO "ShelfBook"'):
            inserts.append(len(parameters))
            if len(inserts) == 2:
                raise RuntimeError("second chunk failed")

    event.listen(engine, "before_cursor_execute", interrupt_second_chunk)
    try:
        with pytest.raises(RuntimeError, match="second chunk failed"):
            bulk_shelf_membership(db_session).for_book(changes)
    finally:
        event.remove(engine, "before_cursor_execute", interrupt_second_chunk)
    assert len(inserts) == 2 and max(inserts) <= 900
    assert db_session.scalar(select(ShelfBook.book_id)) is None
    assert db_session.scalar(select(LibraryOperation.id)) is None
    response = client.patch(
        f"/api/books/{book_id}/shelf-memberships",
        json={"addShelfIds": list(shelf_ids), "removeShelfIds": []},
    )
    assert response.status_code == 200, response.text
    assert response.json()["data"] == {"updated": len(shelf_ids)}
    assert set(db_session.scalars(select(ShelfBook.shelf_id))) == set(shelf_ids)


def test_personal_bulk_shelf_and_reading_status_are_not_manager_only(
    client, db_session
) -> None:
    user = _login(client, db_session, role="member")
    book_ids = _seed_books(db_session)
    db_session.add(
        Shelf(
            id="bulk-shelf",
            owner_user_id=user.id,
            name="待读",
            kind="STATIC",
            rules_json="{}",
        )
    )
    db_session.commit()

    shelf_response = client.post(
        "/api/library/operations/books/shelf-membership",
        json={
            "ids": list(book_ids),
            "shelfId": "bulk-shelf",
            "membership": "ADD",
        },
    )
    assert shelf_response.status_code == 200, shelf_response.text
    assert shelf_response.json()["data"]["updated"] == 2
    assert set(
        db_session.scalars(
            select(ShelfBook.book_id).where(ShelfBook.shelf_id == "bulk-shelf")
        ).all()
    ) == set(book_ids)

    for membership, ids, expected in [
        ("ADD", list(book_ids), 0),
        ("REMOVE", [book_ids[0]], 1),
        ("REMOVE", [book_ids[0]], 0),
        ("ADD", list(book_ids), 1),
    ]:
        result = client.post(
            "/api/library/operations/books/shelf-membership",
            json={"ids": ids, "shelfId": "bulk-shelf", "membership": membership},
        )
        assert result.status_code == 200, result.text
        assert result.json()["data"]["updated"] == expected
        assert result.json()["data"]["changedValues"] == expected
        assert result.json()["data"]["operation"]["undoAvailable"] is False

    reading_response = client.post(
        "/api/library/operations/books/reading-status",
        json={"ids": list(book_ids), "status": "FINISHED"},
    )
    assert reading_response.status_code == 200, reading_response.text
    assert reading_response.json()["data"]["updated"] == 2
    assert reading_response.json()["data"]["operation"]["undoAvailable"] is False
    statuses = db_session.scalars(
        select(ReaderResourceReadingStatusV5).where(
            ReaderResourceReadingStatusV5.user_id == user.id
        )
    ).all()
    assert {row.resource_id for row in statuses} == {
        "bulk-resource-1",
        "bulk-resource-2",
    }
    assert {row.status for row in statuses} == {"FINISHED"}

    repeated = client.post(
        "/api/library/operations/books/reading-status",
        json={"ids": list(book_ids), "status": "FINISHED"},
    )
    assert repeated.status_code == 200, repeated.text
    assert repeated.json()["data"]["updated"] == 0
    assert repeated.json()["data"]["changedValues"] == 0

    recent_books = client.get("/api/dashboard/recent-books", params={"limit": 10})
    recent_reading = client.get("/api/dashboard/recent-reading", params={"limit": 10})
    continuing = client.get("/api/dashboard/continue-reading")
    assert recent_books.status_code == 200, recent_books.text
    assert recent_reading.status_code == 200, recent_reading.text
    assert continuing.status_code == 200, continuing.text
    assert {book["id"] for book in recent_books.json()["data"]["books"]} == set(
        book_ids
    )
    # A status-only mutation is intentionally independent from Reader
    # presentation/progress.  Dashboard reading activity is presentation
    # backed, so it must not invent a 100% snapshot for these resources.
    assert recent_reading.json()["data"]["books"] == []
    continue_item = continuing.json()["data"]["item"]
    assert continue_item is None


def test_bulk_metadata_noop_is_finalized_and_reports_no_changes(
    client, db_session
) -> None:
    _login(client, db_session)
    book_ids = _seed_books(db_session)

    response = client.post(
        "/api/library/operations/books/metadata",
        json={
            "ids": list(book_ids),
            "fields": {"author": "旧作者"},
            "addTags": ["临时"],
            "removeTags": ["不存在"],
        },
    )

    assert response.status_code == 200, response.text
    payload = response.json()["data"]
    assert payload["updated"] == 0
    assert payload["changedValues"] == 0
    assert payload["operation"]["status"] == "FINALIZED"
    assert payload["operation"]["undoAvailable"] is False


def test_bulk_cover_write_failure_rolls_back_and_reverts_published_files(
    client, db_session, test_settings, monkeypatch
) -> None:
    user = _login(client, db_session)
    book_ids = _seed_books(db_session)

    def fail_operation_write(*args, **kwargs):
        raise RuntimeError("operation write failed")

    monkeypatch.setattr(
        operation_store, "write_prepared_operation", fail_operation_write
    )
    with pytest.raises(RuntimeError, match="operation write failed"):
        bulk_covers(db_session, test_settings).execute(
            BulkCoverCommand(
                context=authorization_context(db_session, user),
                book_ids=book_ids,
                action="replace",
                ratio="2:3",
                quality=82,
                max_dimension=1600,
                cover_content=_png_cover(),
            )
        )

    db_session.expire_all()
    for book_id in book_ids:
        assert db_session.get(LibraryBookMetadata, book_id).cover_path is None
    assert not tuple(test_settings.resolved_storage_root.rglob("*.jpg"))


def test_bulk_cover_replace_publishes_each_book_anchor_and_records_operation(
    client, db_session, test_settings, monkeypatch
) -> None:
    _login(client, db_session)
    book_ids = _seed_books(db_session)
    original_publish = FilesystemSourceNodeCoverPublication.publish

    def publish_outside_transaction(self, *args, **kwargs):
        assert not db_session.in_transaction()
        return original_publish(self, *args, **kwargs)

    with monkeypatch.context() as patch:
        patch.setattr(
            FilesystemSourceNodeCoverPublication,
            "publish",
            publish_outside_transaction,
        )
        response = client.post(
            "/api/library/operations/books/covers",
            data={
                "ids": f'["{book_ids[0]}","{book_ids[1]}"]',
                "action": "replace",
                "ratio": "2:3",
                "quality": "82",
                "maxDimension": "1600",
            },
            files={"cover": ("cover.png", _png_cover(), "image/png")},
        )

    assert response.status_code == 200, response.text
    payload = response.json()["data"]
    assert payload["updated"] == 2
    assert payload["skipped"] == []
    assert payload["operation"]["action"] == "BULK_BOOK_COVERS"
    assert payload["operation"]["undoAvailable"] is False
    for index, book_id in enumerate(book_ids, start=1):
        book_metadata = db_session.get(LibraryBookMetadata, book_id)
        source_metadata = db_session.get(
            LibrarySourceNodeMetadata, f"bulk-book-{index}-node"
        )
        assert book_metadata is not None and source_metadata is not None
        assert book_metadata.cover_path == source_metadata.cover_path
        assert book_metadata.cover_status == "READY"
        assert source_metadata.cover_path is not None
        assert (
            test_settings.resolved_storage_root / source_metadata.cover_path
        ).is_file()

    rejected_undo = client.post(
        f"/api/library/operations/{payload['operation']['id']}/undo"
    )
    assert rejected_undo.status_code == 409

    cropped = client.post(
        "/api/library/operations/books/covers",
        data={
            "ids": f'["{book_ids[0]}","{book_ids[1]}"]',
            "action": "crop",
            "ratio": "1:1",
            "quality": "82",
            "maxDimension": "1600",
        },
    )
    assert cropped.status_code == 200, cropped.text
    db_session.expire_all()
    for book_id in book_ids:
        cover_path = db_session.get(LibraryBookMetadata, book_id).cover_path
        assert cover_path is not None
        with Image.open(test_settings.resolved_storage_root / cover_path) as image:
            assert image.width == image.height

    expected_covers = _configure_local_covers(db_session, test_settings)
    before_tasks = tuple(db_session.scalars(select(LibraryImportTask.id)))
    regenerated = client.post(
        "/api/library/operations/books/covers",
        data={
            "ids": f'["{book_ids[0]}","{book_ids[1]}"]',
            "action": "regenerate",
            "ratio": "2:3",
            "quality": "82",
            "maxDimension": "1600",
        },
    )
    assert regenerated.status_code == 200, regenerated.text
    assert regenerated.json()["data"]["updated"] == 2
    assert regenerated.json()["data"]["skipped"] == []
    db_session.expire_all()
    for index, book_id in enumerate(book_ids, start=1):
        book_metadata = db_session.get(LibraryBookMetadata, book_id)
        resource_metadata = db_session.get(
            LibraryReadableResourceMetadata, f"bulk-resource-{index}"
        )
        source_metadata = db_session.get(
            LibrarySourceNodeMetadata, f"bulk-book-{index}-node"
        )
        assert book_metadata is not None and book_metadata.cover_status == "READY"
        assert (
            resource_metadata is not None and resource_metadata.cover_status == "READY"
        )
        assert source_metadata is not None and source_metadata.cover_status == "READY"
        assert book_metadata.cover_path == source_metadata.cover_path
        assert resource_metadata.cover_path is not None
        assert source_metadata.cover_path is not None
        assert (
            test_settings.resolved_storage_root / resource_metadata.cover_path
        ).read_bytes() == expected_covers[book_id]
        assert (
            test_settings.resolved_storage_root / source_metadata.cover_path
        ).read_bytes() == expected_covers[book_id]
    assert tuple(db_session.scalars(select(LibraryImportTask.id))) == before_tasks


def test_operation_owner_is_enforced_for_non_manager(client, db_session) -> None:
    _login(client, db_session)
    book_ids = _seed_books(db_session)
    changed = client.post(
        "/api/library/operations/books/metadata",
        json={"ids": list(book_ids), "fields": {"author": "新作者"}},
    )
    assert changed.status_code == 200, changed.text
    operation_id = changed.json()["data"]["operation"]["id"]

    client.cookies.clear()
    _login(client, db_session, role="member")
    forbidden = client.post(f"/api/library/operations/{operation_id}/undo")
    assert forbidden.status_code == 403
    assert forbidden.json()["error"]["code"] == "OPERATION_UNDO_FORBIDDEN"


def test_manager_metadata_action_rejects_member_and_legacy_routes_stay_absent(
    client, db_session
) -> None:
    _login(client, db_session, role="member")
    book_ids = _seed_books(db_session)

    forbidden = client.post(
        "/api/library/operations/books/metadata",
        json={"ids": list(book_ids), "fields": {"author": "新作者"}},
    )
    assert forbidden.status_code == 403
    assert forbidden.json()["error"]["code"] == "SYSTEM_MANAGER_REQUIRED"

    client.cookies.clear()
    _login(client, db_session, role="admin")
    assert client.post("/api/books/bulk", json={}).status_code in {404, 405}
    assert client.post("/api/books/bulk/find-replace/preview", json={}).status_code in {
        404,
        405,
    }

    assert client.get("/api/management/overview").status_code == 404


def test_resource_delete_without_name_and_legacy_body(client, db_session) -> None:
    _login(client, db_session)
    for index, body in [(71, None), (72, {"confirmation": "old client title"})]:
        _add_book(db_session, index=index)
        db_session.commit()
        kwargs = {} if body is None else {"json": body}
        response = client.request(
            "DELETE",
            f"/api/books/bulk-book-{index}/resources/bulk-resource-{index}/source",
            **kwargs,
        )
        assert response.status_code == 200, response.text
        assert response.json()["data"]["deleted"] is True
        db_session.expire_all()
        assert db_session.get(LibraryReadableResource, f"bulk-resource-{index}") is None


def test_resource_delete_preserves_book_resource_ownership_check(
    client, db_session
) -> None:
    _login(client, db_session)
    _add_book(db_session, index=73)
    _add_book(db_session, index=74)
    db_session.commit()
    response = client.request(
        "DELETE", "/api/books/bulk-book-73/resources/bulk-resource-74/source"
    )
    assert response.status_code == 404
    db_session.expire_all()
    assert db_session.get(LibraryReadableResource, "bulk-resource-74") is not None
