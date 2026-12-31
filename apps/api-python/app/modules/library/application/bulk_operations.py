"""Application commands for auditable multi-Book operations."""

from __future__ import annotations

from collections.abc import Callable, Mapping
from dataclasses import dataclass
from datetime import UTC, datetime
from typing import Literal, Protocol, TypeVar

from app.contracts.mutation_receipt import MutationReceipt
from app.core.authorization import AuthorizationContext
from app.core.exception_diagnostics import capture_exception
from app.modules.library.application.resource_commands import OperationSummary
from app.modules.shelf.public import ShelfBookMembershipPort

BulkFindReplaceField = Literal[
    "title",
    "author",
    "description",
    "seriesName",
    "tags",
    "resourceTitle",
]
BulkCoverAction = Literal["crop", "regenerate", "compress", "replace"]


@dataclass(frozen=True, slots=True)
class BulkMetadataCommand:
    context: AuthorizationContext
    book_ids: tuple[str, ...]
    fields: Mapping[str, str]
    add_tags: tuple[str, ...]
    remove_tags: tuple[str, ...]
    protected_overrides: frozenset[str] | None = None


@dataclass(frozen=True, slots=True)
class BulkFindReplaceCommand:
    context: AuthorizationContext
    book_ids: tuple[str, ...]
    field: BulkFindReplaceField
    find: str
    replacement: str
    regex: bool
    case_sensitive: bool
    start_number: int


@dataclass(frozen=True, slots=True)
class BulkShelfMembershipCommand:
    context: AuthorizationContext
    book_ids: tuple[str, ...]
    shelf_id: str
    membership: Literal["ADD", "REMOVE"]


@dataclass(frozen=True, slots=True)
class BookShelfChanges:
    context: AuthorizationContext
    book_id: str
    add_shelf_ids: tuple[str, ...]
    remove_shelf_ids: tuple[str, ...]


@dataclass(frozen=True, slots=True)
class BulkReadingStatusCommand:
    context: AuthorizationContext
    book_ids: tuple[str, ...]
    status: Literal["UNREAD", "FINISHED"]


@dataclass(frozen=True, slots=True)
class BulkCoverCommand:
    context: AuthorizationContext
    book_ids: tuple[str, ...]
    action: BulkCoverAction
    ratio: str
    quality: int
    max_dimension: int
    cover_content: bytes | None


@dataclass(frozen=True, slots=True)
class FindReplacePreviewItem:
    book_id: str
    title: str
    before: str | tuple[str, ...]
    after: str | tuple[str, ...]
    resource_id: str | None = None


@dataclass(frozen=True, slots=True)
class FindReplacePreview:
    changed_books: int
    changed_values: int
    items: tuple[FindReplacePreviewItem, ...]


@dataclass(frozen=True, slots=True)
class BulkBookOperationResult:
    updated: int
    changed_values: int
    operation: OperationSummary


@dataclass(frozen=True, slots=True)
class BulkCoverSkipped:
    book_id: str
    reason: str


@dataclass(frozen=True, slots=True)
class BulkCoverResult:
    updated: int
    skipped: tuple[BulkCoverSkipped, ...]
    operation: OperationSummary


@dataclass(frozen=True, slots=True)
class PreparedBulkCoverResult:
    outcome: BulkCoverResult
    completion_token: object


class BulkBookOperationPort(Protocol):
    def accessible_book_ids(
        self,
        *,
        context: AuthorizationContext,
        book_ids: tuple[str, ...],
    ) -> tuple[str, ...]: ...

    def update_metadata(
        self, command: BulkMetadataCommand
    ) -> BulkBookOperationResult: ...

    def preview_find_replace(
        self, command: BulkFindReplaceCommand
    ) -> FindReplacePreview: ...

    def apply_find_replace(
        self, command: BulkFindReplaceCommand
    ) -> BulkBookOperationResult: ...

    def record_shelf_membership(
        self,
        command: BulkShelfMembershipCommand,
        *,
        existing: tuple[str, ...],
        updated: int,
        now: datetime,
    ) -> BulkBookOperationResult: ...

    def begin_book_shelf_edit(self, command: BookShelfChanges, now: datetime) -> None: ...

    def update_reading_status(
        self, command: BulkReadingStatusCommand
    ) -> BulkBookOperationResult: ...

    def prepare_covers(self, command: BulkCoverCommand) -> PreparedBulkCoverResult: ...

    def persist_covers(self, prepared: PreparedBulkCoverResult) -> None: ...

    def complete_covers(self, prepared: PreparedBulkCoverResult) -> None: ...

    def revert_covers(self, prepared: PreparedBulkCoverResult) -> None: ...


class BulkBookOperationUnitOfWork(Protocol):
    def commit(self) -> None: ...

    def rollback(self) -> None: ...


class BulkCoverRegenerator(Protocol):
    def execute(self, command: BulkCoverCommand) -> BulkCoverResult: ...


