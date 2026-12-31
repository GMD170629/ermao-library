from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime
from typing import Protocol

from app.modules.shelf.domain.errors import ShelfCollectionPolicyError
from app.modules.shelf.domain.policies import (
    ShelfKind,
    validate_collection_members,
)


@dataclass(frozen=True)
class ShelfReference:
    id: str
    kind: ShelfKind
    owner_id: str | None


class ShelfBookMembershipPort(Protocol):
    """Personal static-shelf links, in the caller's transaction."""

    def owns_static_shelves(
        self, *, user_id: str, shelf_ids: tuple[str, ...]
    ) -> bool: ...

    def existing_book_ids(
        self, *, shelf_id: str, book_ids: tuple[str, ...]
    ) -> tuple[str, ...]: ...

    def add_books(
        self,
        *,
        shelf_id: str,
        book_ids: tuple[str, ...],
        now: datetime,
    ) -> int: ...

    def remove_books(
        self,
        *,
        shelf_id: str,
        book_ids: tuple[str, ...],
    ) -> int: ...

    def prepare_book_shelf_edit(
        self,
        *,
        book_id: str,
        add_shelf_ids: tuple[str, ...],
        remove_shelf_ids: tuple[str, ...],
        now: datetime,
    ) -> Callable[[], int]:
        """Prepare bounded writes without starting the caller's transaction."""
        ...


def validate_member_replacement(
    *,
    owner_id: str,
    members: tuple[ShelfReference, ...],
) -> None:
    validate_collection_members(
        collection_owner_id=owner_id,
        members=tuple((member.id, member.kind, member.owner_id) for member in members),
    )


def validate_collection_replacement(
    *,
    owner_id: str,
    collections: tuple[ShelfReference, ...],
) -> None:
    if any(
        collection.kind is not ShelfKind.COLLECTION or collection.owner_id != owner_id
        for collection in collections
    ):
        raise ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
