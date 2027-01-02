"""Upgrade permits new requests while retaining historical import task rows."""

from __future__ import annotations

import json
from datetime import UTC, datetime
from pathlib import Path

from alembic import command
from sqlalchemy import MetaData, Table, insert, inspect, select
from sqlalchemy.orm import Session

from app.db.runner import alembic_config_for_engine
from app.db.sqlite import create_sqlite_engine
from app.models import LibraryBook, LibrarySourceNode
from app.modules.imports.application.readable_resource.book_work import BookWork
from app.modules.imports.domain.scan_policy import MissingEntryPolicy
from app.modules.imports.infrastructure.readable_resource.task_queue import (
    SqlAlchemyLibraryImportTaskQueue,
)
from app.modules.imports.infrastructure.readable_resource_import_schema import (
    LibraryImportTask,
)
from app.modules.library.public import SourceNodeRelativePath
from tests.historical_library import insert_historical_library


def test_upgrade_removes_single_book_and_queued_scan_keys(tmp_path: Path) -> None:
    engine = create_sqlite_engine(tmp_path / "upgrade.sqlite3")
    config = alembic_config_for_engine(engine)
    now = datetime(2026, 9, 24, tzinfo=UTC)
    try:
        command.upgrade(config, "0035_directory_member_cursor")
        with Session(engine) as db:
            insert_historical_library(db, root_path=tmp_path)
            db.add(
                LibrarySourceNode(
                    id="node",
                    library_id="library",
                    relative_path="book.epub",
                    path_key=SourceNodeRelativePath("book.epub").path_key,
                    name="book.epub",
                    physical_kind="REGULAR_FILE",
                    observed_size_bytes=1,
                    observed_mtime_ns=1,
                    observed_at=now,
                )
            )
            db.flush()
            db.add(LibraryBook(id="book", library_id="library", source_node_id="node"))
            db.commit()
            historical = Table("LibraryImportTask", MetaData(), autoload_with=engine)
            db.execute(
                insert(historical).values(
                    {
                        "id": "first",
                        "kind": "IMPORT_BOOK",
                        "libraryId": "library",
                        "bookId": "book",
                        "sourceNodeId": "node",
                        "state": "QUEUED",
                        "phase": "IDENTIFY",
                        "bookWork": json.dumps(
                            {
                                "active": {
                                    "scanScopes": [],
                                    "resourceIds": [],
                                    "identify": True,
                                    "reasons": [],
                                },
                                "pending": {
                                    "scanScopes": [],
                                    "resourceIds": [],
                                    "identify": False,
                                    "reasons": [],
                                },
                            }
                        ),
                        "missingEntryPolicy": "PRESERVE",
                        "createdAt": int(now.timestamp() * 1000),
                    }
                )
            )
            db.execute(
                insert(historical).values(
                    {
                        "id": "scan",
                        "kind": "SCAN_LIBRARY",
                        "libraryId": "library",
                        "state": "QUEUED",
                        "missingEntryPolicy": "PRESERVE",
                        "createdAt": int(now.timestamp() * 1000),
                    }
                )
            )
            db.commit()
        command.upgrade(config, "0037_single_import_execution")
        indexes = {
            item["name"] for item in inspect(engine).get_indexes("LibraryImportTask")
        }
        assert "LibraryImportTask_book_key" not in indexes
        assert "LibraryImportTask_scan_queued_key" not in indexes
        assert "LibraryImportTask_scan_running_key" not in indexes
        with engine.connect() as connection:
            assert (
                connection.scalar(
                    select(historical.c.id).where(historical.c.id == "scan")
                )
                == "scan"
            )
        command.upgrade(config, "head")
        with Session(engine) as db:
            queue = SqlAlchemyLibraryImportTaskQueue(db)
            second = queue.request_book_work(
                book_id="book",
                work=BookWork(identify=True),
                requested_at=now,
            )
            another_scan, _ = queue.request_library_scan(
                "library",
                missing_entry_policy=MissingEntryPolicy.PRESERVE,
            )
            db.commit()
            assert second.id != "first" and another_scan.id != "scan"
            assert queue.get_book_task("first") is not None
            assert queue.get_task("scan") is None
    finally:
        engine.dispose()