class InvalidBulkBookOperationError(Exception):
    """The requested batch action is malformed or violates a domain policy."""


class BulkBookAccessError(Exception):
    """At least one selected Book is not visible to the current actor."""


class BulkBookAuthorizationError(Exception):
    """The actor lacks system-management permission for a metadata action."""


def _validate_selection(
    port: BulkBookOperationPort,
    *,
    context: AuthorizationContext,
    book_ids: tuple[str, ...],
) -> None:
    if not book_ids:
        raise InvalidBulkBookOperationError("BOOK_SELECTION_REQUIRED")
    if len(book_ids) > 500:
        raise InvalidBulkBookOperationError("BOOK_SELECTION_TOO_LARGE")
    if len(set(book_ids)) != len(book_ids):
        raise InvalidBulkBookOperationError("DUPLICATE_BOOK_IDS")
    if port.accessible_book_ids(context=context, book_ids=book_ids) != book_ids:
        raise BulkBookAccessError


_Result = TypeVar("_Result")


def _execute(
    unit_of_work: BulkBookOperationUnitOfWork,
    callback: Callable[[], _Result],
) -> _Result:
    try:
        result = callback()
        unit_of_work.commit()
        return result
    except Exception as _caught_error:
        capture_exception(_caught_error)
        unit_of_work.rollback()
        raise


class ExecuteBulkMetadata:
    def __init__(
        self, port: BulkBookOperationPort, unit_of_work: BulkBookOperationUnitOfWork
    ) -> None:
        self._port = port
        self._unit_of_work = unit_of_work

    def execute(
        self,
        command: BulkMetadataCommand,
        *,
        receipt: MutationReceipt[BulkBookOperationResult] | None = None,
    ) -> BulkBookOperationResult:
        _validate_selection(
            self._port, context=command.context, book_ids=command.book_ids
        )
        if not command.context.can_manage_system:
            raise BulkBookAuthorizationError
        if set(command.fields) - {"author", "seriesName"}:
            raise InvalidBulkBookOperationError("UNSUPPORTED_METADATA_FIELD")
        if not command.fields and not command.add_tags and not command.remove_tags:
            raise InvalidBulkBookOperationError("EMPTY_METADATA_CHANGE")
        try:
            result = self._port.update_metadata(command)
            if receipt is not None:
                receipt.complete(result)
            self._unit_of_work.commit()
        except Exception as _caught_error:
            capture_exception(_caught_error)
            self._unit_of_work.rollback()
            raise
        return result


class PreviewBulkFindReplace:
    def __init__(self, port: BulkBookOperationPort) -> None:
        self._port = port

    def execute(self, command: BulkFindReplaceCommand) -> FindReplacePreview:
        _validate_selection(
            self._port, context=command.context, book_ids=command.book_ids
        )
        if not command.context.can_manage_system:
            raise BulkBookAuthorizationError
        if not command.find:
            raise InvalidBulkBookOperationError("FIND_TEXT_REQUIRED")
        return self._port.preview_find_replace(command)


class ExecuteBulkFindReplace:
    def __init__(
        self, port: BulkBookOperationPort, unit_of_work: BulkBookOperationUnitOfWork
    ) -> None:
        self._port = port
        self._unit_of_work = unit_of_work

    def execute(self, command: BulkFindReplaceCommand) -> BulkBookOperationResult:
        PreviewBulkFindReplace(self._port).execute(command)
        return _execute(
            self._unit_of_work,
            lambda: self._port.apply_find_replace(command),
        )


