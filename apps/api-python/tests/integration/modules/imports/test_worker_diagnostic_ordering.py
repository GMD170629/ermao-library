from __future__ import annotations

import logging
from dataclasses import replace
from datetime import UTC, datetime
from typing import TYPE_CHECKING

import pytest
from sqlalchemy import create_engine, event, insert, select
from sqlalchemy.orm import sessionmaker

from app.core.exception_diagnostics import (
    capture_exception,
    configure_exception_storage,
    deferred_exception_persistence,
    reset_exception_storage,
)
from app.core.setting_values import encode_setting_value
from app.models.settings import SystemSetting
from app.modules.imports.application.readable_resource.ports import (
    LibraryImportTaskRecord,
)
from app.modules.imports.infrastructure.readable_resource.support import (
    SqlAlchemyUnitOfWork,
)
from app.modules.imports.infrastructure.readable_resource.worker import (
    ReadableResourceWorkerProcessor,
)
from tests.support.log_events import log_records

if TYPE_CHECKING:
    from pathlib import Path

    from sqlalchemy.engine import Engine


class _OrderHandler(logging.Handler):
    def __init__(self, order: list[str]) -> None:
        super().__init__()
        self._order = order

    def emit(self, record: logging.LogRecord) -> None:
        if (
            "RuntimeError: scan failure under business write lock"
            in record.getMessage()
        ):
            self._order.append("log")


class _Queue:
    def __init__(self, task: LibraryImportTaskRecord) -> None:
        self.task = task
        self.failed: str | None = None

    def prepare_book_identifications(self):
        return ()

    def enqueue_book_identifications(self, _prepared):
        return 0

    def next_queued(self, *, started_at: datetime):
        return self.task

    def begin_discovery(self, task_id: str) -> None:
        assert task_id == self.task.id

    def end_discovery(self) -> None:
        pass

    def mark_running(self, task_id: str, *, started_at: datetime) -> None:
        self.task = replace(self.task, state="RUNNING")

    def lock_task_if_current(self, task_id: str) -> bool:
        return self.get_task(task_id) is not None

    def get_task(self, task_id: str):
        return self.task if self.task.state == "RUNNING" else None

    def mark_succeeded(self, task_id: str, *, finished_at: datetime) -> None:
        self.task = replace(self.task, state="SUCCEEDED")

    def mark_failed(
        self, task_id: str, *, error_summary: str, finished_at: datetime
    ) -> None:
        self.failed = error_summary
        self.task = replace(self.task, state="FAILED")

    def fail_interrupted_tasks_on_startup(self, *, finished_at: datetime) -> int:
        return 0


class _LockingScan:
    """Start a real business write, then fail while its transaction is open."""

    def __init__(self, session) -> None:
        self._session = session

    def execute_library(self, *_args, **_kwargs):
        self._session.execute(
            insert(SystemSetting).values(
                key="business-lock", value=encode_setting_value("held")
            )
        )
        raise RuntimeError("scan failure under business write lock")


class _ProcessImport:
    def reset_inspection_cache(self) -> None:
        return None


class _Clock:
    def now(self) -> datetime:
        return datetime(2026, 1, 1, tzinfo=UTC)


def _engines(tmp_path: Path) -> tuple[Engine, Engine]:
    database_path = (tmp_path / "worker-diagnostics.sqlite3").as_posix()
    connect_args = {"timeout": 0.25, "check_same_thread": False}
    business_engine = create_engine(
        f"sqlite+pysqlite:///{database_path}", connect_args=connect_args
    )
    recorder_engine = create_engine(
        f"sqlite+pysqlite:///{database_path}", connect_args=connect_args
    )
    SystemSetting.__table__.create(business_engine)
    return business_engine, recorder_engine


