"""Contract exercised by both native clients, including the production change triggers."""

from alembic import command
from sqlalchemy import select

from app.db.runner import alembic_config_for_engine, apply_schema
from app.models import LibraryBook, LibraryBookMetadata, MobileCatalogChange
from app.models.settings import SystemSetting
from app.modules.library.infrastructure import mobile_catalog
from app.modules.mobile.public import SERVER_IDENTITY_SETTING_KEY
from tests.conftest import recreate_application_schema
from tests.contract.api.test_library_smart_filters import _book
from tests.contract.api.test_mobile_compatibility import _store_server_identity
from tests.contract.api.test_reader_v5_progress import (
    _payload,
    _progress_url,
    _seed_reader_resource,
)


def _page(client, page=None, **params):
    if page:
        params.update(after=page["cursor"], scope=page["scope"])
        if page["cursor"] < page["until"]:
            params["until"] = page["until"]
    response = client.get("/api/mobile/catalog", params=params)
    assert response.status_code == 200, response.text
    assert "no-store" in response.headers["cache-control"]
    return response.json()["data"]


def _prepare(client, db):
    recreate_application_schema(db.get_bind())
    if not db.get(SystemSetting, SERVER_IDENTITY_SETTING_KEY):
        _store_server_identity(db, "server_catalog_fixture")
    return _seed_reader_resource(client, db)


def test_delta_visibility_and_private_progress(client, db_session):
    db = db_session
    assert client.get("/api/mobile/catalog").status_code == 401
    user, resource = _prepare(client, db)
    first = _page(client)
    assert first["cursor"] == first["until"]
    assert first["userId"] == user.id
    assert [row["id"] for row in first["books"]] == [resource.book_id]
    assert first["resources"][0]["id"] == resource.id
    assert first["resources"][0]["sizeBytes"] == 1
    nodes = {item["id"]: item for item in first["nodes"]}
    assert nodes[first["books"][0]["sourceNodeId"]]["parentId"] is None
    assert resource.source_node_id in nodes
    assert "path" not in first["resources"][0]
    assert not _page(client, first)["resources"]

    saved = client.put(_progress_url(), json=_payload())
    assert saved.status_code == 200, saved.text
    progress = _page(client, first)
    assert progress["reading"][0]["revision"] == 1
    assert progress["reading"][0]["progress"] == 99
    assert not progress["resources"] and not progress["books"] and not progress["nodes"]
    book = db.get(LibraryBook, resource.book_id)
    book.visibility_state = "HIDDEN"
    db.commit()
    hidden = _page(client, progress)
    assert hidden["removedBooks"] == [first["books"][0]["key"]]
    assert hidden["removedResources"] == [first["resources"][0]["key"]]
    assert resource.id not in str(hidden) and resource.book_id not in str(hidden)
    book.visibility_state = "VISIBLE"
    db.commit()
    restored = _page(client, hidden)
    assert restored["resources"] == first["resources"]
    assert restored["reading"] == progress["reading"]
    db.delete(resource)
    db.commit()
    assert _page(client, restored)["removedResources"] == hidden["removedResources"]


def test_resumes_fixed_window_and_reconciles_later_changes(
    client, db_session, monkeypatch
):
    db = db_session
    _prepare(client, db)
    monkeypatch.setattr(mobile_catalog, "_PAGE_SIZE", 2)
    _book(db, book_id="other", title="Original", author=None)
    db.commit()
    page = _page(client)
    assert page["cursor"] < page["until"]
    before = page["until"]
    metadata = db.get(LibraryBookMetadata, "other")
    for title in ["First edit", "Last edit"]:
        metadata.title = title
        db.commit()
    while page["cursor"] < page["until"]:
        page = _page(client, page)
        assert page["until"] == before
    delta = _page(client, page)
    assert [book["title"] for book in delta["books"]] == ["Last edit"]
    assert not _page(client, delta)["books"]
    assert _page(client, after=delta["cursor"], scope="stale")["reset"]
    assert _page(client, after=delta["cursor"] + 100, scope=delta["scope"])["reset"]


def test_existing_database_gets_bootstrap_index(client, db_session):
    db = db_session
    _user, resource = _prepare(client, db)
    engine = db.get_bind()
    db.close()
    command.downgrade(alembic_config_for_engine(engine), "0070_external_entries")
    apply_schema(engine)
    assert db.scalar(
        select(MobileCatalogChange.sequence).where(
            MobileCatalogChange.kind == "resource",
            MobileCatalogChange.entity_id == resource.id,
        )
    )
    assert _page(client)["resources"][0]["id"] == resource.id


def test_shelf_snapshot_preserves_smart_rules_and_collections(
    client, db_session, monkeypatch
):
    from app.modules.shelf.presentation import http

    assert client.get("/api/mobile/shelves").status_code == 401
    actor, resource = _prepare(client, db_session)
    initial = _page(client)

    def create(**fields):
        response = client.post("/api/shelves", json=fields)
        assert response.status_code == 201, response.text
        return response.json()["data"]["shelf"]["id"]

    ordinary = create(kind="STATIC", name="Trip", bookIds=[resource.book_id])
    second = create(kind="STATIC", name="Night", bookIds=[resource.book_id])
    group = create(kind="COLLECTION", name="Travel", memberShelfIds=[ordinary, second])
    smart = create(kind="SMART", name="Unread", rules={"statuses": ["UNREAD"]})
    other = create(
        kind="SMART", name="Included", rules={"includedBookIds": [resource.book_id]}
    )
    updated = _page(client, initial)
    assert updated["shelvesChanged"]
    monkeypatch.setattr(http, "_MOBILE_MEMBER_PAGE", 1)
    results = {}
    params = {}
    while True:
        response = client.get("/api/mobile/shelves", params=params)
        assert response.status_code == 200, response.text
        page = response.json()["data"]
        assert page["userId"] == actor.id
        if not params:
            headers = {item["id"]: item for item in page["shelves"]}
            assert headers[ordinary]["collectionIds"] == [group]
            assert "rules" not in headers[smart]
        else:
            assert page["shelves"] is None
        for key, ids in page["members"].items():
            results.setdefault(key, []).extend(ids)
        if page["nextBatch"] is None:
            break
        params = {"batch": page["nextBatch"], "offset": page["nextOffset"]}
    assert results == {
        key: [resource.book_id] for key in [ordinary, second, smart, other]
    }
    assert not _page(client, updated)["shelvesChanged"]
