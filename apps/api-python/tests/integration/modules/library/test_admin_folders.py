"""HTTP to worker coverage for the manager's own, same-library file moves."""

import sys
from dataclasses import replace
from datetime import UTC, datetime

import pytest
from sqlalchemy import select

from app.bootstrap.file_moves import build_file_move_worker
from app.bootstrap.readable_resource_pipeline import (
    build_readable_resource_pipeline,
    build_readable_resource_worker,
)
from app.contracts.source_relocation import SourceRelocation
from app.infrastructure.file_identity import file_identity
from app.models import Library, LibraryBook, LibrarySourceNode, TransferFile
from app.models.auth import UserLibraryAccess
from app.modules.download.infrastructure.transfers import relocate_published_files
from app.modules.library.domain.source_nodes import SourceNodeRelativePath
from tests.integration.modules.library.test_admin_catalog import _with_resource
from tests.integration.modules.library.test_admin_overview import BASE, _login

FOLDERS = BASE + "/folders"
KEY = "test-library"


def _source(db, root):
    library = db.get(Library, KEY)
    library.root_path = str(root)
    library.organization_mode = "FLAT"
    root.mkdir()
    filename = "a book.epub"
    path = root / filename
    path.write_bytes(b"original contents")
    _with_resource(db, 1, title="A book")
    node = db.get(LibrarySourceNode, "n1")
    node.name = node.relative_path = filename
    node.path_key = SourceNodeRelativePath(filename).path_key
    node.observed_size_bytes = path.stat().st_size
    node.observed_mtime_ns = path.stat().st_mtime_ns
    db.commit()
    return path


def _preview(client, destination="history/new name.epub"):
    return client.post(
        FOLDERS + "/preview",
        json={"nodeId": "n1", "libraryId": KEY, "destination": destination},
    )


def _submit(client, plan_id):
    result = client.post(FOLDERS + "/moves", json={"planId": plan_id, "libraryId": KEY})
    assert result.status_code == 202, result.text
    return result.json()["data"]["operationId"]


def test_browse_and_preview_scope(client, db_session, tmp_path):
    assert client.get(FOLDERS, params={"libraryId": KEY}).status_code == 401
    user = _login(client, db_session)
    source = _source(db_session, tmp_path / "library")
    assert _preview(client).status_code == 403
    user.can_manage_system = True
    db_session.commit()
    assert client.get(FOLDERS, params={"libraryId": KEY}).status_code == 404
    assert _preview(client).status_code == 404
    db_session.add(UserLibraryAccess(user_id=user.id, library_id=KEY))
    db_session.commit()
    result = client.get(FOLDERS, params={"libraryId": KEY}).json()["data"]
    assert result["items"] == [
        {
            "id": "n1",
            "name": source.name,
            "physicalKind": "REGULAR_FILE",
            "observedSizeBytes": source.stat().st_size,
        }
    ]
    assert result["total"] == 1 and not result["path"]
    assert (
        client.get(FOLDERS, params={"libraryId": KEY, "parentId": "n1"}).status_code
        == 404
    )
    assert client.get(
        FOLDERS, params={"libraryId": KEY, "pageSize": 51}
    ).status_code in {400, 422}
    assert _preview(client, "../escape.epub").status_code in {400, 409}
    assert source.exists()


@pytest.mark.skipif(
    sys.platform not in {"linux", "darwin"}, reason="native file move runtime"
)
def test_preview_submit_and_worker_keep_book_identity(client, db_session, tmp_path):
    _login(client, db_session, admin=True)
    source = _source(db_session, tmp_path / "library")
    response = _preview(client)
    assert response.status_code == 200, response.text
    assert str(tmp_path) not in response.text
    preview = response.json()["data"]
    assert preview["paths"] == [
        {"source": source.name, "destination": "history/new name.epub"}
    ]
    assert (
        preview["directories"] == ["history"]
        and preview["files"] == preview["books"] == 1
    )
    assert source.exists() and not (source.parent / "history").exists()
    op = _submit(client, preview["planId"])
    assert _submit(client, preview["planId"]) == op
    assert source.exists() and not (source.parent / "history").exists()
    moves = client.get(FOLDERS + "/moves").json()["data"]["items"]
    assert len(moves) == 1 and moves[0]["status"] == "QUEUED" and moves[0]["id"] == op
    assert moves[0]["source"] == source.name
    assert build_file_move_worker(db_session).process_once()
    assert _submit(client, preview["planId"]) == op
    final = client.get(FOLDERS + "/moves", params={"operationId": op}).json()["data"][
        "items"
    ][0]
    assert final["status"] == "COMPLETED", final
    assert not source.exists()
    assert (source.parent / final["destination"]).read_bytes() == b"original contents"
    db_session.expire_all()
    assert db_session.get(LibraryBook, "b1").source_node_id == "n1"
    parent = db_session.get(LibrarySourceNode, "n1").parent_id
    result = client.get(FOLDERS, params={"libraryId": KEY, "parentId": parent}).json()[
        "data"
    ]
    assert result["path"] == "history" and result["upId"] is None
    assert result["items"][0]["name"] == "new name.epub"