def test_upgrade_preserves_only_unstarted_pending_scope(tmp_path: Path) -> None:
    engine = create_sqlite_engine(tmp_path / "pending-upgrade.sqlite3")
    config = alembic_config_for_engine(engine)
    now = datetime(2026, 9, 24, tzinfo=UTC)
    active = {"scanScopes": [], "resourceIds": None, "identify": True, "reasons": []}
    pending = {"scanScopes": [], "resourceIds": [], "identify": True, "reasons": []}
    empty = {"scanScopes": [], "resourceIds": [], "identify": False, "reasons": []}
    try:
        command.upgrade(config, "0036_import_execution_identity")
        with Session(engine) as db:
            insert_historical_library(db, root_path=tmp_path)
            db.add(
                LibrarySourceNode(
                    id="node",
                    library_id="library",
                    relative_path="book.epub",
                    path_key=SourceNodeRelativePath("book.epub").path_key,
                    name="book.epub",
                    physical_kind="REGULAR_FILE",
                    observed_size_bytes=1,
                    observed_mtime_ns=1,
                    observed_at=now,
                )
            )
            db.flush()
            db.add(LibraryBook(id="book", library_id="library", source_node_id="node"))
            db.flush()
            historical = Table("LibraryImportTask", MetaData(), autoload_with=engine)
            db.execute(
                insert(historical).values(
                    {
                        "id": "attempted",
                        "kind": "IMPORT_BOOK",
                        "libraryId": "library",
                        "bookId": "book",
                        "sourceNodeId": "node",
                        "state": "RUNNING",
                        "startedAt": int(now.timestamp() * 1000),
                        "executionVersion": 1,
                        "phase": "IDENTIFY",
                        "bookWork": json.dumps({"active": active, "pending": pending}),
                        "missingEntryPolicy": "PRESERVE",
                        "createdAt": int(now.timestamp() * 1000),
                    }
                )
            )
            db.execute(
                insert(historical).values(
                    {
                        "id": "queued",
                        "kind": "IMPORT_BOOK",
                        "libraryId": "library",
                        "bookId": "book",
                        "sourceNodeId": "node",
                        "state": "QUEUED",
                        "phase": "IDENTIFY",
                        "bookWork": json.dumps({"active": empty, "pending": active}),
                        "missingEntryPolicy": "PRESERVE",
                        "createdAt": int(now.timestamp() * 1000) + 1,
                    }
                )
            )
            db.execute(
                insert(historical).values(
                    {
                        "id": "both",
                        "kind": "IMPORT_BOOK",
                        "libraryId": "library",
                        "bookId": "book",
                        "sourceNodeId": "node",
                        "state": "QUEUED",
                        "phase": "RESOURCES",
                        "bookWork": json.dumps({"active": active, "pending": pending}),
                        "missingEntryPolicy": "PRESERVE",
                        "createdAt": int(now.timestamp() * 1000) + 2,
                    }
                )
            )
            db.commit()
        command.upgrade(config, "head")
        with Session(engine) as db:
            rows = db.query(LibraryImportTask).filter_by(kind="IMPORT_BOOK").all()
            old = db.get(LibraryImportTask, "attempted")
            waiting = db.get(LibraryImportTask, "queued")
            assert old.state == "FAILED" and old.error_summary == "WORKER_INTERRUPTED"
            assert waiting.state == "QUEUED"
            queue = SqlAlchemyLibraryImportTaskQueue(db)
            assert queue.get_book_task("queued").work.resource_ids is None
            assert queue.get_book_task("both").work.resource_ids is None
            fresh = [
                row for row in rows if row.id not in {"attempted", "queued", "both"}
            ]
            assert len(fresh) == 2 and all(row.state == "QUEUED" for row in fresh)
            assert all(
                queue.get_book_task(row.id).work == BookWork(identify=True)
                for row in fresh
            )
    finally:
        engine.dispose()
