import signal
import sqlite3
from types import SimpleNamespace
from unittest.mock import MagicMock, Mock

import pytest
from sqlalchemy.exc import OperationalError

from app.core.database_errors import is_retryable_sqlite_operation_error
from app.modules.imports.infrastructure.readable_resource.support import (
    SqlAlchemyUnitOfWork,
)
from app.services import metadata_lookup_queue, organize_scheduler
from app.worker import main as worker_main


@pytest.fixture
def runtime(monkeypatch, tmp_path):
    calls = []
    clock = [0.0]

    class Stop:
        stopped = False

        def is_set(self):
            return self.stopped

        def set(self):
            self.stopped = True

        def wait(self, delay):
            clock[0] += max(delay, 5)
            if clock[0] > 30:
                self.set()
            return self.stopped

    monkeypatch.setattr(worker_main.threading, "Event", Stop)
    monkeypatch.setattr(worker_main, "monotonic", lambda: clock[0])
    handlers = {}
    monkeypatch.setattr(
        worker_main.signal, "signal", lambda sig, cb: handlers.setdefault(sig, cb)
    )
    for name in (
        "configure_logging",
        "configure_exception_storage",
        "install_exception_hooks",
        "verify_current_schema",
    ):
        monkeypatch.setattr(worker_main, name, lambda *args: None)
    monkeypatch.setattr(
        worker_main,
        "get_settings",
        lambda: SimpleNamespace(
            import_queue_interval_seconds=1, resolved_storage_root=tmp_path / "storage"
        ),
    )
    monkeypatch.setattr(worker_main, "worker_ready_file", lambda: tmp_path / "ready")
    sessions = []
    import_sessions = []

    def session():
        value = MagicMock()
        value.__enter__.return_value = value
        value.__exit__.side_effect = lambda *_args: value.close()
        sessions.append(value)
        return value

    monkeypatch.setattr(worker_main, "BackgroundSessionLocal", session)
    cleanup = Mock()
    cleanup.execute.return_value = False
    monkeypatch.setattr(worker_main, "build_library_cleanup", lambda db: cleanup)
    monkeypatch.setattr(worker_main, "build_automation_uploads", lambda db: Mock())
    move_worker = Mock()
    move_worker.process_once.return_value = False
    monkeypatch.setattr(worker_main, "build_file_move_worker", lambda db: move_worker)
    processor = Mock()
    processor.process_once.return_value = "idle"

    def build_pipeline(db):
        import_sessions.append(db)
        return SimpleNamespace(request_library_scan=None, uow=None)

    monkeypatch.setattr(worker_main, "build_readable_resource_pipeline", build_pipeline)
    monkeypatch.setattr(
        worker_main, "build_readable_resource_worker", lambda graph: processor
    )
    scanner = Mock()
    monkeypatch.setattr(worker_main, "LibraryScanCoordinator", lambda **kwargs: scanner)
    metadata = Mock()
    metadata.start.side_effect = lambda: calls.append("metadata")
    organizer = Mock()
    organizer.start.side_effect = lambda: calls.append("organizer")
    monkeypatch.setattr(
        metadata_lookup_queue, "MetadataLookupWorker", lambda *a, **kw: metadata
    )
    monkeypatch.setattr(
        organize_scheduler, "OrganizerScheduler", lambda *a, **kw: organizer
    )
    monkeypatch.setattr(
        worker_main, "build_automatic_metadata_request_gate", lambda: None
    )
    monkeypatch.setattr(worker_main, "QueueHeartbeatPump", lambda *a, **kw: Mock())
    diagnostics = Mock()
    monkeypatch.setattr(worker_main, "record_exception", diagnostics)
    return SimpleNamespace(
        processor=processor,
        move_worker=move_worker,
        scanner=scanner,
        metadata=metadata,
        organizer=organizer,
        calls=calls,
        sessions=sessions,
        import_sessions=import_sessions,
        diagnostics=diagnostics,
        handlers=handlers,
        ready=tmp_path / "ready",
    )


def test_failed_import_recovery_leaves_independent_workers_running(runtime):
    runtime.processor.startup.side_effect = RuntimeError("bad recovery")
    worker_main.main()
    assert runtime.processor.startup.call_count == 1
    runtime.processor.process_once.assert_not_called()
    assert runtime.calls == ["metadata", "organizer"]
    assert all(s.close.called for s in runtime.sessions)
    assert not runtime.ready.exists()


