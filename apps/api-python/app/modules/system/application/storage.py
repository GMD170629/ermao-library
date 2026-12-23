"""System directory usage and file-only maintenance."""

from dataclasses import dataclass, field, replace
from datetime import UTC, datetime
from threading import Lock
from time import monotonic
from typing import Literal, Protocol

StorageCategory = Literal[
    "program",
    "database",
    "images",
    "cache",
    "logs",
    "updates",
    "uploads",
    "other",
]
CATEGORIES: tuple[StorageCategory, ...] = (
    "program",
    "database",
    "images",
    "cache",
    "logs",
    "updates",
    "uploads",
    "other",
)
CLEANABLE = frozenset({"cache", "logs", "updates", "uploads"})


@dataclass(frozen=True)
class StorageUsage:
    root: str
    sizes: dict[StorageCategory, int]
    sampled_at: datetime = field(default_factory=lambda: datetime.now(UTC))


class StorageFiles(Protocol):
    def usage(self, category: StorageCategory | None = None) -> StorageUsage: ...
    def clear(self, category: StorageCategory) -> None: ...


class StorageManagement:
    """Share a short-lived, per-root summary, never an authorization decision."""

    def __init__(self, files: StorageFiles) -> None:
        self.files = files
        self._lock = Lock()
        self._summary: StorageUsage | None = None
        self._scanned_at = 0.0

    def _category(
        self, category: StorageCategory, previous: StorageUsage | None
    ) -> StorageUsage:
        current = self.files.usage(category)
        if previous is not None:
            # A partial refresh must not extend the lifetime of other categories.
            self._summary = replace(previous, sizes={**previous.sizes, **current.sizes})
        return current

    def usage(
        self,
        *,
        authorized: bool,
        category: StorageCategory | None = None,
        refresh: bool = False,
    ) -> StorageUsage:
        if not authorized:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")
        requested_at = monotonic()
        with self._lock:
            if category is not None:
                return self._category(category, self._summary)
            # Concurrent refreshes share the scan that just completed.
            if self._summary is None or (
                requested_at > self._scanned_at
                and (refresh or requested_at - self._scanned_at >= 60)
            ):
                self._summary = self.files.usage()
                self._scanned_at = monotonic()
            return self._summary

    def clear(self, category: StorageCategory, *, authorized: bool) -> StorageUsage:
        if not authorized:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")
        if category not in CLEANABLE:
            raise ValueError("STORAGE_CATEGORY_READ_ONLY")
        with self._lock:
            # A partial deletion or failed remeasurement must not leave stale sizes.
            previous, self._summary = self._summary, None
            self.files.clear(category)
            return self._category(category, previous)
