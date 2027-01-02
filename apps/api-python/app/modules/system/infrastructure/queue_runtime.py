"""ORM persistence for worker runtime heartbeats."""

from __future__ import annotations

import logging
import threading
from collections.abc import Callable
from dataclasses import dataclass, replace
from typing import Any

from sqlalchemy import case, update
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.orm import Session
from sqlalchemy.sql.base import Executable

from app.core.exception_diagnostics import (
    capture_exception,
    deferred_exception_persistence,
    persist_exception_diagnostic,
    record_exception,
)
from app.core.time import now_timestamp_ms, to_timestamp_ms
from app.models import QueueRuntimeState
from app.modules.system.application.commands import SystemWriteTransaction
from app.modules.system.domain.queue import (
    PreparedQueueHeartbeat,
    enrich_queue_runtime_view,
    prepare_queue_heartbeat,
)

LOGGER = logging.getLogger(__name__)
SessionFactory = Callable[[], Session]


@dataclass(frozen=True, slots=True)
class PreparedQueueRuntimeWrite:
    statement: Executable


def _runtime_row_dict(row: QueueRuntimeState) -> dict[str, Any]:
    return {
        "queueName": row.queue_name,
        "instanceId": row.instance_id,
        "status": row.status,
        "pollIntervalSeconds": row.poll_interval_seconds,
        "startedAt": to_timestamp_ms(row.started_at),
        "heartbeatAt": to_timestamp_ms(row.heartbeat_at),
        "lastProcessedAt": to_timestamp_ms(row.last_processed_at),
        "lastError": row.last_error,
        "updatedAt": to_timestamp_ms(row.updated_at),
    }


def prepare_queue_heartbeat_write(
    prepared: PreparedQueueHeartbeat,
) -> PreparedQueueRuntimeWrite:
    statement = sqlite_insert(QueueRuntimeState).values(
        queue_name=prepared.queue_name,
        instance_id=prepared.instance_id,
        status=prepared.status,
        poll_interval_seconds=prepared.poll_interval_seconds,
        started_at=prepared.recorded_at,
        heartbeat_at=prepared.recorded_at,
        last_processed_at=prepared.processed_at,
        last_error=prepared.error_text,
        updated_at=prepared.recorded_at,
    )
    return PreparedQueueRuntimeWrite(
        statement=statement.on_conflict_do_update(
            index_elements=[QueueRuntimeState.queue_name],
            set_={
                QueueRuntimeState.instance_id: statement.excluded["instanceId"],
                QueueRuntimeState.status: statement.excluded.status,
                QueueRuntimeState.poll_interval_seconds: (
                    statement.excluded["pollIntervalSeconds"]
                ),
                QueueRuntimeState.started_at: case(
                    (
                        QueueRuntimeState.instance_id
                        != statement.excluded["instanceId"],
                        statement.excluded["startedAt"],
                    ),
                    else_=QueueRuntimeState.started_at,
                ),
                QueueRuntimeState.heartbeat_at: statement.excluded["heartbeatAt"],
                QueueRuntimeState.last_processed_at: (
                    statement.excluded["lastProcessedAt"]
                    if prepared.processed_at is not None
                    else QueueRuntimeState.last_processed_at
                ),
                QueueRuntimeState.last_error: (
                    statement.excluded["lastError"]
                    if prepared.error_text is not None
                    or prepared.processed_at is not None
                    else QueueRuntimeState.last_error
                ),
                QueueRuntimeState.updated_at: statement.excluded["updatedAt"],
            },
        ),
    )


def write_prepared_queue_runtime(
    db: Session,
    prepared: PreparedQueueRuntimeWrite,
) -> None:
    db.execute(prepared.statement)


