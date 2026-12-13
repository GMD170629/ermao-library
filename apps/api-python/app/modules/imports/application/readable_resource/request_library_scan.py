"""Request one independent library scan from any supported trigger."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from typing import Literal

from app.modules.imports.application.library_scan_settings import (
    LibraryScanSettingsRepositoryPort,
)
from app.modules.imports.application.readable_resource.ports import (
    LibraryConfigPort,
    LibraryImportTaskQueuePort,
    LibraryImportTaskRecord,
    PipelineLogPort,
    UnitOfWorkPort,
)
from app.modules.imports.domain.scan_policy import MissingEntryPolicy, ScanScope

LibraryScanTrigger = Literal[
    "STARTUP",
    "WATCHER",
    "PERIODIC",
    "UPLOAD",
    "MANUAL",
    "ENABLE",
]


@dataclass(frozen=True, slots=True)
class RequestLibraryScanCommand:
    library_id: str
    trigger: LibraryScanTrigger
    scan_scopes: tuple[ScanScope, ...] | None = None
    on_registered: Callable[[str], None] | None = None


@dataclass(frozen=True, slots=True)
class RequestLibraryScanResult:
    library_id: str
    trigger: LibraryScanTrigger
    enqueued: bool
    task_id: str | None


class RequestLibraryScan:
    """Queue a new scan without changing any already accepted task."""

    def __init__(
        self,
        *,
        libraries: LibraryConfigPort,
        queue: LibraryImportTaskQueuePort,
        uow: UnitOfWorkPort,
        log: PipelineLogPort,
        scan_settings: LibraryScanSettingsRepositoryPort,
    ) -> None:
        self._libraries = libraries
        self._queue = queue
        self._uow = uow
        self._log = log
        self._scan_settings = scan_settings

    @staticmethod
    def register_in_transaction(
        queue: LibraryImportTaskQueuePort,
        command: RequestLibraryScanCommand,
        *,
        missing_entry_policy: MissingEntryPolicy,
    ) -> tuple[LibraryImportTaskRecord, bool]:
        """Register after admission, inside the scan or attachment owner's transaction."""
        task, enqueued = queue.request_library_scan(
            command.library_id,
            missing_entry_policy=missing_entry_policy,
            scan_scopes=command.scan_scopes,
        )
        if command.on_registered is not None:
            command.on_registered(task.id)
        return task, enqueued

    def execute(self, command: RequestLibraryScanCommand) -> RequestLibraryScanResult:
        with self._uow.transaction():
            self._libraries.get_library(command.library_id)
            if command.trigger in {"PERIODIC", "STARTUP"} and (
                self._scan_settings.load().interval_minutes == 0
                or self._queue.has_active_tasks(command.library_id)
            ):
                return RequestLibraryScanResult(
                    library_id=command.library_id,
                    trigger=command.trigger,
                    enqueued=False,
                    task_id=None,
                )
            task, enqueued = self.register_in_transaction(
                self._queue,
                command,
                missing_entry_policy=MissingEntryPolicy.PRUNE_MISSING,
            )

        self._log.emit(
            "library_scan.requested",
            stage=command.trigger.lower(),
            outcome="enqueued" if enqueued else "coalesced",
        )
        return RequestLibraryScanResult(
            library_id=command.library_id,
            trigger=command.trigger,
            enqueued=enqueued,
            task_id=task.id,
        )


__all__ = [
    "LibraryScanTrigger",
    "RequestLibraryScan",
    "RequestLibraryScanCommand",
    "RequestLibraryScanResult",
]
