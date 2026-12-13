import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Event, Thread

import pytest
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.bootstrap.readable_resource_pipeline import (
    build_readable_resource_pipeline,
    build_readable_resource_worker,
)
from app.bootstrap.sources import Catalog
from app.models import Library, LibraryImportTask, SourceSearchRecord
from app.modules.sources.public import (
    SourceConfig,
    SourceCursor,
    SourcePage,
    SourceResource,
)
from app.services.download_executor import recover_transfers
from app.services.download_queue import process_next_download_task
from tests.contract.api.test_book_resource_detail_queries import _login

DATA = b"Hello world. " * 10000


@pytest.fixture
def books(client, db_session, tmp_path):
    root = tmp_path / "library"
    root.mkdir()
    lib = db_session.get(Library, "test-library")
    lib.root_path = str(root)
    lib.min_file_size_bytes = 0
    _login(client, db_session)
    return root


@pytest.fixture
def server():
    gate = Event()
    seen = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            seen.append(
                (self.path, self.headers.get("Range"), self.headers.get("If-Range"))
            )
            if self.path == "/redirect":
                self.send_response(302)
                self.send_header("Location", "/unknown.txt")
                self.end_headers()
                return
            offset = int(self.headers.get("Range", "bytes=0-")[6:-1])
            changed = self.path == "/changed.txt" and offset
            if changed:
                offset = 0
            self.send_response(206 if offset else 200)
            self.send_header("ETag", '"new"' if changed else '"book"')
            if offset:
                self.send_header(
                    "Content-Range", f"bytes {offset}-{len(DATA) - 1}/{len(DATA)}"
                )
            if self.path != "/unknown.txt":
                self.send_header("Content-Length", str(len(DATA) - offset))
            self.end_headers()
            if (
                self.path in ("/slow.txt", "/changed.txt", "/broken.txt")
                and not offset
                and not changed
            ):
                self.wfile.write(DATA[:8192])
                self.wfile.flush()
                if self.path == "/broken.txt":
                    return
                gate.wait(8)
                offset = 8192
            # A real client cancellation closes the socket before the second write.
            try:
                self.wfile.write(DATA[offset:])
            except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                if self.path not in ("/slow.txt", "/changed.txt"):
                    raise

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as http:
        thread = Thread(target=http.serve_forever)
        thread.start()
        try:
            yield f"http://127.0.0.1:{http.server_port}", gate, seen
        finally:
            gate.set()
            http.shutdown()
            thread.join()


def submit(client, url):
    response = client.post(
        "/api/transfers/http",
        json={
            "libraryId": "test-library",
            "targetDirectory": "inbox",
            "url": url,
            "requestId": url,
        },
    )
    assert response.status_code == 201, response.text
    return "/api/transfers/" + response.json()["data"]["id"]