class QueueHeartbeatPump:
    """Keep a consumer heartbeat fresh while it is idle or processing a long item."""

    def __init__(
        self,
        session_factory: SessionFactory,
        *,
        queue_name: str,
        instance_id: str,
        poll_interval_seconds: float,
    ) -> None:
        self._session_factory = session_factory
        self._queue_name = queue_name
        self._instance_id = instance_id
        self._poll_interval_seconds = poll_interval_seconds
        self._heartbeat_interval = min(10.0, max(1.0, poll_interval_seconds))
        self._stop_event = threading.Event()
        self._write_lock = threading.Lock()
        self._pending_processed_at: int | None = None
        self._thread: threading.Thread | None = None
        self._status = "running"
        self._owner_thread: threading.Thread | None = None

    def start(self) -> None:
        self._owner_thread = threading.current_thread()
        self.pulse()
        self._thread = threading.Thread(
            target=self._run,
            name=f"{self._queue_name}-heartbeat",
            daemon=True,
        )
        self._thread.start()

    def pulse(
        self,
        *,
        processed: bool = False,
        error: BaseException | str | None = None,
        status: str | None = None,
    ) -> None:
        with self._write_lock:
            recorded_at = now_timestamp_ms()
            # The import loop reports after every book. Its existing heartbeat
            # thread can publish the last success without another writer per
            # book. Status changes, errors and the periodic pulse write now.
            if (
                self._queue_name == "import"
                and status == self._status == "running"
                and error is None
                and self._thread is not None
                and self._thread.is_alive()
            ):
                if processed:
                    self._pending_processed_at = recorded_at
                return
            with deferred_exception_persistence() as pending:
                if status is not None:
                    self._status = status
                prepared = prepare_queue_heartbeat(
                    queue_name=self._queue_name,
                    instance_id=self._instance_id,
                    poll_interval_seconds=self._poll_interval_seconds,
                    recorded_at=recorded_at,
                    processed=processed,
                    error=error,
                    status=self._status,
                )
                if (
                    prepared.processed_at is None
                    and self._pending_processed_at is not None
                ):
                    prepared = replace(
                        prepared, processed_at=self._pending_processed_at
                    )
                prepared_write = prepare_queue_heartbeat_write(prepared)
                try:
                    with self._session_factory() as db, SystemWriteTransaction(db):
                        write_prepared_queue_runtime(db, prepared_write)
                    self._pending_processed_at = None
                # Heartbeat persistence is best-effort; contain adapter failures so
                # they cannot terminate the worker loop.
                except Exception as exc:  # noqa: BLE001
                    capture_exception(exc, persist=False)
                    record_exception(
                        LOGGER,
                        "queue.heartbeat_write_deferred",
                        exc,
                        level="warning",
                        source="system",
                        action="queue.heartbeat_deferred",
                        session_factory=self._session_factory,
                    )
            for snapshot in pending:
                persist_exception_diagnostic(LOGGER, snapshot, self._session_factory)

    def stop(self) -> None:
        self._stop_event.set()
        if self._thread is not None:
            self._thread.join(timeout=self._heartbeat_interval + 1)
        with self._write_lock:
            prepared_stop = prepare_queue_stopped_write(
                self._queue_name,
                self._instance_id,
                now=now_timestamp_ms(),
                processed_at=self._pending_processed_at,
            )
            with deferred_exception_persistence() as pending:
                try:
                    with self._session_factory() as db, SystemWriteTransaction(db):
                        write_prepared_queue_runtime(db, prepared_stop)
                # Stopping must remain best-effort after the worker has been told to
                # exit; an unavailable database cannot block process shutdown.
                except Exception as exc:  # noqa: BLE001
                    capture_exception(exc, persist=False)
                    record_exception(
                        LOGGER,
                        "queue.stopped_state_write_deferred",
                        exc,
                        level="warning",
                        source="system",
                        action="queue.stopped_state_deferred",
                        session_factory=self._session_factory,
                    )
            for snapshot in pending:
                persist_exception_diagnostic(LOGGER, snapshot, self._session_factory)

    def _run(self) -> None:
        while not self._stop_event.wait(self._heartbeat_interval):
            try:
                if self._owner_thread is not None and not self._owner_thread.is_alive():
                    record_exception(
                        LOGGER,
                        "queue.consumer_thread_exited",
                        RuntimeError(
                            "Queue consumer thread is no longer alive; no further exception was provided"
                        ),
                        session_factory=self._session_factory,
                    )
                    self.pulse(status="failed", error="consumer-thread-exited")
                    return
                self.pulse()
            except Exception as exc:  # noqa: BLE001 - heartbeat thread must live
                capture_exception(exc, persist=False)
                record_exception(
                    LOGGER,
                    "queue.heartbeat_loop_failure",
                    exc,
                    source="system",
                    action="queue.heartbeat_loop_failure",
                    session_factory=self._session_factory,
                )


def prepare_queue_stopped_write(
    queue_name: str,
    instance_id: str,
    *,
    now: int,
    processed_at: int | None = None,
) -> PreparedQueueRuntimeWrite:
    statement = (
        update(QueueRuntimeState)
        .where(
            QueueRuntimeState.queue_name == queue_name,
            QueueRuntimeState.instance_id == instance_id,
        )
        .values(status="stopped", heartbeat_at=now, updated_at=now)
    )
    if processed_at is not None:
        statement = statement.values(last_processed_at=processed_at, last_error=None)
    return PreparedQueueRuntimeWrite(statement)


def queue_runtime_view(db: Session, queue_name: str) -> dict[str, Any] | None:
    row = db.get(QueueRuntimeState, queue_name)
    if row is None:
        return None
    result = _runtime_row_dict(row)
    return enrich_queue_runtime_view(
        result,
        now_ms=now_timestamp_ms(),
        heartbeat_ms=to_timestamp_ms(result.get("heartbeatAt")),
    )
