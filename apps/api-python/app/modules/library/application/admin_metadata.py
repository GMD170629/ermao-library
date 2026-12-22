"""Manager use cases for shared library metadata and book-level field values."""

from dataclasses import dataclass
from datetime import datetime
from typing import Literal, Protocol

from app.core.authorization import AuthorizationContext
from app.modules.library.application.management_commands import (
    LibraryManagementUnitOfWork,
    management_edit,
)
from app.modules.library.domain.custom_fields import (
    FieldKind,
    FieldName,
    InvalidFieldValue,
    canonical_value,
)
from app.modules.library.domain.facets import MetadataOrder

FieldFilter = Literal["all", "filled", "empty", "true", "false"]


class MetadataChanged(ValueError):
    """The submitted selection no longer matches the visible catalog."""


class FieldNameTaken(ValueError):
    """Another field has the same normalized name."""


class FieldUnavailable(ValueError):
    """The requested definition does not exist."""


class FieldDefinitionDenied(PermissionError):
    """Only administrators can change shared definitions."""


@dataclass(frozen=True, slots=True)
class CustomField:
    id: str
    name: str
    kind: FieldKind
    revision: int
    filled: int


@dataclass(frozen=True, slots=True)
class FieldBook:
    id: str
    title: str
    author: str | None
    library_name: str
    value: str | None


@dataclass(frozen=True, slots=True)
class FieldBooks:
    field: CustomField
    items: tuple[FieldBook, ...]
    total: int


class FieldStore(Protocol):
    context: AuthorizationContext

    def fields(
        self, search: str, offset: int, limit: int
    ) -> tuple[tuple[CustomField, ...], int]: ...
    def field(self, field_id: str) -> CustomField | None: ...
    def books(
        self,
        field_id: str,
        library_id: str | None,
        search: str,
        value_search: str,
        status: FieldFilter,
        offset: int,
        limit: int,
    ) -> tuple[tuple[FieldBook, ...], int]: ...
    def create(self, name: FieldName, kind: FieldKind) -> str: ...
    def rename(self, field_id: str, revision: int, name: FieldName) -> None: ...
    def remove(self, field_id: str, revision: int, filled: int) -> None: ...
    def reserve(self, field_id: str, revision: int) -> FieldKind: ...
    def save_values(
        self,
        field_id: str,
        book_ids: tuple[str, ...],
        value: str | None,
    ) -> None: ...


@dataclass(frozen=True, slots=True)
class AdminFields:
    store: FieldStore
    uow: LibraryManagementUnitOfWork

    def __post_init__(self) -> None:
        if not self.store.context.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def _require_admin(self) -> None:
        if not self.store.context.is_admin:
            raise FieldDefinitionDenied

    def fields(
        self, search: str, page: int, size: int
    ) -> tuple[tuple[CustomField, ...], int]:
        return self.store.fields(search.strip(), (page - 1) * size, size)

    def books(
        self,
        field_id: str,
        library_id: str | None,
        search: str,
        status: FieldFilter,
        page: int,
        size: int,
    ) -> FieldBooks:
        field = self.store.field(field_id)
        if field is None:
            raise FieldUnavailable
        search = search.strip()
        value_search = search
        if field.kind == "BOOLEAN":
            value_search = {
                "是": "true",
                "否": "false",
                "yes": "true",
                "no": "false",
            }.get(search.casefold(), search)
        elif status in ("true", "false"):
            return FieldBooks(field, (), 0)
        items, total = self.store.books(
            field_id, library_id, search, value_search, status, (page - 1) * size, size
        )
        return FieldBooks(field, items, total)

    def create(self, name: str, kind: FieldKind) -> str:
        self._require_admin()
        with management_edit(self.uow):
            return self.store.create(FieldName.parse(name), kind)

    def rename(self, field_id: str, revision: int, name: str) -> None:
        self._require_admin()
        with management_edit(self.uow):
            self.store.rename(field_id, revision, FieldName.parse(name))

    def remove(self, field_id: str, revision: int, filled: int) -> None:
        self._require_admin()
        with management_edit(self.uow):
            self.store.remove(field_id, revision, filled)

    def set_values(
        self, field_id: str, revision: int, book_ids: tuple[str, ...], value: str | None
    ) -> None:
        if not book_ids or len(book_ids) > 500 or len(set(book_ids)) != len(book_ids):
            raise InvalidFieldValue
        with management_edit(self.uow):
            kind = self.store.reserve(field_id, revision)
            self.store.save_values(field_id, book_ids, canonical_value(kind, value))


@dataclass(frozen=True, slots=True)
class Publisher:
    name: str
    books: int
    resources: int
    updated_at: datetime


@dataclass(frozen=True, slots=True)
class PublisherResource:
    id: str
    book_id: str
    book_title: str | None
    title: str
    library_name: str
    format: str
    isbn: str | None
    updated_at: datetime


@dataclass(frozen=True, slots=True)
class PublisherSelection:
    name: str
    resources: int
    updated_at: datetime


class PublisherStore(Protocol):
    context: AuthorizationContext

    def publishers(
        self,
        library_id: str | None,
        search: str,
        order: MetadataOrder,
        offset: int,
        limit: int,
    ) -> tuple[tuple[Publisher, ...], int]: ...
    def resources(
        self, library_id: str | None, name: str, offset: int, limit: int
    ) -> tuple[tuple[PublisherResource, ...], int]: ...
    def replace(
        self,
        library_id: str | None,
        selection: tuple[PublisherSelection, ...],
        resource_id: str | None,
        name: str | None,
    ) -> int: ...


@dataclass(frozen=True, slots=True)
class AdminPublishers:
    store: PublisherStore
    uow: LibraryManagementUnitOfWork

    def __post_init__(self) -> None:
        if not self.store.context.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def publishers(
        self,
        library_id: str | None,
        search: str,
        order: MetadataOrder,
        page: int,
        size: int,
    ) -> tuple[tuple[Publisher, ...], int]:
        return self.store.publishers(
            library_id, search.strip(), order, (page - 1) * size, size
        )

    def resources(
        self, library_id: str | None, name: str, page: int, size: int
    ) -> tuple[tuple[PublisherResource, ...], int]:
        return self.store.resources(library_id, name, (page - 1) * size, size)

    def replace(
        self,
        library_id: str | None,
        selection: tuple[PublisherSelection, ...],
        resource_id: str | None,
        name: str | None,
    ) -> int:
        sources = {item.name for item in selection}
        replacement = name.strip() if name is not None else None
        if (
            not sources
            or len(sources) != len(selection)
            or len(selection) > 50
            or replacement == ""
            or replacement in sources
            or any(not item.name.strip() or item.resources < 1 for item in selection)
            or (
                resource_id is not None
                and (len(selection) != 1 or selection[0].resources != 1)
            )
        ):
            raise InvalidFieldValue
        with management_edit(self.uow):
            return self.store.replace(library_id, selection, resource_id, replacement)