@pytest.mark.skipif(
    sys.platform not in {"linux", "darwin"}, reason="native file move runtime"
)
def test_folder_preview_checks_and_cancellation(client, db_session, tmp_path):
    _login(client, db_session, admin=True)
    source = _source(db_session, tmp_path / "library")
    (source.parent / "taken.epub").write_bytes(b"other")
    (source.parent / "new").mkdir()
    for path, code in [
        ("taken.epub", "DESTINATION_EXISTS"),
        ("new/name.epub", "DESTINATION_PARENT_NOT_INDEXED"),
        ("other.txt", "EXTENSION_CHANGE"),
        (source.name, "SOURCE_DESTINATION_OVERLAP"),
    ]:
        result = _preview(client, path)
        assert result.json()["error"]["code"] == code, result.text
    preview = _preview(client).json()["data"]
    response = client.post(
        FOLDERS + "/moves",
        json={
            "planId": preview["planId"],
            "libraryId": KEY,
            "destination": "different.epub",
        },
    )
    assert response.status_code in (400, 422)
    op = _submit(client, preview["planId"])
    response = client.post(f"{FOLDERS}/moves/{op}/cancel", params={"libraryId": KEY})
    assert response.status_code == 200, response.text
    assert (
        client.get(FOLDERS + "/moves").json()["data"]["items"][0]["status"]
        == "CANCELLED"
    )
    assert not build_file_move_worker(db_session).process_once()
    assert source.exists() and not (source.parent / "history").exists()


@pytest.mark.skipif(
    sys.platform not in {"linux", "darwin"}, reason="native file move runtime"
)
def test_move_permission_rechecked_by_worker(client, db_session, tmp_path):
    user = _login(client, db_session, manager=True)
    db_session.add(UserLibraryAccess(user_id=user.id, library_id=KEY))
    source = _source(db_session, tmp_path / "library")
    plan_id = _preview(client).json()["data"]["planId"]
    _submit(client, plan_id)
    user.can_manage_system = False
    db_session.commit()
    assert build_file_move_worker(db_session).process_once()
    assert source.exists() and not (source.parent / "history").exists()
    user.can_manage_system = True
    db_session.commit()
    row = client.get(FOLDERS + "/moves").json()["data"]["items"][0]
    assert row["status"] == "FAILED" and row["errorCode"] == "AUTHORIZATION_REVOKED"


def test_folder_pagination_sorts_directories_then_file_names(client, db_session):
    _login(client, db_session, admin=True)
    for name in ("Book 10.txt", "Shelf 10", "Book 2.txt", "Shelf 2"):
        file = name.endswith(".txt")
        db_session.add(
            LibrarySourceNode(
                library_id=KEY,
                name=name,
                relative_path=name,
                physical_kind="REGULAR_FILE" if file else "DIRECTORY",
                path_key=SourceNodeRelativePath(name).path_key,
                observed_size_bytes=10 if file else None,
                observed_mtime_ns=1,
                observed_at=datetime.now(UTC),
            )
        )
    db_session.commit()
    names = []
    for page in (1, 2):
        result = client.get(
            FOLDERS, params={"libraryId": KEY, "pageSize": 2, "page": page}
        ).json()["data"]
        assert result["total"] == 4
        names.extend(row["name"] for row in result["items"])
    assert names == ["Shelf 2", "Shelf 10", "Book 2.txt", "Book 10.txt"]


