"""Worker composition and lifecycle for library scan reconciliation."""

from __future__ import annotations

import logging
import time
from datetime import UTC, datetime
from pathlib import Path

from sqlalchemy import select
from sqlalchemy.exc import SQLAlchemyError
from sqlalchemy.orm import Session

from app.core.exception_diagnostics import (
    capture_exception,
    persist_exception_diagnostic,
    prepare_exception_diagnostic,
    record_exception,
)
from app.models.library import Library
from app.models.settings import SystemSetting
from app.modules.imports.application.readable_resource.ports import UnitOfWorkPort
from app.modules.imports.application.readable_resource.request_library_scan import (
    LibraryScanTrigger,
    RequestLibraryScan,
    RequestLibraryScanCommand,
)
from app.modules.imports.domain.library_scan_schedule import (
    LIBRARY_SCAN_INTERVAL_MINUTES_KEY,
    LIBRARY_SCAN_WATCH_ENABLED_KEY,
    LibraryScanSettings,
    next_periodic_scan_at,
)
from app.modules.imports.domain.scan_policy import ScanScope
from app.modules.imports.infrastructure.library_scan_settings import (
    SqlAlchemyLibraryScanSettingsRepository,
)
from app.modules.imports.infrastructure.library_scan_watcher import (
    LibraryEventBuffer,
    LibraryScanWatcher,
    WatchedLibrary,
)

logger = logging.getLogger("ermao.library_scan")


class LibraryScanCoordinator:
    def __init__(
        self,
        *,
        session: Session,
        request_scan: RequestLibraryScan,
        uow: UnitOfWorkPort,
        refresh_seconds: float = 5.0,
    ) -> None:
        self._session = session
        self._request_scan = request_scan
        self._uow = uow
        self._refresh_seconds = refresh_seconds
        self._buffer = LibraryEventBuffer(quiet_seconds=5.0)
        self._watcher = LibraryScanWatcher(self._buffer)
        self._libraries: tuple[WatchedLibrary, ...] = ()
        self._settings_token: tuple[tuple[str, str, datetime], ...] = ()
        self._next_refresh_at = 0.0
        self._next_periodic_at: datetime | None = None
        self._stopping = False
        self._started = False
        self._registering = False

    def tick(self) -> None:
        if self._stopping:
            return
        monotonic_now = time.monotonic()
        now = datetime.now(UTC)
        if monotonic_now >= self._next_refresh_at or (
            self._registering and self._watcher.registration_done
        ):
            self._refresh(now)
            self._next_refresh_at = monotonic_now + self._refresh_seconds
        if self._registering:
            return

        for pending in self._buffer.ready(observed_at=monotonic_now):
            if self._request(pending.library_id, "WATCHER", pending.scopes):
                self._buffer.acknowledge(pending.library_id, pending.version)

        if self._next_periodic_at is not None and now >= self._next_periodic_at:
            scan_settings = self._load_settings()
            self._next_periodic_at = next_periodic_scan_at(
                now, scan_settings.interval_minutes
            )
            if scan_settings.interval_minutes != 0:
                for library in self._libraries:
                    self._request(library.library_id, "PERIODIC")

    def request_stop(self) -> None:
        self._stopping = True
        self._watcher.request_stop()

    def shutdown(self) -> None:
        self._watcher.shutdown()

    def _refresh(self, now: datetime) -> None:
        libraries = tuple(
            WatchedLibrary(library_id, Path(root_path).expanduser().resolve())
            for library_id, root_path in self._session.execute(
                select(Library.id, Library.root_path)
                .where(
                    Library.enabled.is_(True) & Library.deletion_requested_at.is_(None)
                )
                .order_by(Library.id.asc())
            ).all()
        )
        token = tuple(
            (key, value, updated_at)
            for key, value, updated_at in self._session.execute(
                select(SystemSetting.key, SystemSetting.value, SystemSetting.updated_at)
                .where(
                    SystemSetting.key.in_(
                        (
                            LIBRARY_SCAN_WATCH_ENABLED_KEY,
                            LIBRARY_SCAN_INTERVAL_MINUTES_KEY,
                        )
                    )
                )
                .order_by(SystemSetting.key.asc())
            ).all()
        )
        scan_settings = self._load_settings()
        self._uow.release_before_io()

        libraries_changed = libraries != self._libraries
        settings_changed = token != self._settings_token
        self._settings_token = token
        if settings_changed or self._next_periodic_at is None:
            self._next_periodic_at = next_periodic_scan_at(
                now, scan_settings.interval_minutes
            )

        try:
            rebuilt = self._watcher.reconcile(
                libraries,
                enabled=scan_settings.watch_enabled,
            )
        except (OSError, RuntimeError) as error:
            capture_exception(error, persist=False)
            rebuilt = False
            record_exception(logger, "library_scan.watcher_unavailable", error)
        # Re-read the current settings and roots on completion. Do not
        # enqueue a startup scan before the corresponding watches are live.
        self._registering = rebuilt is None
        if self._registering:
            return
        self._libraries = libraries
        self._buffer.retain({library.library_id for library in libraries})
        if scan_settings.interval_minutes != 0 and (
            not self._started or libraries_changed or rebuilt
        ):
            for library in libraries:
                self._request(library.library_id, "STARTUP")
        self._started = True

    def _load_settings(self) -> LibraryScanSettings:
        return SqlAlchemyLibraryScanSettingsRepository(self._session).load()

    def _request(
        self,
        library_id: str,
        trigger: LibraryScanTrigger,
        scan_scopes: tuple[ScanScope, ...] | None = None,
    ) -> bool:
        if self._stopping:
            return False
        try:
            self._request_scan.execute(
                RequestLibraryScanCommand(
                    library_id=library_id, trigger=trigger, scan_scopes=scan_scopes
                )
            )
        except (OSError, RuntimeError, SQLAlchemyError) as error:
            capture_exception(error, persist=False)
            snapshot = prepare_exception_diagnostic(
                logger, "library_scan.request_failed", error
            )
            try:
                self._uow.recover_after_failure()
            except Exception as recovery_error:
                capture_exception(recovery_error, persist=False)
                record_exception(logger, "library_scan.recovery_failed", recovery_error)
                raise
            finally:
                persist_exception_diagnostic(logger, snapshot)
            return False
        return True


__all__ = ["LibraryScanCoordinator"]