def test_worker_prepares_then_rolls_back_then_persists(
    tmp_path: Path, monkeypatch
) -> None:
    business_engine, recorder_engine = _engines(tmp_path)
    business_factory = sessionmaker(
        bind=business_engine,
        autoflush=False,
        autocommit=False,
        expire_on_commit=False,
    )
    recorder_factory = sessionmaker(
        bind=recorder_engine,
        autoflush=False,
        autocommit=False,
        expire_on_commit=False,
    )
    business = business_factory()
    order: list[str] = []
    event.listen(business, "after_rollback", lambda _session: order.append("rollback"))

    from app.modules.system.infrastructure import log_files

    append = log_files.append_log_event

    def capture_append(row):
        order.append("append_file")
        return append(row)

    monkeypatch.setattr(log_files, "append_log_event", capture_append)
    pipeline_logger = logging.getLogger("ermao.exceptions")
    handler = _OrderHandler(order)
    pipeline_logger.addHandler(handler)
    previous_level = pipeline_logger.level
    pipeline_logger.setLevel(logging.DEBUG)
    configure_exception_storage(lambda: recorder_factory())
    queue = _Queue(
        LibraryImportTaskRecord(
            id="task-1",
            kind="SCAN_LIBRARY",
            library_id="library-1",
            state="QUEUED",
            resource_id=None,
            source_node_id="node-1",
            role=None,
            error_summary=None,
        )
    )
    try:
        worker = ReadableResourceWorkerProcessor(
            queue=queue,
            scan=_LockingScan(business),
            process_import=_ProcessImport(),
            uow=SqlAlchemyUnitOfWork(business),
            clock=_Clock(),
        )
        outcome = worker.process_once()
    finally:
        pipeline_logger.removeHandler(handler)
        pipeline_logger.setLevel(previous_level)
        reset_exception_storage()
        business.close()

    assert outcome == "failed"
    assert queue.failed == "RuntimeError: scan failure under business write lock"
    # Prepare (running log) first, then the real rollback releases the business
    # write lock, and only then the independent diagnostic insert happens.
    assert order == ["log", "rollback", "append_file"], order

    recorder = recorder_factory()
    try:
        persisted = [row for row in log_records() if row.source == "import"]
        assert len(persisted) == 1
        assert not hasattr(persisted[0], "target_id")
        assert (
            "scan failure under business write lock"
            in persisted[0].metadata_json["diagnostics"]["traceback"]
        )
    finally:
        recorder.close()
        business_engine.dispose()
        recorder_engine.dispose()


@pytest.mark.parametrize("finish", ["commit", "rollback", "release"])
def test_scan_batches_flush_only_after_transaction_release(
    tmp_path, monkeypatch, finish
):
    from app.modules.system.infrastructure import log_files

    business_engine, recorder_engine = _engines(tmp_path)
    business = sessionmaker(bind=business_engine)()
    uow = SqlAlchemyUnitOfWork(business)
    append = log_files.append_log_event
    attempts = []

    def capture_append(row):
        assert not business.in_transaction()
        attempts.append(row)
        return append(row)

    monkeypatch.setattr(log_files, "append_log_event", capture_append)
    try:
        with deferred_exception_persistence() as pending:
            for _ in range(5):
                if finish == "release":
                    business.execute(select(SystemSetting.key))
                    for _ in range(20):
                        capture_exception(
                            FileNotFoundError("optional.opf"), level="debug"
                        )
                    assert len(pending) == 20
                    uow.release_before_io()
                else:
                    try:
                        with uow.transaction():
                            business.execute(select(SystemSetting.key))
                            for _ in range(20):
                                capture_exception(
                                    FileNotFoundError("optional.opf"), level="debug"
                                )
                            assert len(pending) == 20
                            if finish == "rollback":
                                raise ValueError("batch failure")
                    except ValueError:
                        if finish != "rollback":
                            raise
                assert not pending
                assert not business.in_transaction()
        assert len(attempts) == (105 if finish == "rollback" else 100)
    finally:
        business.close()
        business_engine.dispose()
        recorder_engine.dispose()


def test_failed_rollback_keeps_diagnostics_until_recovery_releases_transaction(
    tmp_path, monkeypatch
):
    from app.modules.system.infrastructure import log_files

    business_engine, recorder_engine = _engines(tmp_path)
    business = sessionmaker(bind=business_engine)()
    uow = SqlAlchemyUnitOfWork(business)
    rollback = business.rollback
    attempts = []

    def broken_rollback():
        raise OSError("rollback unavailable")

    def append(row):
        assert not business.in_transaction()
        attempts.append(row)
        return True

    monkeypatch.setattr(log_files, "append_log_event", append)
    monkeypatch.setattr(business, "rollback", broken_rollback)
    try:
        with deferred_exception_persistence() as pending:
            with (
                pytest.raises(OSError, match="rollback unavailable") as failure,
                uow.transaction(),
            ):
                business.execute(select(SystemSetting.key))
                raise ValueError("original failure")
            assert isinstance(failure.value.__cause__, ValueError)
            assert business.in_transaction()
            assert len(pending) == 2
            assert not attempts
            monkeypatch.setattr(business, "rollback", rollback)
            uow.recover_after_failure()
            assert not pending
            assert len(attempts) == 2
    finally:
        business.close()
        business_engine.dispose()
        recorder_engine.dispose()
