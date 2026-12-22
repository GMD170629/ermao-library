"""Catalog conditions shared by management lists, overview and diagnostics."""

from sqlalchemy import ColumnElement, Select, and_, exists, func, select

from app.models import Library
from app.models import LibraryBook as Book
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryImportTask as Task
from app.models import LibraryReadableResource as Resource
from app.models import LibraryResourceAsset as Asset
from app.modules.library.application.admin_folders import MANAGER_MOVES
from app.modules.library.application.filter_ast import FilterCondition
from app.modules.library.infrastructure.book_covers import effective_book_cover_exists
from app.modules.library.infrastructure.book_list import has_readable_resource
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveOperation as Move,
)
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveTarget as MoveTarget,
)
from app.modules.library.infrastructure.filter_query import author_matches


def manager_move_scope(
    user_id: str, libraries: Select[tuple[str]]
) -> ColumnElement[bool]:
    """Only the requester may inspect a same-library admin move."""
    return and_(
        Move.user_id == user_id,
        Move.grant_id == MANAGER_MOVES,
        MoveTarget.operation_id == Move.id,
        MoveTarget.ordinal == 0,
        MoveTarget.source_library_id.in_(libraries),
        MoveTarget.destination_library_id == MoveTarget.source_library_id,
    )


def book_problems() -> dict[str, ColumnElement[bool]]:
    return {
        "unreadable": ~has_readable_resource(book_id=Book.id),
        "author": author_matches(FilterCondition("author", "is_empty", None)),
        "cover": ~effective_book_cover_exists(Book.id),
    }


def title_key() -> ColumnElement[str]:
    # Do not remove volume numbers or punctuation when suggesting matches.
    return func.lower(func.trim(Metadata.title))


def failed_asset() -> ColumnElement[bool]:
    return exists(
        select(Asset.id).where(
            Asset.resource_id == Resource.id,
            Asset.import_state == "FAILED",
        )
    )


def latest_scan_id() -> ColumnElement[str]:
    return (
        select(Task.id)
        .where(Task.library_id == Library.id, Task.kind == "SCAN_LIBRARY")
        .order_by(Task.created_at.desc(), Task.id.desc())
        .limit(1)
        .correlate(Library)
        .scalar_subquery()
    )