def test_upload_and_http(client, books, server, db_session, test_settings):
    url = server[0] + "/redirect"
    tid = submit(client, url)
    assert submit(client, url) == tid
    assert process_next_download_task(db_session, test_settings)
    item = client.get(tid).json()["data"]
    assert item["transferStatus"] == "PUBLISHED", item
    assert (books / "inbox" / "unknown.txt").read_bytes() == DATA
    scan = db_session.get(LibraryImportTask, item["files"][0]["scanTaskId"])
    assert "inbox" in scan.scan_scopes
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db_session, test_settings)
    )
    assert worker.process_once() == "scan"
    assert worker.process_once() == "book"
    result = client.get(tid + "/files").json()["data"][0]
    assert result["bookIds"] and result["importStatus"] == "SUCCEEDED", result
    from app.models import LibraryReadableResource, LibraryResourceAsset

    book_id = result["bookIds"][0]
    assert client.get(f"/api/books/{book_id}").status_code == 200
    asset_id = db_session.scalar(
        select(LibraryResourceAsset.id)
        .join(
            LibraryReadableResource,
            LibraryReadableResource.id == LibraryResourceAsset.resource_id,
        )
        .where(LibraryReadableResource.book_id == book_id)
    )
    assert client.get(f"/api/assets/{asset_id}").content == DATA
    retry = client.post(tid + "/rescan").json()["data"]
    assert retry["files"][0]["scanTaskId"] != item["files"][0]["scanTaskId"]
    response = client.post(
        "/api/books/import",
        data={"targetPath": str(books / "inbox")},
        files=[("files", ("one.txt", DATA)), ("files", ("one.txt", DATA))],
    )
    assert response.status_code < 300, response.text
    tasks = client.get("/api/transfers").json()["data"]["items"]
    web = next(t for t in tasks if t["origin"] == "WEB")
    files = client.get("/api/transfers/" + web["id"] + "/files").json()["data"]
    assert len(files) == 2 and {f["scanTaskId"] for f in files} == {
        response.json()["data"]["taskId"]
    }
    assert (books / "inbox" / "one-1.txt").exists()
    for _ in range(12):
        if worker.process_once() == "idle":
            break
    imported = client.get("/api/transfers/" + web["id"] + "/files").json()["data"]
    assert all(r["importStatus"] == "SUCCEEDED" and r["bookIds"] for r in imported)


@pytest.mark.parametrize(
    "name,action",
    [("slow", "pause"), ("slow", "cancel"), ("changed", "pause"), ("broken", "retry")],
)
def test_control(client, books, server, db_session, test_settings, name, action):
    url, gate, seen = server
    tid = submit(client, url + "/" + name + ".txt")
    engine = db_session.get_bind()

    def run():
        with Session(engine) as db:
            process_next_download_task(db, test_settings)

    thread = Thread(target=run)
    thread.start()
    for _ in range(100):
        item = client.get(tid).json()["data"]
        if (
            item["transferredBytes"]
            and (
                test_settings.resolved_storage_root
                / "transfers"
                / "downloads"
                / (item["id"] + ".part")
            )
            .stat()
            .st_size
            == 8192
        ):
            break
        time.sleep(0.03)
    assert not (books / "inbox").exists()
    assert 0 < item["transferredBytes"] <= 8192, item
    if action == "retry":
        thread.join(3)
    assert client.post(tid + "/" + action).status_code == 200
    thread.join(3)
    assert not thread.is_alive()
    gate.set()
    if action == "cancel":
        assert client.get(tid).json()["data"]["transferStatus"] == "CANCELLED"
        return
    if action == "pause":
        assert client.post(tid + "/resume").status_code == 200
    run()
    assert seen[-1][1:] == ("bytes=8192-", '"book"')
    assert (books / "inbox" / (name + ".txt")).read_bytes() == DATA


def test_catalog(books, client, db_session):
    db_session.close()
    repo = Catalog(db_session)
    for protocol in ("rss", "opds", "http_json_api", "webdav"):
        options = (
            {
                "method": "GET",
                "items_path": "books",
                "title_path": "title",
                "id_path": "id",
                "download_path": "url",
            }
            if protocol == "http_json_api"
            else {}
        )
        config = SourceConfig.model_validate(
            {
                "id": protocol,
                "name": protocol,
                "settings": dict(
                    protocol=protocol, url="http://example.org", **options
                ),
            }
        )
        repo.save(config)
        assert repo.load(protocol) == config
        page = SourcePage(
            resources=(SourceResource(external_id="1", title="Book", version="a"),),
            cursor=SourceCursor(page="2"),
        )
        rid = repo.observe(config, page.resources[0])
        assert (
            repo.observe(config, page.resources[0].model_copy(update={"version": "b"}))
            == rid
        )
        with db_session.begin():
            assert (
                db_session.scalar(
                    select(SourceSearchRecord.remote_version).where(
                        SourceSearchRecord.id == rid
                    )
                )
                == "b"
            )
    assert len(client.get("/api/sources").json()["data"]) == 4
    assert not any(
        p["available"] for p in client.get("/api/sources/capabilities").json()["data"]
    )