@pytest.mark.parametrize("scan_start_fails", [False, True])
def test_heartbeat_leaves_recovery_before_long_first_task(
    runtime, monkeypatch, scan_start_fails
):
    heartbeat = Mock()
    monkeypatch.setattr(worker_main, "QueueHeartbeatPump", lambda *a, **kw: heartbeat)
    if scan_start_fails:
        monkeypatch.setattr(
            worker_main,
            "LibraryScanCoordinator",
            Mock(side_effect=RuntimeError("scan startup failed")),
        )

    def first_task():
        statuses = [
            c.kwargs["status"]
            for c in heartbeat.pulse.call_args_list
            if "status" in c.kwargs
        ]
        assert statuses[0] == "recovering"
        assert statuses[-1] == ("degraded" if scan_start_fails else "running")
        assert not any(
            c.kwargs.get("processed") for c in heartbeat.pulse.call_args_list
        )
        runtime.handlers[signal.SIGTERM](signal.SIGTERM, None)
        return "idle"

    runtime.processor.process_once.side_effect = first_task
    worker_main.main()
    runtime.processor.process_once.assert_called_once()


def test_failed_recovery_never_reports_running(runtime, monkeypatch):
    heartbeat = Mock()
    monkeypatch.setattr(worker_main, "QueueHeartbeatPump", lambda *a, **kw: heartbeat)
    runtime.processor.startup.side_effect = RuntimeError("recovery failure")
    worker_main.main()
    assert not any(
        c.kwargs.get("status") == "running" for c in heartbeat.pulse.call_args_list
    )
    assert any(
        c.kwargs.get("status") == "paused" for c in heartbeat.pulse.call_args_list
    )


def test_transient_recovery_uses_new_context_before_claim(runtime):
    runtime.processor.startup.side_effect = [
        OperationalError("", {}, sqlite3.OperationalError("database is locked")),
        OperationalError("", {}, sqlite3.OperationalError("database is locked")),
        0,
    ]
    worker_main.main()
    assert runtime.processor.startup.call_count == 3
    assert len(runtime.import_sessions) == 3
    assert len({id(session) for session in runtime.import_sessions}) == 3
    assert all(session.close.called for session in runtime.import_sessions)
    assert runtime.processor.process_once.called


def test_import_retry_classifies_only_sqlite_locks_and_marked_budget_timeouts():
    busy = sqlite3.OperationalError("database is locked")
    assert is_retryable_sqlite_operation_error(OperationalError("", {}, busy))
    timeout = sqlite3.OperationalError("interrupted")
    timeout.time_budget_exceeded = True
    assert is_retryable_sqlite_operation_error(OperationalError("", {}, timeout))
    assert not is_retryable_sqlite_operation_error(
        OperationalError("", {}, sqlite3.OperationalError("interrupted"))
    )
    assert not is_retryable_sqlite_operation_error(
        OperationalError("", {}, RuntimeError("database is locked"))
    )
    fake_budget = RuntimeError("interrupted")
    fake_budget.time_budget_exceeded = True
    assert not is_retryable_sqlite_operation_error(
        OperationalError("", {}, fake_budget)
    )
    assert not is_retryable_sqlite_operation_error(
        OperationalError(
            "", {}, sqlite3.OperationalError("database is locked by corrupt schema")
        )
    )
    assert not is_retryable_sqlite_operation_error(
        OperationalError(
            "", {}, sqlite3.OperationalError("database disk image is malformed")
        )
    )


def test_import_loop_recovers_after_marked_sql_budget_timeout(runtime):
    original = sqlite3.OperationalError("interrupted")
    original.time_budget_exceeded = True
    runtime.processor.process_once.side_effect = [
        OperationalError("claim", (), original),
        "idle",
    ]
    worker_main.main()
    assert runtime.processor.process_once.call_count >= 2
    assert runtime.processor.recover_after_loop_failure.call_count >= 1


def test_persistently_unwritable_import_component_pauses_after_bounded_attempts(
    runtime,
    monkeypatch,
):
    original = sqlite3.OperationalError("interrupted")
    original.time_budget_exceeded = True
    runtime.processor.process_once.side_effect = OperationalError(
        "completion", (), original
    )
    heartbeat = Mock()
    monkeypatch.setattr(worker_main, "QueueHeartbeatPump", lambda *a, **kw: heartbeat)
    worker_main.main()
    assert runtime.processor.process_once.call_count == 3
    assert runtime.processor.recover_after_loop_failure.call_count == 3
    assert any(
        call.kwargs.get("status") == "paused"
        and call.kwargs.get("error") == "database-unwritable:OperationalError"
        for call in heartbeat.pulse.call_args_list
    )


def test_isolated_task_reports_degraded_but_keeps_component_running(
    runtime,
    monkeypatch,
):
    runtime.processor.process_once.side_effect = lambda: (
        "isolated" if runtime.processor.process_once.call_count == 1 else "idle"
    )
    heartbeat = Mock()
    monkeypatch.setattr(worker_main, "QueueHeartbeatPump", lambda *a, **kw: heartbeat)
    worker_main.main()
    assert runtime.processor.process_once.call_count >= 2
    assert any(
        call.kwargs.get("status") == "degraded"
        and call.kwargs.get("error") == "completion-isolated"
        for call in heartbeat.pulse.call_args_list
    )


