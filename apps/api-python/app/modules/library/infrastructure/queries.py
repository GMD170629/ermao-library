from __future__ import annotations

from dataclasses import dataclass

from sqlalchemy import (
    ColumnElement,
    Select,
    and_,
    case,
    exists,
    func,
    literal,
    or_,
    select,
    union,
    union_all,
)
from sqlalchemy.orm import Session, aliased

from app.core.authorization import (
    AuthorizationContext,
    authorization_context,
    book_visibility_predicate,
)
from app.models import (
    LibraryBook,
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
)
from app.models.auth import User
from app.models.shelf import Shelf, ShelfBook
from app.modules.library.application.book_list import BookListQuery
from app.modules.library.application.filter_ast import FilterCondition, FilterExpression
from app.modules.library.application.queries import ShelfBookQuery, SmartShelfCriteria
from app.modules.library.infrastructure.book_list import book_list_order
from app.modules.library.infrastructure.books import book_ids_statement
from app.modules.library.infrastructure.filter_query import (
    compile_filter_expression,
    reading_status_predicate,
)
from app.modules.reader.public import ReaderV5LibraryPresentationQueryPort


@dataclass(frozen=True)
class _ShelfStatements:
    identities: Select[tuple[str]]
    ordered: Select[tuple[str]]


class SqlAlchemyLibraryQueries:
    def __init__(
        self,
        db: Session,
        *,
        reader_queries: ReaderV5LibraryPresentationQueryPort,
    ) -> None:
        self._db = db
        self._reader_queries = reader_queries

    def _matching_statement(
        self,
        criteria: SmartShelfCriteria,
        *,
        user_id: str | None,
    ) -> _ShelfStatements | None:
        user = self._db.get(User, user_id) if user_id else None
        if user_id and user is None:
            return None
        context = authorization_context(self._db, user) if user else None
        if context is None:
            context = AuthorizationContext(
                user_id=user_id or "",
                is_admin=True,
                can_manage_system=True,
                can_view_manual_imports=True,
                library_ids=(),
                authz_version=1,
            )
        return self._smart_members(criteria, context, user_id=user_id)

    def _smart_members(
        self,
        criteria: SmartShelfCriteria,
        context: AuthorizationContext,
        *,
        user_id: str | None,
        display_filter: ColumnElement[bool] | None = None,
    ) -> _ShelfStatements:
        predicates = [
            LibraryBook.visibility_state == "VISIBLE",
            book_visibility_predicate(context),
        ]
        if display_filter is not None and not criteria.included_book_ids:
            predicates.append(display_filter)
        if criteria.search:
            term = f"%{criteria.search.casefold()}%"
            predicates.append(
                exists(
                    select(LibraryBookMetadata.book_id)
                    .correlate(LibraryBook)
                    .where(
                        LibraryBookMetadata.book_id == LibraryBook.id,
                        or_(
                            func.lower(LibraryBookMetadata.title).like(term),
                            func.lower(
                                func.coalesce(LibraryBookMetadata.author, "")
                            ).like(term),
                            func.lower(
                                func.coalesce(LibraryBookMetadata.series_name, "")
                            ).like(term),
                        ),
                    )
                )
            )
        if criteria.statuses:
            status_filters = FilterExpression(
                combinator="ANY",
                conditions=tuple(
                    FilterCondition(
                        field="readingStatus", operator="equals", value=status
                    )
                    for status in criteria.statuses
                ),
            )
            dynamic = compile_filter_expression(
                status_filters,
                context=context,
                user_id=user_id,
                reader_queries=self._reader_queries,
            )
            if dynamic is not None:
                predicates.append(dynamic)
        for tag in criteria.tags:
            link = aliased(LibraryBookFacet)
            facet = aliased(LibraryFacet)
            predicates.append(
                exists(
                    select(link.book_id)
                    .join(facet, facet.id == link.facet_id)
                    .where(
                        link.book_id == LibraryBook.id,
                        facet.kind == "TAG",
                        func.lower(facet.name) == tag.casefold(),
                    )
                )
            )
        if criteria.authors:
            predicates.append(
                exists(
                    select(LibraryBookMetadata.book_id)
                    .correlate(LibraryBook)
                    .where(
                        LibraryBookMetadata.book_id == LibraryBook.id,
                        or_(
                            *(
                                func.lower(
                                    func.coalesce(LibraryBookMetadata.author, "")
                                ).like(f"%{author.casefold()}%")
                                for author in criteria.authors
                            )
                        ),
                    )
                )
            )
        if criteria.filters.conditions:
            dynamic = compile_filter_expression(
                criteria.filters,
                context=context,
                user_id=user_id,
                shelf_owner_user_id=user_id,
                reader_queries=self._reader_queries,
            )
            if dynamic is not None:
                predicates.append(dynamic)
        matched = (
            select(LibraryBook.id)
            .join(LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id)
            .where(and_(*predicates))
            .order_by(LibraryBook.updated_at.desc(), LibraryBook.id.desc())
        )
        # Count in identity order before metadata existence checks. Traversing
        # the date index makes the same narrow metadata key lookup random for
        # every match on a cold mechanical disk.
        count_ids = (
            book_ids_statement(predicates)
            .order_by(LibraryBook.id)
            .cte("smart_shelf_identities")
            .prefix_with("MATERIALIZED")
        )
        count_matches = (
            select(count_ids.c.id)
            .select_from(count_ids)
            .join(
                LibraryBookMetadata,
                LibraryBookMetadata.book_id.between(count_ids.c.id, count_ids.c.id),
            )
        )
        if not criteria.included_book_ids:
            return _ShelfStatements(count_matches, matched)
        # Explicit inclusions follow rule matches, in their supplied order.
        matches = (
            matched.order_by(None)
            .cte("smart_shelf_matches", nesting=True)
            .prefix_with("MATERIALIZED")
        )
        combined = union_all(
            select(
                LibraryBook.id.label("id"),
                literal(0).label("kind"),
                LibraryBook.updated_at.label("updated_at"),
                literal(0).label("ordinal"),
            ).join(matches, matches.c.id == LibraryBook.id),
            select(
                LibraryBook.id.label("id"),
                literal(1).label("kind"),
                literal(None).label("updated_at"),
                case(
                    {
                        book_id: position
                        for position, book_id in enumerate(criteria.included_book_ids)
                    },
                    value=LibraryBook.id,
                ).label("ordinal"),
            ).where(
                LibraryBook.id.in_(criteria.included_book_ids),
                LibraryBook.visibility_state == "VISIBLE",
                book_visibility_predicate(context),
                ~LibraryBook.id.in_(select(matches.c.id)),
            ),
        ).subquery()
        included = select(LibraryBook.id).where(
            LibraryBook.id.in_(criteria.included_book_ids),
            LibraryBook.visibility_state == "VISIBLE",
            book_visibility_predicate(context),
        )
        all_ids = union(count_matches, included).subquery()
        ordered = select(combined.c.id).order_by(
            combined.c.kind,
            combined.c.ordinal,
            combined.c.updated_at.desc(),
            combined.c.id.desc(),
        )
        identities = select(all_ids.c.id)
        if display_filter is not None:
            # This temporary filter also applies to explicit inclusions, even
            # when the saved rules specify a different reading state.
            identities = identities.join(
                LibraryBook, LibraryBook.id == all_ids.c.id
            ).where(display_filter)
            ordered = ordered.join(LibraryBook, LibraryBook.id == combined.c.id).where(
                display_filter
            )
        return _ShelfStatements(identities, ordered)

    def mobile_shelf_members(
        self,
        context: AuthorizationContext,
        smart: list[tuple[str, SmartShelfCriteria]] | None,
        offset: int,
        limit: int,
    ) -> list[tuple[str, str]]:
        """Return only authorized pairs. Each rule uses the same ordered query as shelf detail."""
        if smart is None:
            statement = (
                select(ShelfBook.shelf_id, ShelfBook.book_id)
                .select_from(Shelf)
                .join(ShelfBook, ShelfBook.shelf_id == Shelf.id)
                .join(LibraryBook, LibraryBook.id == ShelfBook.book_id)
                .where(
                    Shelf.owner_user_id == context.user_id,
                    Shelf.kind == "STATIC",
                    book_visibility_predicate(context),
                )
                .order_by(ShelfBook.shelf_id, ShelfBook.created_at, ShelfBook.book_id)
            )
        elif not smart:
            return []
        else:
            parts = []
            for shelf_id, criteria in smart:
                ordered = self._smart_members(
                    criteria, context, user_id=context.user_id
                ).ordered.subquery()
                parts.append(
                    select(
                        literal(shelf_id).label("shelf_id"),
                        ordered.c.id.label("book_id"),
                        func.row_number().over().label("ordinal"),
                    ).select_from(ordered)
                )
            members = union_all(*parts).subquery()
            statement = select(members.c.shelf_id, members.c.book_id).order_by(
                members.c.shelf_id,
                members.c.ordinal,
            )
        return [
            (shelf, book)
            for shelf, book in self._db.execute(statement.offset(offset).limit(limit))
        ]

    def shelf_books(
        self,
        context: AuthorizationContext,
        query: ShelfBookQuery,
    ) -> tuple[list[str], int]:
        filters: list[ColumnElement[bool]] = []
        if query.status:
            filters.append(
                reading_status_predicate(
                    context,
                    context.user_id,
                    query.status,
                    reader_queries=self._reader_queries,
                )
            )
        # Shelf cards require visible books with metadata. A static link or
        # manual inclusion alone doesn't guarantee that a card can be shown.
        if (query.sort or query.status) and (
            isinstance(query.members, str) or query.members.included_book_ids
        ):
            filters.append(
                exists(
                    select(LibraryBookMetadata.book_id)
                    .correlate(LibraryBook)
                    .where(LibraryBookMetadata.book_id == LibraryBook.id)
                )
            )
        if isinstance(query.members, SmartShelfCriteria):
            members = self._smart_members(
                query.members,
                context,
                user_id=context.user_id,
                display_filter=and_(*filters) if filters else None,
            )
        else:
            static = (
                select(LibraryBook.id)
                .join(ShelfBook, ShelfBook.book_id == LibraryBook.id)
                .where(
                    ShelfBook.shelf_id == query.members,
                    book_visibility_predicate(context),
                )
            )
            if filters:
                static = static.where(
                    LibraryBook.visibility_state == "VISIBLE", *filters
                )
            members = _ShelfStatements(
                static,
                static.order_by(ShelfBook.created_at.asc(), ShelfBook.book_id.asc()),
            )
        if query.sort:
            # Order the entire authorized set, not each smart-shelf branch or
            # the contents of a single page. Counts do not need the sort joins.
            ids = members.identities.subquery()
            books = select(LibraryBook.id).join(ids, ids.c.id == LibraryBook.id)
            if query.sort in {"title", "author"}:
                books = books.join(
                    LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id
                )
            order = book_list_order(
                BookListQuery(query.page, query.page_size, sort=query.sort),
                context=context,
                reader_queries=self._reader_queries,
            )
            members = _ShelfStatements(members.identities, books.order_by(*order))
        if query.page_size is None:
            book_ids = list(self._db.scalars(members.ordered))
            return book_ids, len(book_ids)
        return self._page(members, page=query.page, page_size=query.page_size)

    def matching_book_ids(
        self,
        criteria: SmartShelfCriteria,
        *,
        user_id: str | None,
    ) -> list[str]:
        statement = self._matching_statement(criteria, user_id=user_id)
        return (
            list(self._db.scalars(statement.ordered)) if statement is not None else []
        )

    def matching_book_page(
        self,
        criteria: SmartShelfCriteria,
        *,
        user_id: str | None,
        page: int,
        page_size: int,
    ) -> tuple[list[str], int]:
        statement = self._matching_statement(criteria, user_id=user_id)
        if statement is None:
            return [], 0
        return self._page(statement, page=page, page_size=page_size)

    def _page(
        self,
        statement: _ShelfStatements,
        *,
        page: int,
        page_size: int,
    ) -> tuple[list[str], int]:
        total = int(
            self._db.scalar(
                select(func.count()).select_from(
                    statement.identities.order_by(None).subquery()
                )
            )
            or 0
        )
        if not total:
            return [], 0
        ids = list(
            self._db.scalars(
                statement.ordered.limit(page_size).offset((page - 1) * page_size)
            )
        )
        return ids, total