def test_restart_and_handoff_failure(
    client, books, db_session, server, test_settings, monkeypatch
):
    from app.models import DownloadTask, TransferImportLink
    from app.modules.download.infrastructure import transfers

    tid = submit(client, server[0] + "/normal.txt")
    task_id = tid.split("/")[-1]
    task = db_session.get(DownloadTask, task_id)
    task.status = "downloading"
    task.resume_data = {"validator": '"book"'}
    db_session.commit()
    part = (
        test_settings.resolved_storage_root
        / "transfers"
        / "downloads"
        / (task_id + ".part")
    )
    part.parent.mkdir(parents=True, exist_ok=True)
    part.write_bytes(DATA[:500])
    recover_transfers(db_session, test_settings)
    original = transfers.continue_library_import

    def fail_link(*args, **kwargs):
        def reject(scan):
            raise RuntimeError("registration failed")

        kwargs["on_registered"] = reject
        return original(*args, **kwargs)

    with monkeypatch.context() as context:
        context.setattr(transfers, "continue_library_import", fail_link)
        assert process_next_download_task(db_session, test_settings)
    assert server[2][-1][1] == "bytes=500-"
    assert db_session.scalar(select(LibraryImportTask.id)) is None
    assert client.get(tid).json()["data"]["errorCode"] == "SCAN_REGISTRATION_FAILED"
    assert client.post(tid + "/rescan").json()["data"]["files"][0]["scanTaskId"]
    assert db_session.scalar(select(TransferImportLink.id))
    assert len(server[2]) == 1
    assert (books / "inbox" / "normal.txt").read_bytes() == DATA


def test_partial_upload(client, books, db_session, monkeypatch):
    from app.modules.imports.application import import_file_size

    monkeypatch.setattr(import_file_size, "reader_safety_budget", lambda _: 4)
    result = client.post(
        "/api/books/import",
        data={"targetPath": str(books)},
        files=[("files", ("one.txt", b"yes")), ("files", ("two.txt", b"12345"))],
    )
    assert result.status_code == 413
    row = client.get("/api/transfers").json()["data"]["items"][0]
    results = client.get("/api/transfers/" + row["id"] + "/files").json()["data"]
    assert {r["relativePath"] for r in results if r["scanTaskId"]} == {"one.txt"}
    assert not (books / "two.txt").exists()


@pytest.mark.parametrize(
    ("suffix", "worker_state", "expected"),
    [("epub", "book", "SUCCEEDED"), ("cbz", "failed", "FAILED")],
)
def test_legacy_and_bad_resource(
    client, books, server, db_session, test_settings, suffix, worker_state, expected
):
    # EPUB metadata inspection is best effort under ADR 0029. An invalid comic archive is a hard parse failure.
    response = client.post(
        "/api/download-tasks",
        json={
            "type": "http",
            "targetPath": str(books),
            "displayName": "broken.epub",
            "remoteRef": {"downloadUrl": server[0] + "/invalid." + suffix},
        },
    )
    assert response.status_code == 201, response.text
    tid = response.json()["data"]["task"]["id"]
    assert process_next_download_task(db_session, test_settings)
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db_session, test_settings)
    )
    assert worker.process_once() == "scan"
    assert worker.process_once() == worker_state
    result = client.get("/api/transfers/" + tid).json()["data"]
    assert result["transferStatus"] == "PUBLISHED"
    assert result["files"][0]["importStatus"] == expected
    assert (books / ("invalid." + suffix)).exists()


