from __future__ import annotations

import logging
import threading
from collections.abc import Callable
from pathlib import Path
from typing import Any
from uuid import uuid4

from sqlalchemy.orm import Session

from app.bootstrap.download import continue_download_import_command
from app.core.config import Settings
from app.core.database_errors import is_database_busy_error
from app.core.exception_diagnostics import (
    capture_exception,
    exception_diagnostic_boundary,
    record_exception,
)
from app.modules.download.infrastructure.tasks import (
    list_enabled_libraries,
    next_queued_download_task,
)
from app.modules.imports.public import is_supported_import_filename
from app.services.download_executor import execute_download_task, recover_transfers
from app.services.queue_runtime import QueueHeartbeatPump

logger = logging.getLogger("ermao.download_queue")


class DownloadQueueWorker:
    def __init__(
        self,
        db_factory: Callable[[], Session],
        settings: Settings,
        heartbeat_db_factory: Callable[[], Session] | None = None,
    ) -> None:
        self.db_factory = db_factory
        self.settings = settings
        self._stop_event = threading.Event()
        self._recovered = False
        self._process_lock = threading.Lock()
        self._thread = threading.Thread(
            target=self._run, name="shuku-download-queue", daemon=True
        )
        self._instance_id = f"download-{uuid4().hex}"
        self._heartbeat = QueueHeartbeatPump(
            heartbeat_db_factory or db_factory,
            queue_name="download",
            instance_id=self._instance_id,
            poll_interval_seconds=settings.download_queue_interval_seconds,
        )

    def start(self) -> None:
        self._thread.start()

    def request_stop(self) -> None:
        self._stop_event.set()

    def stop(self) -> None:
        self.request_stop()
        if self._thread.is_alive():
            self._thread.join()

    def process_once(self) -> bool:
        with exception_diagnostic_boundary(logger, "download_queue.execution"):
            if not self._process_lock.acquire(blocking=False):
                return False
            try:
                with self.db_factory() as db:
                    if not self._recovered:
                        recover_transfers(db, self.settings)
                        self._recovered = True
                    return process_next_download_task(
                        db, self.settings, stopping=self._stop_event.is_set
                    )
            except Exception as exc:
                capture_exception(exc, persist=False)
                record_exception(
                    logger,
                    "download_queue.task_failed",
                    exc,
                    source="download",
                    action="download.task_failed",
                )
                raise
            finally:
                self._process_lock.release()

    def _run(self) -> None:
        self._heartbeat.start()
        try:
            while not self._stop_event.is_set():
                try:
                    processed = self.process_once()
                    self._heartbeat.pulse(
                        processed=processed, error=None, status="running"
                    )
                except Exception as exc:  # noqa: BLE001 - thread must not die
                    capture_exception(exc, persist=False)
                    record_exception(
                        logger,
                        "download_queue.loop_failure",
                        exc,
                        source="download",
                        action="download.loop_failure",
                    )
                    processed = False
                    self._heartbeat.pulse(
                        status="retrying" if is_database_busy_error(exc) else "paused",
                        error=f"iteration:paused:{type(exc).__name__}",
                    )
                    if self._stop_event.wait(
                        60 if is_database_busy_error(exc) else None
                    ):
                        return
                if processed:
                    continue
                self._stop_event.wait(self.settings.download_queue_interval_seconds)
        finally:
            self._heartbeat.stop()


def next_queued_task(db: Session) -> dict[str, Any] | None:
    return next_queued_download_task(db)


def process_next_download_task(
    db: Session, settings: Settings, *, stopping: Callable[[], bool] | None = None
) -> bool:
    task = next_queued_task(db)
    db.close()
    if not task:
        return False
    result = (
        execute_download_task(db, settings, str(task["id"]), stopping=stopping)
        if stopping
        else execute_download_task(db, settings, str(task["id"]))
    )
    if result.task.get("status") == "downloaded" and not result.task.get("libraryId"):
        downloaded_path = Path(str(result.task.get("filePath") or "")).expanduser()
        if downloaded_path.is_file() and is_supported_import_filename(downloaded_path):
            try:
                library_id = _library_id(db, downloaded_path)
                db.close()
                if library_id is None:
                    print(
                        f"[download-queue] downloaded {task['id']} "
                        "but file is outside enabled libraries; import skipped",
                        flush=True,
                    )
                    return True
                import_result = continue_download_import_command(
                    db,
                    task_id=str(task["id"]),
                    library_id=library_id,
                    path=downloaded_path,
                )
                print(
                    f"[download-queue] downloaded {task['id']} and continued library import "
                    f"{import_result.task_id or 'already active'}",
                    flush=True,
                )
            except Exception as exc:  # noqa: BLE001 - import handoff containment.
                capture_exception(exc, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "services.download_queue.process_next_download_task.failed",
                    exc,
                )

    return True


def _library_id(db: Session, path: Path) -> str | None:
    folders = list_enabled_libraries(db)
    db.close()
    resolved = path.resolve()
    matches: list[tuple[int, str]] = []
    for folder in folders:
        try:
            root = Path(str(folder["rootPath"])).expanduser().resolve()
        except OSError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "services.download_queue._library_id.failed",
                error,
            )
            continue
        if resolved == root or root in resolved.parents:
            matches.append((len(root.parts), str(folder["id"])))
    return max(matches, default=(0, None))[1]


def start_download_queue_worker(
    db_factory: Callable[[], Session],
    settings: Settings,
    heartbeat_db_factory: Callable[[], Session] | None = None,
) -> DownloadQueueWorker | None:
    if not settings.download_queue_enabled:
        return None
    worker = DownloadQueueWorker(db_factory, settings, heartbeat_db_factory)
    try:
        worker.start()
    except BaseException as _caught_error:
        capture_exception(_caught_error)
        worker.stop()
        raise
    return worker
