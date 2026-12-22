"""Migration uses the production trial restore without mutating the live catalog."""

from tests.integration.modules.system import test_backup_upload as backup_fixture
from tests.test_library_delete_graph import seed_delete_graph

backup_client = backup_fixture.backup_client


def test_preview_requires_system_manager(client, db_session):
    from tests.integration.modules.library.test_admin_overview import _login

    url = "/api/backups/missing/preview"
    assert client.post(url).status_code == 401
    _login(client, db_session)
    assert client.post(url).status_code == 403


def test_preview_and_restore_round_trip_reader_timestamps(backup_client):
    from sqlalchemy import select

    from app.models import LibraryReadableResource
    from tests.contract.api.test_reader_v5_progress import _payload

    client = backup_client
    with client.app.state.session_factory() as db:
        seed_delete_graph(db, "reader-migration")
        seed_delete_graph(db, "completed-book")
        resources = dict(
            db.execute(
                select(LibraryReadableResource.library_id, LibraryReadableResource.id)
            ).tuples().all()
        )

    path = f"/api/reader/v5/resources/{resources['reader-migration']}"
    status_path = f"/api/reader/v5/resources/{resources['completed-book']}/reading-status"
    payload = _payload()
    payload["capturedAtEpochMillis"] = 123
    assert client.put(status_path, json={"status": "FINISHED"}).status_code == 200
    assert client.put(path + "/progress", json=payload).status_code == 200
    bookmark = {
        "id": "saved",
        "position": payload["position"],
        "label": "Bookmarked",
        "createdAt": "2026-01-02T03:04:05.678Z",
    }
    saved = client.put(path + "/bookmarks", json={"bookmarks": [bookmark]})
    assert saved.status_code == 200, saved.text

    def snapshot():
        result = {}
        for name in ("progress", "reading-status", "bookmarks"):
            response = client.get(status_path if name == "reading-status" else f"{path}/{name}")
            assert response.status_code == 200
            result[name] = response.json()["data"]
        return result

    before = snapshot()
    backup = client.post("/api/backups").json()["data"]["backup"]
    for key in (
        "readerProgressV5",
        "readerReadingStatusV5",
        "readerBookmarksV5",
        "readerProgressMutationsV5",
    ):
        assert backup["counts"][key] == 1
    url = f"/api/backups/{backup['id']}"
    preview = client.post(url + "/preview")
    assert preview.status_code == 200, preview.text
    assert snapshot() == before
    assert client.put(path + "/reading-status", json={"status": "UNREAD"}).status_code == 200
    assert client.put(status_path, json={"status": "UNREAD"}).status_code == 200
    assert snapshot() != before
    restored = client.post(url + "/restore")
    assert restored.status_code == 200, restored.text
    login = client.post(
        "/api/auth/login", json={"account": "backup-tester", "password": "backup-password"}
    )
    assert login.status_code == 200
    assert snapshot() == before
    replay = client.put(path + "/progress", json=payload)
    assert replay.json()["data"]["acceptedRevision"] == 1
    assert snapshot() == before


def test_preview_is_read_only_and_checks_mounted_roots(backup_client, tmp_path):
    client = backup_client
    assert client.post("/api/backups/missing/preview").status_code == 404
    with client.app.state.session_factory() as db:
        seed_delete_graph(db, "preview")

    def add_root(name):
        path = tmp_path / name
        path.mkdir()
        response = client.post(
            "/api/libraries",
            json={
                "rootPath": str(path),
                "name": name,
                "organizationMode": "FLAT",
                "enabled": False,
            },
        )
        assert response.status_code in (200, 201), response.text
        return path

    available = add_root("available")
    offline = add_root("offline")
    created = client.post("/api/backups").json()["data"]["backup"]
    offline.rmdir()
    add_root("after-export")
    before = client.get("/api/libraries").json()["data"]
    response = client.post(f"/api/backups/{created['id']}/preview")
    assert response.status_code == 200, response.text
    result = response.json()["data"]
    assert result["id"] == created["id"]
    assert result["current"]["libraries"] == result["incoming"]["libraries"] + 1
    assert result["incoming"]["books"] == 1
    assert result["incoming"]["resources"] >= 1
    roots = {item["rootPath"]: item for item in result["roots"]}
    assert roots[str(available)]["readable"] is True
    assert roots[str(offline)]["readable"] is False
    assert sum(item["books"] for item in roots.values()) == 1
    assert "password" not in response.text and "backup-tester" not in response.text
    assert client.get("/api/libraries").json()["data"] == before
    assert not offline.exists()