def test_transfer_upgrade_and_backup(tmp_path, test_settings):
    from alembic import command
    from sqlalchemy import MetaData, Table

    from app.db.runner import alembic_config_for_engine, apply_schema
    from app.db.sqlite import create_sqlite_engine
    from app.models import DownloadTask, TransferFile
    from app.modules.backup.infrastructure.archive import create_backup, restore_backup

    test_settings.database_path.parent.mkdir(parents=True, exist_ok=True)
    engine = create_sqlite_engine(test_settings.database_path)
    try:
        config = alembic_config_for_engine(engine)
        with engine.connect() as conn:
            config.attributes["connection"] = conn
            command.upgrade(config, "0063_login_account")
        with engine.begin() as conn:
            legacy = Table("DownloadTask", MetaData(), autoload_with=conn)
            conn.execute(
                legacy.insert().values(
                    id="old",
                    type="http",
                    displayName="old",
                    status="failed",
                    filePath="old.pdf",
                    createdAt=1700000000000,
                    updatedAt=1700000000000,
                )
            )
        apply_schema(engine, test_settings)
        with Session(engine) as db:
            old = db.get(DownloadTask, "old")
            assert (old.status, old.file_path, old.origin, old.library_id) == (
                "failed",
                "old.pdf",
                "LEGACY",
                None,
            )
            db.add(
                TransferFile(
                    id="file",
                    task_id="old",
                    relative_path="old.pdf",
                    status="FAILED",
                    publication_proof={"size": 1},
                )
            )
            db.commit()
            backup = create_backup(db, test_settings)
            db.delete(old)
            db.commit()
            restore_backup(db, test_settings, backup.id)
            assert db.get(TransferFile, "file").publication_proof == {"size": 1}
        with engine.connect() as conn:
            config.attributes["connection"] = conn
            command.downgrade(config, "0063_login_account")
        apply_schema(engine, test_settings)
        with Session(engine) as db:
            assert db.get(DownloadTask, "old").file_path == "old.pdf"
    finally:
        engine.dispose()


def test_no_replay_after_publication(
    client, books, db_session, server, test_settings, monkeypatch
):
    from app.modules.download.infrastructure.transfers import Transfers

    class LostPower(BaseException):
        pass

    def stop(*args, **kwargs):
        raise LostPower()

    tid = submit(client, server[0] + "/saved.txt")
    with monkeypatch.context() as patch:
        patch.setattr(Transfers, "register", stop)
        with pytest.raises(LostPower):
            process_next_download_task(db_session, test_settings)
    recover_transfers(db_session, test_settings)
    scan = client.get(tid).json()["data"]["files"][0]["scanTaskId"]
    assert scan
    recover_transfers(db_session, test_settings)
    assert client.get(tid).json()["data"]["files"][0]["scanTaskId"] == scan
    assert len(server[2]) == 1
    assert [p.name for p in (books / "inbox").iterdir()] == ["saved.txt"]


def test_scope_and_idempotency(client, books, db_session, server):
    url = server[0] + "/one.txt"
    tid = submit(client, url)
    other = client.post(
        "/api/transfers/http",
        json={
            "libraryId": "test-library",
            "url": url,
            "targetDirectory": "elsewhere",
            "requestId": url,
        },
    )
    assert other.status_code == 400
    assert (
        client.post(
            "/api/transfers/http",
            json={
                "libraryId": "test-library",
                "url": url,
                "targetDirectory": "../escape",
            },
        ).status_code
        == 400
    )
    _login(client, db_session, account="other@example.com", role="member")
    assert client.get(tid).status_code == 404
    assert client.post(tid + "/cancel").status_code == 404
    assert (
        client.post(
            "/api/transfers/http", json={"libraryId": "test-library", "url": url}
        ).status_code
        == 404
    )


