"""SQLAlchemy read adapter for catalog-visible personal shelves."""

from __future__ import annotations

import json
import logging
from collections.abc import Callable

from sqlalchemy import and_, func, select
from sqlalchemy.orm import Session, aliased

from app.core.authorization import AuthorizationContext, book_visibility_predicate
from app.core.exception_diagnostics import capture_exception, record_exception
from app.models import LibraryBook
from app.models.shelf import Shelf, ShelfBook
from app.modules.shelf.application.catalog import (
    BookShelfMembership,
    CatalogShelf,
    CatalogShelfBookPage,
    CatalogShelfPage,
    ShelfNavigationItem,
)
from app.modules.shelf.infrastructure.models import ShelfCollectionMembership

_NAVIGATION_ORDER = (
    func.coalesce(Shelf.pinned, False).desc(),
    Shelf.updated_at.desc(),
    Shelf.id.asc(),
)


class SqlAlchemyCatalogShelfQueries:
    """Publish static membership and dynamically resolved smart shelves."""

    def __init__(
        self,
        db: Session,
        smart_book_ids: Callable[[object, str], list[str]] | None = None,
    ) -> None:
        self._db = db
        self._smart_book_ids = smart_book_ids

    def list_navigation(self, *, user_id: str) -> tuple[ShelfNavigationItem, ...]:
        rows = self._db.execute(
            select(Shelf.id, Shelf.name, Shelf.kind)
            .where(
                Shelf.owner_user_id == user_id,
            )
            .order_by(*_NAVIGATION_ORDER)
        ).all()
        if not rows:
            return ()
        memberships = self._collection_ids(user_id, [row.id for row in rows])
        return tuple(
            ShelfNavigationItem(
                id=row.id,
                name=row.name,
                kind=str(row.kind or "STATIC").upper(),
                collection_ids=tuple(memberships.get(row.id, ())),
            )
            for row in rows
        )

    def _collection_ids(
        self, user_id: str, shelf_ids: list[str]
    ) -> dict[str, list[str]]:
        collection = aliased(Shelf)
        memberships: dict[str, list[str]] = {}
        for shelf_id, collection_id in self._db.execute(
            select(
                ShelfCollectionMembership.shelf_id,
                ShelfCollectionMembership.collection_id,
            )
            .join(collection, collection.id == ShelfCollectionMembership.collection_id)
            .where(
                ShelfCollectionMembership.shelf_id.in_(shelf_ids),
                collection.owner_user_id == user_id,
            )
            .order_by(
                ShelfCollectionMembership.created_at,
                ShelfCollectionMembership.collection_id,
            )
        ):
            memberships.setdefault(shelf_id, []).append(collection_id)
        return memberships

    def mobile_headers(
        self, user_id: str
    ) -> list[tuple[ShelfNavigationItem, str | None, str]]:
        rows = self._db.execute(
            select(
                Shelf.id, Shelf.name, Shelf.kind, Shelf.description, Shelf.rules_json
            )
            .where(Shelf.owner_user_id == user_id)
            .order_by(*_NAVIGATION_ORDER)
        ).all()
        collections = (
            self._collection_ids(user_id, [row.id for row in rows]) if rows else {}
        )
        return [
            (
                ShelfNavigationItem(
                    row.id,
                    row.name,
                    row.kind.upper(),
                    tuple(collections.get(row.id, ())),
                ),
                row.description,
                row.rules_json,
            )
            for row in rows
        ]

    def editable_memberships(
        self, *, context: AuthorizationContext, book_id: str
    ) -> tuple[BookShelfMembership, ...] | None:
        # Start at the authorized book. The outer join leaves one null shelf for
        # a new user, and no row at all for a missing or inaccessible book.
        rows = self._db.execute(
            select(Shelf.id, Shelf.name, ShelfBook.book_id.is_not(None))
            .select_from(LibraryBook)
            .outerjoin(
                Shelf,
                and_(Shelf.owner_user_id == context.user_id, Shelf.kind == "STATIC"),
            )
            .outerjoin(
                ShelfBook,
                and_(
                    ShelfBook.shelf_id == Shelf.id, ShelfBook.book_id == LibraryBook.id
                ),
            )
            .where(LibraryBook.id == book_id, book_visibility_predicate(context))
            .order_by(*_NAVIGATION_ORDER)
        ).all()
        if not rows:
            return None
        return tuple(
            BookShelfMembership(shelf_id, name, contains_book)
            for shelf_id, name, contains_book in rows
            if shelf_id is not None
        )

    def list_shelves(
        self,
        *,
        context: AuthorizationContext,
        page: int,
        page_size: int,
    ) -> CatalogShelfPage:
        filters = (
            Shelf.owner_user_id == context.user_id,
            Shelf.kind.in_(("STATIC", "SMART")),
        )
        total = int(
            self._db.scalar(select(func.count()).select_from(Shelf).where(*filters))
            or 0
        )
        rows = self._db.scalars(
            select(Shelf)
            .where(*filters)
            .order_by(
                Shelf.pinned.desc(),
                Shelf.updated_at.desc(),
                Shelf.id.asc(),
            )
            .offset((page - 1) * page_size)
            .limit(page_size)
        ).all()
        shelves = tuple(
            CatalogShelf(
                id=shelf.id,
                name=shelf.name,
                description=shelf.description,
                updated_at=shelf.updated_at,
                kind=shelf.kind,
                rules_json=shelf.rules_json or "{}",
            )
            for shelf in rows
        )
        return CatalogShelfPage(
            shelves=shelves,
            total=total,
            page=page,
            page_size=page_size,
            updated_at=max((shelf.updated_at for shelf in shelves), default=None),
        )

    def list_shelf_book_ids(
        self,
        *,
        context: AuthorizationContext,
        shelf_id: str,
        page: int,
        page_size: int,
    ) -> CatalogShelfBookPage | None:
        shelf = self._db.scalar(
            select(Shelf).where(
                Shelf.id == shelf_id,
                Shelf.owner_user_id == context.user_id,
                Shelf.kind.in_(("STATIC", "SMART")),
            )
        )
        if shelf is None:
            return None
        if shelf.kind == "SMART":
            try:
                rules: object = json.loads(shelf.rules_json)
                book_ids = (
                    self._smart_book_ids(rules, context.user_id)
                    if self._smart_book_ids is not None
                    else []
                )
            except (TypeError, ValueError, json.JSONDecodeError) as error:
                capture_exception(error, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "modules.shelf.infrastructure.catalog.list_shelf_book_ids.failed",
                    error,
                )
                book_ids = []
            # Smart rules resolve for the user, while a caller may carry a
            # narrower resource grant. Apply that scope before counts/pagination.
            visible_ids = set(
                self._db.scalars(
                    select(LibraryBook.id).where(
                        LibraryBook.id.in_(book_ids),
                        LibraryBook.visibility_state == "VISIBLE",
                        book_visibility_predicate(context),
                    )
                )
            )
            book_ids = list(
                dict.fromkeys(book_id for book_id in book_ids if book_id in visible_ids)
            )
            start = (page - 1) * page_size
            selected_ids = tuple(book_ids[start : start + page_size])
            catalog_shelf = CatalogShelf(
                id=shelf.id,
                name=shelf.name,
                description=shelf.description,
                updated_at=shelf.updated_at,
                kind=shelf.kind,
                rules_json=shelf.rules_json or "{}",
            )
            return CatalogShelfBookPage(
                shelf=catalog_shelf,
                book_ids=selected_ids,
                total=len(book_ids),
                page=page,
                page_size=page_size,
                updated_at=shelf.updated_at,
            )
        book_filters = (
            ShelfBook.shelf_id == shelf.id,
            LibraryBook.visibility_state == "VISIBLE",
            book_visibility_predicate(context),
        )
        total = int(
            self._db.scalar(
                select(func.count())
                .select_from(ShelfBook)
                .join(LibraryBook, LibraryBook.id == ShelfBook.book_id)
                .where(*book_filters)
            )
            or 0
        )
        rows = self._db.execute(
            select(ShelfBook.book_id, ShelfBook.created_at)
            .join(LibraryBook, LibraryBook.id == ShelfBook.book_id)
            .where(*book_filters)
            .order_by(ShelfBook.created_at.asc(), ShelfBook.book_id.asc())
            .offset((page - 1) * page_size)
            .limit(page_size)
        ).all()
        catalog_shelf = CatalogShelf(
            id=shelf.id,
            name=shelf.name,
            description=shelf.description,
            updated_at=shelf.updated_at,
            kind=shelf.kind,
            rules_json=shelf.rules_json or "{}",
        )
        return CatalogShelfBookPage(
            shelf=catalog_shelf,
            book_ids=tuple(str(row.book_id) for row in rows),
            total=total,
            page=page,
            page_size=page_size,
            updated_at=max([shelf.updated_at] + [row.created_at for row in rows]),
        )
