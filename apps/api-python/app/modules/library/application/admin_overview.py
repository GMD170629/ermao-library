"""Read-only views over the libraries a system manager can actually access."""

from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timedelta
from typing import Literal, Protocol

from app.core.authorization import AuthorizationContext

ChangeFilter = Literal["all", "added", "metadata", "scan"]
ChangeKind = Literal["added", "metadata", "scanned", "scan_failed"]
IssueKind = Literal["import", "review", "unreadable", "author", "cover"]


@dataclass(frozen=True, slots=True)
class FormatCount:
    format: str
    count: int


@dataclass(frozen=True, slots=True)
class LibrarySummary:
    id: str
    name: str
    enabled: bool
    mode: str
    books: int
    added: int
    formats: tuple[FormatCount, ...]
    scan_task_id: str | None
    last_scan: datetime | None
    scan_state: str | None


@dataclass(frozen=True, slots=True)
class LibraryChange:
    kind: ChangeKind
    id: str
    library_name: str
    at: datetime
    title: str | None
    author: str | None


@dataclass(frozen=True, slots=True)
class IssueCounts:
    failed: int
    review: int
    unreadable: int
    author: int
    cover: int


@dataclass(frozen=True, slots=True)
class IssueItem:
    id: str
    library_name: str
    title: str | None
    at: datetime


@dataclass(frozen=True, slots=True)
class LibraryFiles:
    id: str
    name: str
    root: str
    files: int
    size_bytes: int


@dataclass(frozen=True, slots=True)
class DiskSpace:
    total_bytes: int
    free_bytes: int


@dataclass(frozen=True, slots=True)
class LibraryStorage:
    id: str
    name: str
    files: int
    size_bytes: int
    disk: DiskSpace | None


class OverviewReader(Protocol):
    context: AuthorizationContext

    def summary(self, since: datetime) -> tuple[LibrarySummary, ...]: ...
    def changes(
        self,
        library_id: str | None,
        kind: ChangeFilter,
        since: datetime | None,
        offset: int,
        limit: int,
    ) -> tuple[LibraryChange, ...]: ...
    def issue_counts(self, library_id: str | None) -> IssueCounts: ...
    def issue_items(
        self, library_id: str | None, kind: IssueKind, offset: int, limit: int
    ) -> tuple[IssueItem, ...]: ...
    def files(self) -> tuple[LibraryFiles, ...]: ...


@dataclass(frozen=True, slots=True)
class AdminOverview:
    reader: OverviewReader
    measure: Callable[[str], DiskSpace | None]
    now: Callable[[], datetime]
    release_read: Callable[[], None]

    def __post_init__(self) -> None:
        if not self.reader.context.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def summary(self) -> tuple[LibrarySummary, ...]:
        return self.reader.summary(self.now() - timedelta(days=7))

    def changes(
        self,
        library_id: str | None,
        kind: ChangeFilter,
        days: int,
        page: int,
        size: int,
    ) -> tuple[tuple[LibraryChange, ...], bool]:
        since = self.now() - timedelta(days=days) if days else None
        rows = self.reader.changes(library_id, kind, since, (page - 1) * size, size + 1)
        return rows[:size], len(rows) > size

    def issue_counts(self, library_id: str | None) -> IssueCounts:
        return self.reader.issue_counts(library_id)

    def issue_items(
        self, library_id: str | None, kind: IssueKind, page: int, size: int
    ) -> tuple[tuple[IssueItem, ...], bool]:
        rows = self.reader.issue_items(library_id, kind, (page - 1) * size, size + 1)
        return rows[:size], len(rows) > size

    def storage(self) -> tuple[LibraryStorage, ...]:
        rows = self.reader.files()
        # Finish the database read before accessing potentially slow network mounts.
        self.release_read()
        return tuple(
            LibraryStorage(
                row.id, row.name, row.files, row.size_bytes, self.measure(row.root)
            )
            for row in rows
        )
