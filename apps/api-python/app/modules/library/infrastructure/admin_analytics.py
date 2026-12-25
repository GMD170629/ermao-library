"""Scoped aggregate projections for the management analytics pages."""

from collections import defaultdict
from datetime import datetime
from typing import cast

from sqlalchemy import ColumnElement, case, func, select
from sqlalchemy.orm import Session

from app.core.authorization import AuthorizationContext
from app.models import Library, LibraryBookFacet, LibraryFacet
from app.models import LibraryBook as Book
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryReadableResource as Resource
from app.modules.library.application.admin_analytics import (
    Addition,
    BookCount,
    CollectionStats,
    Ranking,
    ReadingBook,
    ReadingLibrary,
    ReadingState,
    ReadingStats,
)
from app.modules.library.application.admin_overview import FormatCount
from app.modules.library.infrastructure.admin_scope import (
    AdminLibraryScope,
    shared_report,
)
from app.modules.library.infrastructure.book_list import has_readable_resource
from app.modules.library.infrastructure.filter_query import reading_status_predicate
from app.modules.reader.public import ReaderV5LibraryPresentationQueryPort


class SqlAlchemyAdminAnalytics(AdminLibraryScope):
    def __init__(
        self,
        db: Session,
        context: AuthorizationContext,
        reader_queries: ReaderV5LibraryPresentationQueryPort,
    ) -> None:
        super().__init__(db, context)
        self.reader_queries = reader_queries

    @shared_report
    def stats(self, library_id: str | None) -> CollectionStats:
        visible = self._books(library_id)
        libraries = tuple(
            BookCount(key, name, books)
            for key, name, books in self.db.execute(
                select(Library.id, Library.name, func.count())
                .select_from(Book)
                .join(Library, Library.id == Book.library_id)
                .where(visible)
                .group_by(Library.id, Library.name)
                .order_by(func.count().desc(), Library.name, Library.id)
            )
        )
        formats = tuple(
            FormatCount(fmt, count)
            for fmt, count in self.db.execute(
                select(Resource.format, func.count())
                .join(Book, Book.id == Resource.book_id)
                .where(self._readable_resources(library_id))
                .group_by(Resource.format)
                .order_by(func.count().desc(), Resource.format)
            )
        )
        # The book/facet pair is unique. Rank after grouping to keep the response bounded.
        ranked = (
            select(
                LibraryFacet.kind,
                LibraryFacet.id,
                LibraryFacet.name,
                func.count().label("books"),
                func.count().over(partition_by=LibraryFacet.kind).label("total"),
                func.row_number()
                .over(
                    partition_by=LibraryFacet.kind,
                    order_by=(func.count().desc(), LibraryFacet.name, LibraryFacet.id),
                )
                .label("position"),
            )
            .join(LibraryBookFacet, LibraryBookFacet.facet_id == LibraryFacet.id)
            .join(Book, Book.id == LibraryBookFacet.book_id)
            .where(visible, LibraryFacet.kind.in_(("AUTHOR", "SERIES", "TAG")))
            .group_by(LibraryFacet.kind, LibraryFacet.id, LibraryFacet.name)
            .subquery()
        )
        top: dict[str, list[BookCount]] = defaultdict(list)
        totals: dict[str, int] = {}
        for row in self.db.execute(
            select(ranked)
            .where(ranked.c.position <= 8)
            .order_by(ranked.c.kind, ranked.c.position)
        ):
            totals[row.kind] = row.total
            top[row.kind].append(BookCount(row.id, row.name, row.books))

        def ranking(kind: str) -> Ranking:
            return Ranking(totals.get(kind, 0), tuple(top[kind]))

        return CollectionStats(
            libraries, formats, ranking("AUTHOR"), ranking("SERIES"), ranking("TAG")
        )

    def additions(
        self,
        library_id: str | None,
        previous: datetime,
        starts: tuple[datetime, ...],
        until: datetime,
    ) -> dict[int, int]:
        # One scan. -2 is the baseline before both windows, -1 is the prior period.
        bucket = case(
            (Book.created_at < previous, -2),
            *(
                (Book.created_at < start, index - 1)
                for index, start in enumerate(starts)
            ),
            else_=len(starts) - 1,
        ).label("bucket")
        return {
            index: count
            for index, count in self.db.execute(
                select(bucket, func.count())
                .where(self._books(library_id), Book.created_at < until)
                .group_by(bucket)
            )
        }

    def added_books(
        self,
        library_id: str | None,
        start: datetime,
        until: datetime,
        offset: int,
        limit: int,
    ) -> tuple[Addition, ...]:
        rows = self.db.execute(
            select(
                Book.id, Metadata.title, Metadata.author, Library.name, Book.created_at
            )
            .select_from(Book)
            .join(Library, Library.id == Book.library_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(
                self._books(library_id),
                Book.created_at >= start,
                Book.created_at < until,
            )
            .order_by(Book.created_at.desc(), Book.id.desc())
            .offset(offset)
            .limit(limit)
        )
        return tuple(Addition(*row) for row in rows)

    @shared_report
    def reading(
        self,
        library_id: str | None,
        status: ReadingState | None,
        offset: int,
        limit: int,
    ) -> ReadingStats:
        def matches(value: ReadingState) -> ColumnElement[bool]:
            return reading_status_predicate(
                self.context,
                self.context.user_id,
                value,
                reader_queries=self.reader_queries,
            )

        # Evaluate Reader's per-book rules once, even when both totals and a page are requested.
        states = (
            select(
                Book.id,
                Book.library_id,
                Book.created_at,
                case(
                    (matches("UNREAD"), "UNREAD"),
                    (matches("FINISHED"), "FINISHED"),
                    else_="READING",
                ).label("status"),
            )
            .where(self._books(library_id), has_readable_resource(book_id=Book.id))
            .cte()
            .prefix_with("MATERIALIZED")
        )
        totals = (
            select(
                states.c.library_id,
                func.count().filter(states.c.status == "UNREAD").label("unread"),
                func.count().filter(states.c.status == "READING").label("reading"),
                func.count().filter(states.c.status == "FINISHED").label("finished"),
            )
            .group_by(states.c.library_id)
            .subquery()
        )
        latest = cast(
            ColumnElement[datetime | None],
            self.reader_queries.latest_read_at_expression(
                context=self.context,
                user_id=self.context.user_id,
                book_id_expression=states.c.id,
            ),
        )
        # A reset can leave old position data. Do not present it as current reading.
        updated = case((states.c.status != "UNREAD", latest)).label("progress_at")
        page = select(
            states.c.id,
            states.c.library_id,
            states.c.status,
            states.c.created_at,
            updated,
        )
        if status:
            page = page.where(states.c.status == status)
        selected = (
            page.order_by(
                updated.desc(), states.c.created_at.desc(), states.c.id.desc()
            )
            .offset(offset)
            .limit(limit)
            .subquery()
        )
        progress = cast(
            ColumnElement[float | None],
            self.reader_queries.progress_expression(
                context=self.context,
                user_id=self.context.user_id,
                book_id_expression=selected.c.id,
                field="display_percent",
            ),
        )
        rows = self.db.execute(
            select(
                totals,
                selected.c.id,
                Metadata.title,
                Metadata.author,
                Library.name,
                selected.c.status,
                selected.c.progress_at,
                case((selected.c.progress_at.is_not(None), progress)).label("percent"),
            )
            .select_from(totals)
            .join(Library, Library.id == totals.c.library_id)
            .outerjoin(selected, selected.c.library_id == totals.c.library_id)
            .outerjoin(Metadata, Metadata.book_id == selected.c.id)
            .order_by(
                selected.c.progress_at.desc(),
                selected.c.created_at.desc(),
                selected.c.id.desc(),
            )
        ).all()
        libraries = {
            row.library_id: ReadingLibrary(
                row.library_id, row.name, row.unread, row.reading, row.finished
            )
            for row in rows
        }
        return ReadingStats(
            tuple(sorted(libraries.values(), key=lambda row: (row.name, row.id))),
            tuple(
                ReadingBook(
                    row.id,
                    row.title,
                    row.author,
                    row.name,
                    row.status,
                    row.progress_at,
                    row.percent,
                )
                for row in rows
                if row.id is not None
            ),
        )
