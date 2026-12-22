"""Read-only, manager-scoped catalog inspection. No changes to Book identity."""

from dataclasses import dataclass
from datetime import datetime
from typing import Literal, Protocol, TypeVar

from app.core.authorization import AuthorizationContext

ResourceFilter = Literal["all", "readable", "ready", "pending", "failed", "disabled"]
ResourceOrder = Literal["recent", "path", "largest"]
T = TypeVar("T")


@dataclass(frozen=True, slots=True)
class EditionGroup:
    key: str
    title: str
    books: int
    libraries: int
    author: str | None
    authors: int


@dataclass(frozen=True, slots=True)
class EditionResource:
    title: str | None
    format: str
    publisher: str | None
    isbn: str | None
    published: str | None
    language: str | None
    pages: int | None


@dataclass(frozen=True, slots=True)
class Edition:
    id: str
    title: str
    author: str | None
    library_name: str
    path: str
    series_name: str | None
    series_index: float | None
    imported_at: datetime
    ready: int
    resources: tuple[EditionResource, ...]


@dataclass(frozen=True, slots=True)
class ResourceQuery:
    library_id: str | None
    book_id: str | None
    search: str
    format: str | None
    state: ResourceFilter
    order: ResourceOrder
    source_node_id: str | None = None


@dataclass(frozen=True, slots=True)
class CatalogResource:
    id: str
    book_id: str
    book_title: str | None
    library_name: str
    title: str | None
    format: str
    path: str
    enabled: bool
    state: str
    files: int
    failed_files: int
    size_bytes: int | None


@dataclass(frozen=True, slots=True)
class CatalogAsset:
    id: str
    path: str
    size_bytes: int | None
    role: str
    state: str
    can_download: bool


class InvalidEditionSelection(ValueError):
    """Choose one title group or one to four distinct Book IDs."""


class CatalogReader(Protocol):
    context: AuthorizationContext

    def groups(
        self, library_id: str | None, search: str, offset: int, limit: int
    ) -> tuple[EditionGroup, ...]: ...
    def editions(
        self,
        library_id: str | None,
        key: str | None,
        ids: tuple[str, ...],
        offset: int,
        limit: int,
    ) -> tuple[Edition, ...]: ...
    def formats(
        self,
        library_id: str | None,
        book_id: str | None,
        source_node_id: str | None = None,
    ) -> tuple[str, ...]: ...
    def resources(
        self, query: ResourceQuery, offset: int, limit: int
    ) -> tuple[CatalogResource, ...]: ...
    def assets(
        self, resource_id: str, offset: int, limit: int
    ) -> tuple[CatalogAsset, ...]: ...


def _page(rows: tuple[T, ...], size: int) -> tuple[tuple[T, ...], bool]:
    return rows[:size], len(rows) > size


@dataclass(frozen=True, slots=True)
class AdminCatalog:
    reader: CatalogReader

    def __post_init__(self) -> None:
        if not self.reader.context.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def groups(
        self, library_id: str | None, search: str, page: int
    ) -> tuple[tuple[EditionGroup, ...], bool]:
        return _page(
            self.reader.groups(library_id, search.strip(), (page - 1) * 12, 13), 12
        )

    def editions(
        self, library_id: str | None, key: str | None, ids: tuple[str, ...], page: int
    ) -> tuple[tuple[Edition, ...], bool]:
        # Manual comparison may include distinct titles. Never widen an empty
        # or ambiguous selection to the entire catalog.
        if bool(key) == bool(ids) or len(ids) > 4 or len(ids) != len(set(ids)):
            raise InvalidEditionSelection("INVALID_EDITION_SELECTION")
        return _page(self.reader.editions(library_id, key, ids, (page - 1) * 4, 5), 4)

    def formats(
        self,
        library_id: str | None,
        book_id: str | None,
        source_node_id: str | None = None,
    ) -> tuple[str, ...]:
        return self.reader.formats(library_id, book_id, source_node_id)

    def resources(
        self, query: ResourceQuery, page: int, size: int
    ) -> tuple[tuple[CatalogResource, ...], bool]:
        return _page(self.reader.resources(query, (page - 1) * size, size + 1), size)

    def assets(
        self, resource_id: str, page: int
    ) -> tuple[tuple[CatalogAsset, ...], bool]:
        return _page(self.reader.assets(resource_id, (page - 1) * 20, 21), 20)