def test_source_to_http_and_metadata_isolation(
    books, client, db_session, server, test_settings
):
    from app.bootstrap.download import Transfers
    from app.models import Source
    from app.modules.download.public import TransferTarget
    from app.modules.sources.public import Acquisition, SourceCapabilities, acquire

    db_session.add(
        Source(id="metadata", name="metadata", kind="metadata", provider_type="fixture")
    )
    db_session.commit()
    catalog = Catalog(db_session)
    config = SourceConfig.model_validate(
        {
            "id": "feed",
            "name": "Feed",
            "settings": {"protocol": "rss", "url": server[0]},
        }
    )
    with pytest.raises(ValueError, match="SOURCE_KIND_CONFLICT"):
        catalog.save(config.model_copy(update={"id": "metadata"}))
    catalog.save(config)
    assert [r["id"] for r in client.get("/api/sources").json()["data"]] == ["feed"]

    class Provider:
        capabilities = SourceCapabilities(protocol="rss", available=True, download=True)

        def resolve(self, config, resource):
            return resource.links[0]

    resource = SourceResource(
        external_id="guid",
        title="Title",
        links=(Acquisition(url=server[0] + "/feed.txt"),),
    )
    db_session.close()
    tid = acquire(
        catalog,
        Transfers(db_session),
        Provider(),
        "user-detail",
        "feed",
        resource,
        TransferTarget("test-library"),
        "feed-1",
    )
    assert process_next_download_task(db_session, test_settings)
    detail = client.get("/api/transfers/" + tid).json()["data"]
    assert detail["origin"] == "SOURCE" and detail["files"][0]["scanTaskId"]
    assert (books / "feed.txt").read_bytes() == DATA


def test_wifi_folder_guest_end(client, books, db_session, test_settings):
    (books / "inbox").mkdir()
    sessions = "/api/transfers/wifi/sessions"
    target = {"libraryId": "test-library", "targetDirectory": "inbox"}
    created = client.post(sessions, json=target)
    assert created.status_code == 201, created.text
    link = created.json()["data"]
    url = sessions + "/" + link["id"]
    headers = {"X-Wifi-Token": link["token"], "X-Wifi-Client": "phone"}
    cookies = dict(client.cookies)
    client.cookies.clear()
    assert client.get(url).status_code == 401
    assert client.get("/api/wifi/sender").status_code == 404
    sender = client.get("/api/wifi/sender", headers=headers)
    assert sender.status_code == 200, sender.text
    assert sender.json()["data"]["targetDirectory"] == "inbox"
    upload = "/api/wifi/upload"
    for path in ("../test.txt", "/test.txt", "C:/test.txt", "a/../b/test.txt"):
        response = client.post(
            upload,
            headers=headers,
            data={"relativePaths": path},
            files={"files": ("test.txt", DATA)},
        )
        assert response.status_code == 400, response.text
    response = client.post(
        upload,
        headers=headers,
        data={
            "relativePaths": ["小说/上/test.txt", "小说/下/test.txt"],
            "targetPath": str(books),
        },
        files=[("files", ("test.txt", DATA)), ("files", ("test.txt", DATA + b"2"))],
    )
    assert response.status_code == 202, response.text
    tid = response.json()["data"]["transferId"]
    assert (books / "inbox/小说/上/test.txt").read_bytes() == DATA
    assert (books / "inbox/小说/下/test.txt").read_bytes() == DATA + b"2"
    assert (
        client.get(
            "/api/wifi/sender", headers={**headers, "X-Wifi-Client": "other"}
        ).json()["data"]["items"]
        == []
    )
    assert client.get("/api/transfers/" + tid).status_code == 401
    client.cookies.update(cookies)
    assert client.get(url).json()["data"]["connected"]
    assert client.delete(url).status_code == 200
    client.cookies.clear()
    assert (
        client.post(
            upload, headers=headers, files={"files": ("later.txt", DATA)}
        ).status_code
        == 404
    )
    assert not (books / "inbox/later.txt").exists()
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db_session, test_settings)
    )
    for _ in range(16):
        if worker.process_once() == "idle":
            break
    result = client.get(
        "/api/wifi/sender", params={"taskId": tid}, headers=headers
    ).json()["data"]
    assert result["ended"]
    assert result["items"][0]["origin"] == "WIFI"
    assert result["items"][0]["importStatus"] == "SUCCEEDED", result
    assert all(f["bookIds"] for f in result["files"])