class ExecuteBulkShelfMembership:
    def __init__(
        self,
        port: BulkBookOperationPort,
        unit_of_work: BulkBookOperationUnitOfWork,
        memberships: ShelfBookMembershipPort,
    ) -> None:
        self._port = port
        self._unit_of_work = unit_of_work
        self._memberships = memberships

    def _require_static_shelves(self, user_id: str, shelf_ids: tuple[str, ...]) -> None:
        if not self._memberships.owns_static_shelves(user_id=user_id, shelf_ids=shelf_ids):
            raise InvalidBulkBookOperationError("STATIC_SHELF_REQUIRED")

    def for_book(self, changes: BookShelfChanges) -> int:
        shelf_ids = changes.add_shelf_ids + changes.remove_shelf_ids
        if not shelf_ids or any(not item.strip() for item in shelf_ids):
            raise InvalidBulkBookOperationError("SHELF_REQUIRED")
        if len(shelf_ids) != len(set(shelf_ids)):
            raise InvalidBulkBookOperationError("DUPLICATE_SHELF_IDS")
        _validate_selection(
            self._port, context=changes.context, book_ids=(changes.book_id,)
        )
        # This standalone edit has no pending mutation receipt. End the request
        # read before preparing the audit write and acquiring the writer.
        self._unit_of_work.rollback()
        try:
            now = datetime.now(UTC)
            apply_changes = self._memberships.prepare_book_shelf_edit(
                book_id=changes.book_id,
                add_shelf_ids=changes.add_shelf_ids,
                remove_shelf_ids=changes.remove_shelf_ids,
                now=now,
            )
            self._port.begin_book_shelf_edit(changes, now)
            self._require_static_shelves(changes.context.user_id, shelf_ids)
            updated = apply_changes()
            if updated:
                self._unit_of_work.commit()
            else:
                # A replay after a lost response must not duplicate history.
                self._unit_of_work.rollback()
            return updated
        except Exception as error:
            capture_exception(error)
            self._unit_of_work.rollback()
            raise

    def execute(
        self,
        command: BulkShelfMembershipCommand,
        *,
        receipt: MutationReceipt[BulkBookOperationResult] | None = None,
    ) -> BulkBookOperationResult:
        _validate_selection(
            self._port, context=command.context, book_ids=command.book_ids
        )
        if not command.shelf_id:
            raise InvalidBulkBookOperationError("SHELF_REQUIRED")

        def save() -> BulkBookOperationResult:
            self._require_static_shelves(command.context.user_id, (command.shelf_id,))
            existing = self._memberships.existing_book_ids(
                shelf_id=command.shelf_id, book_ids=command.book_ids
            )
            now = datetime.now(UTC)
            if command.membership == "ADD":
                linked = set(existing)
                updated = self._memberships.add_books(
                    shelf_id=command.shelf_id,
                    book_ids=tuple(book_id for book_id in command.book_ids if book_id not in linked),
                    now=now,
                )
            else:
                updated = self._memberships.remove_books(
                    shelf_id=command.shelf_id, book_ids=existing
                )
            result = self._port.record_shelf_membership(
                command, existing=existing, updated=updated, now=now
            )
            if receipt is not None:
                receipt.complete(result)
            return result

        return _execute(self._unit_of_work, save)


class ExecuteBulkReadingStatus:
    def __init__(
        self, port: BulkBookOperationPort, unit_of_work: BulkBookOperationUnitOfWork
    ) -> None:
        self._port = port
        self._unit_of_work = unit_of_work

    def execute(self, command: BulkReadingStatusCommand) -> BulkBookOperationResult:
        _validate_selection(
            self._port, context=command.context, book_ids=command.book_ids
        )
        return _execute(
            self._unit_of_work,
            lambda: self._port.update_reading_status(command),
        )


class ExecuteBulkCovers:
    def __init__(
        self,
        port: BulkBookOperationPort,
        unit_of_work: BulkBookOperationUnitOfWork,
        regenerator: BulkCoverRegenerator,
    ) -> None:
        self._port = port
        self._unit_of_work = unit_of_work
        self._regenerator = regenerator

    def execute(self, command: BulkCoverCommand) -> BulkCoverResult:
        _validate_selection(
            self._port, context=command.context, book_ids=command.book_ids
        )
        if not command.context.can_manage_system:
            raise BulkBookAuthorizationError
        if command.action == "crop" and command.ratio not in {"2:3", "3:4", "1:1"}:
            raise InvalidBulkBookOperationError("INVALID_COVER_RATIO")
        if command.action == "replace" and command.cover_content is None:
            raise InvalidBulkBookOperationError("COVER_FILE_REQUIRED")
        if command.action != "replace" and command.cover_content is not None:
            raise InvalidBulkBookOperationError("UNEXPECTED_COVER_FILE")
        if command.action == "regenerate":
            return self._regenerator.execute(command)
        prepared: PreparedBulkCoverResult | None = None
        try:
            prepared = self._port.prepare_covers(command)
            self._port.persist_covers(prepared)
            self._unit_of_work.commit()
        except Exception as _caught_error:
            capture_exception(_caught_error)
            self._unit_of_work.rollback()
            if prepared is not None:
                self._port.revert_covers(prepared)
            raise
        self._port.complete_covers(prepared)
        return prepared.outcome


__all__ = [
    "BookShelfChanges",
    "BulkBookAccessError",
    "BulkBookAuthorizationError",
    "BulkBookOperationPort",
    "BulkBookOperationResult",
    "BulkCoverAction",
    "BulkCoverCommand",
    "BulkCoverRegenerator",
    "BulkCoverResult",
    "BulkCoverSkipped",
    "BulkFindReplaceCommand",
    "BulkFindReplaceField",
    "BulkMetadataCommand",
    "BulkReadingStatusCommand",
    "BulkShelfMembershipCommand",
    "ExecuteBulkCovers",
    "ExecuteBulkFindReplace",
    "ExecuteBulkMetadata",
    "ExecuteBulkReadingStatus",
    "ExecuteBulkShelfMembership",
    "FindReplacePreview",
    "FindReplacePreviewItem",
    "InvalidBulkBookOperationError",
    "PreparedBulkCoverResult",
    "PreviewBulkFindReplace",
]