def test_completion_diagnostic_precedes_failed_rollback(caplog):
    session = Mock()
    sequence: list[str] = []
    session.commit.side_effect = RuntimeError("commit failed")

    def failed_rollback() -> None:
        sequence.append("rollback")
        raise RuntimeError("rollback failed")

    session.rollback.side_effect = failed_rollback
    uow = SqlAlchemyUnitOfWork(session)
    with (
        pytest.raises(RuntimeError, match="rollback failed"),
        uow.transaction(before_rollback=lambda _error: sequence.append("diagnostic")),
    ):
        pass
    assert sequence == ["diagnostic", "rollback"]
    assert any(
        "RuntimeError: rollback failed" in record.getMessage()
        for record in caplog.records
    )


def test_loop_and_rollback_and_diagnostics_failure_do_not_escape(runtime, monkeypatch):
    emergency = Mock()
    monkeypatch.setattr(worker_main, "emergency_diagnostic", emergency)
    runtime.processor.process_once.side_effect = RuntimeError("original")
    runtime.processor.recover_after_loop_failure.side_effect = RuntimeError("rollback")
    runtime.diagnostics.side_effect = RuntimeError("diagnostics")
    worker_main.main()
    assert runtime.processor.process_once.call_count == 1
    assert runtime.processor.recover_after_loop_failure.call_count == 1
    errors = [call.args[2] for call in runtime.diagnostics.call_args_list]
    assert [str(e) for e in errors] == ["original", "rollback"]
    original, original_logger, rollback, rollback_logger = emergency.call_args_list
    assert [
        str(call.args[1])
        for call in (original, original_logger, rollback, rollback_logger)
    ] == [
        "original",
        "diagnostics",
        "rollback",
        "diagnostics",
    ]
    assert all(not call.kwargs for call in emergency.call_args_list)
    runtime.metadata.shutdown.assert_called_once()
    runtime.organizer.shutdown.assert_called_once()


def test_diagnostic_fallback_preserves_original_and_secondary_failure(monkeypatch):
    original = OSError(5, "Input/output error")
    secondary = RuntimeError("diagnostic storage unavailable")
    monkeypatch.setattr(worker_main, "record_exception", Mock(side_effect=secondary))
    emergency = Mock()
    monkeypatch.setattr(worker_main, "emergency_diagnostic", emergency)
    worker_main._report_failure("import_loop", original)
    first, second = emergency.call_args_list
    assert first.args[1] is original
    assert second.args[1] is secondary
    assert not first.kwargs and not second.kwargs


def test_scan_bug_does_not_block_import_after_successful_rollback(runtime):
    runtime.scanner.tick.side_effect = RuntimeError("scan bug")
    worker_main.main()
    assert runtime.scanner.tick.call_count == 1
    assert runtime.processor.process_once.called
    runtime.scanner.request_stop.assert_called()


def test_shutdown_failure_does_not_skip_other_resources(runtime):
    runtime.metadata.shutdown.side_effect = RuntimeError("stop bug")
    worker_main.main()
    runtime.organizer.shutdown.assert_called_once()
    runtime.scanner.shutdown.assert_called_once()
    assert all(s.close.called for s in runtime.sessions)


def test_stop_during_startup_prevents_claims(runtime):
    runtime.processor.startup.side_effect = lambda: runtime.handlers[signal.SIGTERM](
        signal.SIGTERM, None
    )
    worker_main.main()
    runtime.processor.process_once.assert_not_called()
    runtime.scanner.tick.assert_not_called()
    runtime.metadata.request_stop.assert_called()
    assert not runtime.ready.exists()


def test_ready_record_failure_does_not_stop_worker(runtime, monkeypatch):
    from pathlib import Path

    original = Path.write_text

    def fail_ready(path, *args, **kwargs):
        if path == runtime.ready:
            raise PermissionError("injected")
        return original(path, *args, **kwargs)

    monkeypatch.setattr(Path, "write_text", fail_ready)
    worker_main.main()
    assert runtime.processor.process_once.called
    runtime.metadata.shutdown.assert_called_once()
    runtime.organizer.shutdown.assert_called_once()
    errors = [
        call
        for call in runtime.diagnostics.call_args_list
        if isinstance(call.args[2], PermissionError)
    ]
    assert len(errors) == 1
    assert isinstance(errors[0].args[2], PermissionError)
    assert str(errors[0].args[2]) == "injected"
