"""Read the catalog index and operation journal, and change book visibility atomically."""

from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime
from typing import Literal, Protocol

from app.core.authorization import AuthorizationContext
from app.modules.library.application.management_commands import (
    LibraryManagementUnitOfWork,
    management_edit,
)

HistoryFilter = Literal["all", "available", "undone", "closed"]
TrashAction = Literal["trash", "restore"]
ScanState = Literal["QUEUED", "RUNNING", "SUCCEEDED", "FAILED"]


class IndexUnavailable(LookupError):
    """The requested book index is not visible to this manager."""


@dataclass(frozen=True, slots=True)
class SearchIndexCheck:
    checked: int
    stale_ids: tuple[str, ...]
    next_after: str | None


class StaleTrashSelection(ValueError):
    """At least one selected book is outside the expected catalog state or scope."""


@dataclass(frozen=True, slots=True)
class LibraryIndex:
    id: str
    name: str
    enabled: bool
    books: int
    files: int
    ready: int
    pending: int
    failed: int
    active_tasks: int
    scan_task_id: str | None
    scan_state: ScanState | None
    last_scan: datetime | None


@dataclass(frozen=True, slots=True)
class OperationRecord:
    id: str
    action: str
    summary: str
    actor: str | None
    move_id: str | None
    created_at: datetime
    expires_at: datetime | None
    undone_at: datetime | None
    status: Literal["available", "undone", "closed"]


@dataclass(frozen=True, slots=True)
class OperationHistory:
    items: tuple[OperationRecord, ...]
    total: int
    actions: tuple[str, ...]
    own_only: bool


@dataclass(frozen=True, slots=True)
class TrashedBook:
    id: str
    title: str | None
    author: str | None
    library_name: str
    updated_at: datetime


@dataclass(frozen=True, slots=True)
class TrashPage:
    items: tuple[TrashedBook, ...]
    total: int


class MaintenanceStore(Protocol):
    context: AuthorizationContext

    def indexes(self, library_id: str | None) -> tuple[LibraryIndex, ...]: ...
    def check_index(self, library_id: str, after: str | None) -> SearchIndexCheck: ...
    def repair_index(
        self, library_id: str, book_ids: tuple[str, ...], now: datetime
    ) -> int: ...
    def history(
        self,
        search: str,
        action: str | None,
        status: HistoryFilter,
        offset: int,
        limit: int,
        now: datetime,
    ) -> OperationHistory: ...
    def trash(
        self,
        library_id: str | None,
        search: str,
        offset: int,
        limit: int,
    ) -> TrashPage: ...
    def change_visibility(
        self,
        book_ids: tuple[str, ...],
        action: TrashAction,
        now: datetime,
    ) -> None: ...


@dataclass(frozen=True, slots=True)
class AdminMaintenance:
    store: MaintenanceStore
    uow: LibraryManagementUnitOfWork
    clock: Callable[[], datetime]

    def __post_init__(self) -> None:
        if not self.store.context.can_manage_system:
            raise PermissionError("Library maintenance requires system management")

    def indexes(self, library_id: str | None) -> tuple[LibraryIndex, ...]:
        return self.store.indexes(library_id)

    def check_index(self, library_id: str, after: str | None) -> SearchIndexCheck:
        return self.store.check_index(library_id, after)

    def repair_index(self, library_id: str, book_ids: tuple[str, ...]) -> int:
        if not library_id or not 1 <= len(book_ids) <= 100:
            raise IndexUnavailable
        with management_edit(self.uow):
            return self.store.repair_index(library_id, book_ids, self.clock())

    def history(
        self,
        search: str,
        action: str | None,
        status: HistoryFilter,
        page: int,
        page_size: int,
    ) -> OperationHistory:
        return self.store.history(
            search.strip(),
            action,
            status,
            (page - 1) * page_size,
            page_size,
            self.clock(),
        )

    def trash(
        self,
        library_id: str | None,
        search: str,
        page: int,
        page_size: int,
    ) -> TrashPage:
        return self.store.trash(
            library_id, search.strip(), (page - 1) * page_size, page_size
        )

    def change_visibility(self, book_ids: tuple[str, ...], action: TrashAction) -> int:
        if (
            action not in ("trash", "restore")
            or not 1 <= len(book_ids) <= 500
            or len(set(book_ids)) != len(book_ids)
        ):
            raise StaleTrashSelection
        with management_edit(self.uow):
            self.store.change_visibility(book_ids, action, self.clock())
        return len(book_ids)