@pytest.mark.skipif(
    sys.platform not in {"linux", "darwin"}, reason="native file move runtime"
)
@pytest.mark.parametrize("folder", [True, False], ids=["folder-web", "file-wifi"])
def test_transfer_tracks_the_published_file_after_move_and_path_reuse(
    client, db_session, tmp_path, test_settings, folder
):
    library = db_session.get(Library, KEY)
    root = tmp_path / "library"
    root.mkdir()
    library.root_path = str(root)
    library.organization_mode = "FLAT"
    library.min_file_size_bytes = 0
    _login(client, db_session, admin=True)
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db_session, test_settings)
    )

    def drain():
        for _ in range(24):
            if worker.process_once() == "idle":
                return
        pytest.fail("import worker did not finish")

    source = "inbox" if folder else "read.txt"
    names = ["inbox/read.txt", "inbox/story.txt"] if folder else [source]
    text = b"A short story. " * 1000
    headers = {}
    if not folder:
        grant = client.post("/api/transfers/wifi/sessions", json={"libraryId": KEY})
        headers = {
            "X-Wifi-Token": grant.json()["data"]["token"],
            "X-Wifi-Client": "mobile",
        }
        assert client.get("/api/wifi/sender", headers=headers).status_code == 200

    def upload(content):
        response = client.post(
            "/api/books/import" if folder else "/api/wifi/upload",
            data={"relativePaths": names, "targetPath": str(root)} if folder else {},
            headers=headers,
            files=[("files", (name.split("/")[-1], content)) for name in names],
        )
        assert response.status_code == 202, response.text
        drain()
        return "/api/transfers/" + response.json()["data"]["transferId"]

    tid = upload(text)
    before = client.get(tid + "/files").json()["data"]
    assert len(before) == len(names) and all(item["bookIds"] for item in before)
    nodes = client.get(FOLDERS, params={"libraryId": KEY}).json()["data"]["items"]
    node = next(row for row in nodes if row["name"] == source)
    destination = "private/fiction" if folder else "private/renamed.txt"
    preview = client.post(
        FOLDERS + "/preview",
        json={"libraryId": KEY, "nodeId": node["id"], "destination": destination},
    )
    assert preview.status_code == 200, preview.text
    _submit(client, preview.json()["data"]["planId"])
    assert build_file_move_worker(db_session).process_once()
    drain()
    assert not (root / source).exists()

    def check_result():
        detail = client.get(tid).json()["data"]
        assert detail["importStatus"] == "SUCCEEDED", detail
        assert len(detail["files"]) == len(names)
        for previous, current in zip(before, detail["files"], strict=True):
            assert (
                current["relativePath"]
                == destination + previous["relativePath"][len(source) :]
            )
            assert current["originalPath"] == previous["originalPath"]
            assert current["bookIds"] == previous["bookIds"]
            assert (root / current["relativePath"]).read_bytes() == text

    check_result()
    if not folder:
        receipt = client.get(
            "/api/wifi/sender", params={"taskId": tid.split("/")[-1]}, headers=headers
        )
        assert receipt.status_code == 200 and "private" not in receipt.text
        assert receipt.json()["data"]["files"][0]["relativePath"] == source
    replacement = upload(text + b"Replacement")
    new_books = client.get(replacement + "/files").json()["data"]
    assert all(
        new["bookIds"] and new["bookIds"] != old["bookIds"]
        for old, new in zip(before, new_books, strict=True)
    )
    check_result()
    rescanned = client.post(tid + "/rescan")
    assert rescanned.status_code == 200, rescanned.text
    drain()
    check_result()


def test_unrelated_files_do_not_redirect_a_transfer(client, db_session, tmp_path):
    library = db_session.get(Library, KEY)
    library.root_path = str(tmp_path)
    library.min_file_size_bytes = 0
    _login(client, db_session, admin=True)
    upload = client.post(
        "/api/books/import",
        data={"targetPath": str(tmp_path)},
        files={"files": ("book.txt", b"text" * 1000)},
    )
    assert upload.status_code == 202, upload.text
    tid = upload.json()["data"]["transferId"]
    identity = file_identity((tmp_path / "book.txt").stat())
    change = SourceRelocation(
        KEY,
        "book.txt",
        KEY,
        "private/book.txt",
        (),
        (),
        file_identities=(("book.txt", identity),),
    )
    for different in (
        replace(change, reimport=True),
        replace(change, destination_library_id="another-library"),
        replace(change, file_identities=()),
        replace(
            change,
            file_identities=(
                ("book.txt", replace(identity, inode=identity.inode + 1)),
            ),
        ),
    ):
        relocate_published_files(db_session, different)
        db_session.flush()
        assert (
            db_session.scalar(
                select(TransferFile.published_path).where(TransferFile.task_id == tid)
            )
            == "book.txt"
        )
