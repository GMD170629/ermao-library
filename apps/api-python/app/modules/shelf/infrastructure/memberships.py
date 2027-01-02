"""SQLAlchemy adapter for the public Shelf Book-membership capability."""

from __future__ import annotations

from collections.abc import Callable
from datetime import datetime
from functools import partial

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.core.sql_batches import sqlite_parameter_chunks
from app.models.shelf import Shelf, ShelfBook
from app.modules.shelf.application.memberships import ShelfBookMembershipPort
from app.modules.shelf.infrastructure import shelves


class SqlAlchemyShelfBookMembership(ShelfBookMembershipPort):
    """Persist static-shelf Book links without owning the transaction."""

    def __init__(self, db: Session) -> None:
        self._db = db

    def owns_static_shelves(self, *, user_id: str, shelf_ids: tuple[str, ...]) -> bool:
        for chunk in sqlite_parameter_chunks(
            shelf_ids, parameters_per_row=1, fixed_parameters=2
        ):
            owned = self._db.scalar(
                select(func.count())
                .select_from(Shelf)
                .where(
                    Shelf.id.in_(chunk),
                    Shelf.owner_user_id == user_id,
                    Shelf.kind == "STATIC",
                )
            )
            if owned != len(chunk):
                return False
        return bool(shelf_ids)

    def existing_book_ids(
        self, *, shelf_id: str, book_ids: tuple[str, ...]
    ) -> tuple[str, ...]:
        return tuple(
            self._db.scalars(
                select(ShelfBook.book_id)
                .where(ShelfBook.shelf_id == shelf_id, ShelfBook.book_id.in_(book_ids))
                .order_by(ShelfBook.book_id)
            )
        )

    def add_books(
        self,
        *,
        shelf_id: str,
        book_ids: tuple[str, ...],
        now: datetime,
    ) -> int:
        additions = shelves.prepare_shelf_additions(
            links=tuple((shelf_id, book_id) for book_id in book_ids),
            now=now,
        )
        return shelves.apply_shelf_links(self._db, additions)

    def remove_books(
        self,
        *,
        shelf_id: str,
        book_ids: tuple[str, ...],
    ) -> int:
        removals = shelves.prepare_shelf_removals(
            scope=ShelfBook.shelf_id == shelf_id,
            member=ShelfBook.book_id,
            ids=book_ids,
        )
        return shelves.apply_shelf_links(self._db, removals)

    def prepare_book_shelf_edit(
        self,
        *,
        book_id: str,
        add_shelf_ids: tuple[str, ...],
        remove_shelf_ids: tuple[str, ...],
        now: datetime,
    ) -> Callable[[], int]:
        additions = shelves.prepare_shelf_additions(
            links=tuple((shelf_id, book_id) for shelf_id in add_shelf_ids),
            now=now,
        )
        removals = shelves.prepare_shelf_removals(
            scope=ShelfBook.book_id == book_id,
            member=ShelfBook.shelf_id,
            ids=remove_shelf_ids,
        )
        return partial(shelves.apply_shelf_links, self._db, additions + removals)


__all__ = ["SqlAlchemyShelfBookMembership"]
