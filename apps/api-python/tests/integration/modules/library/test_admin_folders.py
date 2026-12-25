"""History, cancellation and worker handling of existing manager moves."""

import sys
from dataclasses import replace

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


def _queued_move(db, user, node_id="n1", destination="history/new name.epub"):
    from uuid import uuid4

    from app.bootstrap.library import file_move_planner
    from app.core.authorization import authorization_context
    from app.core.time import now_timestamp_ms
    from app.modules.library.application.admin_folders import MANAGER_MOVES
    from app.modules.library.application.file_move_plans import MoveActor
    from app.modules.library.domain.file_moves import MoveRequest
    from app.modules.library.infrastructure.file_move_operations import (
        SqlAlchemyFileMoveOperations,
    )

    context = authorization_context(db, user)
    actor = MoveActor(
        context.user_id, MANAGER_MOVES, frozenset({KEY}), False, context.authz_version
    )
    plan = file_move_planner(db).execute(
        actor, (MoveRequest(node_id, KEY, destination),)
    )
    operations = SqlAlchemyFileMoveOperations(db)
    operations.save_plan(plan)
    operation_id = operations.enqueue(plan, uuid4().hex, plan.id, now_timestamp_ms())
    db.commit()
    return operation_id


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


@pytest.mark.skipif(
    sys.platform not in {"linux", "darwin"}, reason="native file move runtime"
)
def test_queued_move_and_worker_keep_book_identity(client, db_session, tmp_path):
    user = _login(client, db_session, admin=True)
    source = _source(db_session, tmp_path / "library")
    op = _queued_move(db_session, user)
    assert source.exists() and not (source.parent / "history").exists()
    moves = client.get(FOLDERS + "/moves").json()["data"]["items"]
    assert len(moves) == 1 and moves[0]["status"] == "QUEUED" and moves[0]["id"] == op
    assert moves[0]["source"] == source.name
    assert build_file_move_worker(db_session).process_once()
    final = client.get(FOLDERS + "/moves", params={"operationId": op}).json()["data"][
        "items"
    ][0]
    assert final["status"] == "COMPLETED", final
    assert not source.exists()
    assert (source.parent / final["destination"]).read_bytes() == b"original contents"
    db_session.expire_all()
    assert db_session.get(LibraryBook, "b1").source_node_id == "n1"


@pytest.mark.skipif(
    sys.platform not in {"linux", "darwin"}, reason="native file move runtime"
)
def test_queued_move_cancellation(client, db_session, tmp_path):
    user = _login(client, db_session, admin=True)
    source = _source(db_session, tmp_path / "library")
    op = _queued_move(db_session, user)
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
    _queued_move(db_session, user)
    user.can_manage_system = False
    db_session.commit()
    assert build_file_move_worker(db_session).process_once()
    assert source.exists() and not (source.parent / "history").exists()
    user.can_manage_system = True
    db_session.commit()
    row = client.get(FOLDERS + "/moves").json()["data"]["items"][0]
    assert row["status"] == "FAILED" and row["errorCode"] == "AUTHORIZATION_REVOKED"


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
    user = _login(client, db_session, admin=True)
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
    destination = "private/fiction" if folder else "private/renamed.txt"
    node_id = db_session.scalars(
        select(LibrarySourceNode.id).where(
            LibrarySourceNode.library_id == KEY,
            LibrarySourceNode.relative_path == source,
        )
    ).one()
    _queued_move(db_session, user, node_id, destination)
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