@pytest.mark.parametrize(("extension", "count"), [("png", 196), ("wav", 36)])
def test_web_folder_and_rotation(
    client, books, db_session, test_settings, extension, count
):
    import wave
    from io import BytesIO

    from tests.contract.api.test_book_resource_detail_queries import _png_cover

    if extension == "png":
        sample = _png_cover()
    else:
        stream = BytesIO()
        with wave.open(stream, "wb") as output:
            output.setnchannels(1)
            output.setsampwidth(2)
            output.setframerate(8000)
            output.writeframes(bytes(1600))
        sample = stream.getvalue()
    sessions = "/api/transfers/wifi/sessions"
    target = {"libraryId": "test-library"}
    first = client.post(sessions, json=target).json()["data"]
    headers = {"X-Wifi-Token": first["token"], "X-Wifi-Client": "phone"}
    renewed = client.post(sessions, json={**target, "replaceId": first["id"]})
    assert renewed.status_code == 201
    assert [item["id"] for item in client.get(sessions).json()["data"]] == [
        renewed.json()["data"]["id"]
    ]
    assert client.get("/api/wifi/sender", headers=headers).status_code == 404
    names = [f"{n:03}.{extension}" for n in range(count)]
    response = client.post(
        "/api/books/import",
        data={
            "targetPath": str(books),
            "relativePaths": ["合集/" + name for name in names],
        },
        files=[("files", (name, sample)) for name in names],
    )
    assert response.status_code == 202, response.text
    assert (books / "合集" / names[-1]).read_bytes() == sample
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db_session, test_settings)
    )
    for _ in range(32):
        if worker.process_once() == "idle":
            break
    task = client.get("/api/transfers/" + response.json()["data"]["transferId"]).json()[
        "data"
    ]
    assert task["importStatus"] == "SUCCEEDED", task["files"][0]
    assert len(task["files"]) == count
    assert len({book for f in task["files"] for book in f["bookIds"]}) == 1


def test_wifi_partial_receipt_and_recovery(client, books, monkeypatch):
    from app.modules.imports.application import import_file_size
    from app.modules.imports.presentation import writes

    link = client.post(
        "/api/transfers/wifi/sessions", json={"libraryId": "test-library"}
    ).json()["data"]
    headers = {"X-Wifi-Token": link["token"], "X-Wifi-Client": "guest"}
    with monkeypatch.context() as patch:
        patch.setattr(import_file_size, "reader_safety_budget", lambda _: 4)
        result = client.post(
            "/api/wifi/upload",
            headers=headers,
            files=[("files", ("a.txt", b"aaa")), ("files", ("b.txt", b"12345"))],
        )
    assert result.status_code == 413, result.text
    failed = result.json()["error"]["details"]
    assert failed["files"] == ["b.txt"]
    detail = client.get("/api/transfers/" + failed["transferId"]).json()["data"]
    assert sum(1 for f in detail["files"] if f["scanTaskId"]) == 1
    assert (books / "a.txt").exists() and not (books / "b.txt").exists()

    def scan_error(*args, **kwargs):
        raise RuntimeError("scan unavailable")

    with monkeypatch.context() as patch:
        patch.setattr(writes, "continue_library_import", scan_error)
        result = client.post(
            "/api/books/import",
            data={"targetPath": str(books)},
            files={"file": ("b.txt", DATA)},
        )
    assert result.status_code == 202, result.text
    transfer = "/api/transfers/" + result.json()["data"]["transferId"]
    assert (
        client.get(transfer).json()["data"]["errorCode"] == "SCAN_REGISTRATION_FAILED"
    )
    assert client.post(transfer + "/rescan").json()["data"]["files"][0]["scanTaskId"]
    assert not (books / "b-1.txt").exists()
