"""SQLAlchemy adapter for Reader-owned Library presentation queries."""

from __future__ import annotations

from collections.abc import Mapping, Sequence
from datetime import datetime
from typing import Literal, cast

from sqlalchemy import (
    ColumnElement,
    and_,
    case,
    exists,
    func,
    literal,
    select,
    union_all,
)
from sqlalchemy.orm import InstrumentedAttribute, Session, aliased
from sqlalchemy.sql.selectable import CTE

from app.core.authorization import (
    AuthorizationContext,
    book_visibility_predicate,
    resource_visibility_predicate,
)
from app.models import (
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
)
from app.modules.reader.application.v5_library_queries import (
    MobileReadingState,
    ReaderContinueReadingView,
    ReaderV5LibraryPresentationQueryPort,
    ReaderV5PresentationView,
    ReaderV5StatusView,
    resource_reading_state,
)
from app.modules.reader.domain.resource_progress import ResourceReadingState
from app.modules.reader.infrastructure.persistence.models import (
    ReaderResourceProgressV5,
    ReaderResourceReadingStatusV5,
)
from app.modules.reader.infrastructure.v5_repository import (
    SqlAlchemyReaderV5Repository,
    decode_stored_presentation,
)


def _presentation_view(row: ReaderResourceProgressV5) -> ReaderV5PresentationView:
    presentation = decode_stored_presentation(row.presentation_json)
    chapter = presentation.chapter
    return ReaderV5PresentationView(
        resource_id=row.resource_id,
        display_percent=float(row.display_percent),
        total_progression=float(row.total_progression),
        current_href=row.current_href,
        chapter_href=row.chapter_href,
        chapter_title=row.chapter_title,
        chapter_index=row.chapter_index,
        chapter_navigation_key=chapter.navigation_key if chapter is not None else None,
        page_number=row.page_number,
        page_total=row.page_total,
        playback_position_millis=row.playback_position_millis,
        playback_duration_millis=row.playback_duration_millis,
        captured_at=row.captured_at,
        updated_at=row.updated_at,
        presentation=presentation,
    )


def _status_view(row: ReaderResourceReadingStatusV5) -> ReaderV5StatusView:
    return ReaderV5StatusView(
        resource_id=row.resource_id,
        status=cast(Literal["UNREAD", "FINISHED"], row.status),
        updated_at=row.updated_at,
    )


def _actor_resource_progress(
    user_id: str,
    progress_columns: tuple[
        InstrumentedAttribute[datetime] | InstrumentedAttribute[float], ...
    ],
    *,
    name: str | None = "actor_resources",
) -> CTE:
    # Keep authorization/state filters outside the materialization barrier.
    # Otherwise SQLite chooses the global READY-resource index before looking
    # up actor progress. Equal bounds allow covering identity lookups.
    return (
        select(
            LibraryReadableResource.id,
            LibraryReadableResource.book_id,
            LibraryReadableResource.library_id,
            LibraryReadableResource.enablement_state,
            LibraryReadableResource.import_state,
            *progress_columns,
        )
        .select_from(ReaderResourceProgressV5)
        .join(
            LibraryReadableResource,
            LibraryReadableResource.id.between(
                ReaderResourceProgressV5.resource_id,
                ReaderResourceProgressV5.resource_id,
            ),
        )
        .where(ReaderResourceProgressV5.user_id == user_id)
        .cte(name)
        .prefix_with("MATERIALIZED")
    )


def reader_v5_latest_read_at_expression(
    *,
    context: AuthorizationContext,
    user_id: str,
    book_id_expression: object,
) -> object:
    actor_resources = _actor_resource_progress(
        user_id,
        (ReaderResourceProgressV5.updated_at,),
        name=None,
    )
    resource = aliased(LibraryReadableResource, actor_resources)
    latest = (
        select(
            resource.book_id.label("book_id"),
            func.max(actor_resources.c.updated_at).label("last_read_at"),
        )
        .select_from(actor_resources)
        .where(resource_visibility_predicate(context, resource))
        .group_by(resource.book_id)
        .cte()
        .prefix_with("MATERIALIZED")
    )
    return (
        select(latest.c.last_read_at)
        .where(
            latest.c.book_id == book_id_expression,
        )
        .correlate_except(latest)
        .scalar_subquery()
    )


def reader_v5_progress_expression(
    *,
    context: AuthorizationContext,
    user_id: str | None,
    book_id_expression: object,
    field: Literal["display_percent", "updated_at"],
) -> object:
    # A missing actor must never turn a user-private progress projection into
    # a cross-user aggregate.  Library callers that have no actor receive a
    # NULL scalar, which naturally does not satisfy progress/date filters.
    if user_id is None:
        return literal(None)
    resource = aliased(LibraryReadableResource)
    progress = aliased(ReaderResourceProgressV5)
    statement = (
        select(
            progress.display_percent
            if field == "display_percent"
            else progress.updated_at
        )
        .select_from(progress)
        .join(resource, resource.id == progress.resource_id)
        .where(
            resource.book_id == book_id_expression,
            resource_visibility_predicate(context, resource),
        )
        .order_by(progress.updated_at.desc(), progress.resource_id.desc())
        .limit(1)
    )
    statement = statement.where(progress.user_id == user_id)
    return statement.correlate_except(progress, resource).scalar_subquery()


def reader_v5_reading_status_expression(
    *,
    context: AuthorizationContext,
    user_id: str,
    book_id_expression: object,
    status: str,
) -> object:
    """Build a user-scoped, per-resource aggregate from independent v5 state.

    Each nested query has its own aliases and explicit correlation.  This is
    important for multi-resource books: a progress row for one book must not
    make another book ``READING``, and an explicit status on one resource must
    not accidentally be evaluated against every resource in the database.
    """

    resource = aliased(LibraryReadableResource)
    visible = and_(
        resource.book_id == book_id_expression,
        resource_visibility_predicate(context, resource),
    )
    has_resource = exists(select(resource.id).where(visible)).correlate_except(resource)

    # Per-resource explicit status predicates.  These subqueries correlate to
    # the resource row in ``unfinished`` rather than introducing a second
    # resource FROM clause.
    unfinished_resource = aliased(LibraryReadableResource)
    progress = aliased(ReaderResourceProgressV5)
    explicit_status = aliased(ReaderResourceReadingStatusV5)
    resource_unread = exists(
        select(explicit_status.id).where(
            explicit_status.user_id == user_id,
            explicit_status.resource_id == unfinished_resource.id,
            explicit_status.status == "UNREAD",
        )
    ).correlate(unfinished_resource)
    resource_finished = exists(
        select(explicit_status.id).where(
            explicit_status.user_id == user_id,
            explicit_status.resource_id == unfinished_resource.id,
            explicit_status.status == "FINISHED",
        )
    ).correlate(unfinished_resource)
    progress_finished = exists(
        select(progress.id).where(
            progress.user_id == user_id,
            progress.resource_id == unfinished_resource.id,
            progress.display_percent >= 100,
        )
    ).correlate(unfinished_resource)
    resource_completed = (~resource_unread) & (progress_finished | resource_finished)
    unfinished = exists(
        select(unfinished_resource.id).where(
            unfinished_resource.book_id == book_id_expression,
            resource_visibility_predicate(context, unfinished_resource),
            ~resource_completed,
        )
    ).correlate_except(unfinished_resource)

    normalized = status.upper()
    if normalized == "FINISHED":
        return has_resource & ~unfinished

    # Build the actor's activity set once instead of probing status and
    # progress for every unread resource in the library. An explicit reset
    # masks old progress. A manual finish counts even without a position.
    started = aliased(ReaderResourceProgressV5)
    override = aliased(ReaderResourceReadingStatusV5)
    reset = exists(
        select(override.id).where(
            override.user_id == user_id,
            override.resource_id == started.resource_id,
            override.status == "UNREAD",
        )
    ).correlate(started)
    activity = union_all(
        select(started.resource_id).where(
            started.user_id == user_id, started.display_percent > 0, ~reset
        ),
        select(override.resource_id).where(
            override.user_id == user_id, override.status == "FINISHED"
        ),
    )
    # As with the latest-read projection, resolve resource identities before
    # applying visibility so SQLite cannot put all READY resources first.
    candidates = (
        select(
            LibraryReadableResource.id,
            LibraryReadableResource.book_id,
            LibraryReadableResource.library_id,
            LibraryReadableResource.enablement_state,
            LibraryReadableResource.import_state,
        )
        .where(LibraryReadableResource.id.in_(activity))
        .cte()
        .prefix_with("MATERIALIZED")
    )
    active_resource = aliased(LibraryReadableResource, candidates)
    active_books = select(active_resource.book_id).where(
        resource_visibility_predicate(context, active_resource)
    )
    active = cast(ColumnElement[str], book_id_expression).in_(active_books)
    if normalized == "READING":
        return active & unfinished
    return ~active


class SqlAlchemyReaderV5LibraryPresentationQueries(
    ReaderV5LibraryPresentationQueryPort
):
    """Keep all Reader v5 ORM knowledge behind the Reader public query port."""

    def __init__(self, db: Session) -> None:
        self._db = db

    def latest_continue_reading(
        self, *, context: AuthorizationContext, user_id: str
    ) -> ReaderContinueReadingView | None:
        actor_progress = _actor_resource_progress(
            user_id,
            (
                ReaderResourceProgressV5.display_percent,
                ReaderResourceProgressV5.updated_at,
            ),
        )
        resource = aliased(LibraryReadableResource, actor_progress)
        readable = and_(
            resource_visibility_predicate(context, resource),
            exists(
                select(LibraryReadableResourceMetadata.resource_id).where(
                    LibraryReadableResourceMetadata.resource_id == resource.id,
                )
            ),
            exists(
                select(LibraryBook.id).where(
                    LibraryBook.id == resource.book_id,
                    LibraryBook.visibility_state == "VISIBLE",
                    book_visibility_predicate(context),
                    exists(
                        select(LibraryBookMetadata.book_id).where(
                            LibraryBookMetadata.book_id == LibraryBook.id,
                        )
                    ),
                )
            ),
        )
        selected = self._db.execute(
            select(
                actor_progress.c.id.label("resource_id"),
                actor_progress.c.display_percent,
                actor_progress.c.updated_at,
            )
            .where(readable)
            .order_by(
                case((actor_progress.c.display_percent < 100, 0), else_=1),
                actor_progress.c.updated_at.desc(),
                actor_progress.c.id.desc(),
            )
            .limit(1)
        ).one_or_none()
        return (
            ReaderContinueReadingView(
                resource_id=selected.resource_id,
                display_percent=selected.display_percent,
                updated_at=selected.updated_at,
            )
            if selected is not None
            else None
        )

    def list_reading_states(
        self, *, user_id: str, resource_ids: Sequence[str]
    ) -> Mapping[str, ResourceReadingState]:
        """Read both independent aggregates in one actor-scoped batch."""

        return {
            key: value.state
            for key, value in self._reading_rows(
                user_id=user_id, resource_ids=resource_ids, mobile=False
            ).items()
        }

    def list_mobile_reading_states(
        self, *, user_id: str, resource_ids: Sequence[str]
    ) -> Mapping[str, MobileReadingState]:
        return self._reading_rows(
            user_id=user_id, resource_ids=resource_ids, mobile=True
        )

    def _reading_rows(
        self, *, user_id: str, resource_ids: Sequence[str], mobile: bool
    ) -> Mapping[str, MobileReadingState]:
        normalized_ids = tuple(dict.fromkeys(resource_ids))
        if not normalized_ids:
            return {}
        rows = self._db.execute(
            select(
                LibraryReadableResource.id,
                ReaderResourceProgressV5.display_percent,
                ReaderResourceProgressV5.updated_at,
                ReaderResourceReadingStatusV5.status,
                *(
                    (
                        ReaderResourceProgressV5.revision,
                        ReaderResourceProgressV5.mutation_id,
                        ReaderResourceProgressV5.chapter_title,
                    )
                    if mobile
                    else ()
                ),
            )
            .select_from(LibraryReadableResource)
            .outerjoin(
                ReaderResourceProgressV5,
                and_(
                    ReaderResourceProgressV5.resource_id == LibraryReadableResource.id,
                    ReaderResourceProgressV5.user_id == user_id,
                ),
            )
            .outerjoin(
                ReaderResourceReadingStatusV5,
                and_(
                    ReaderResourceReadingStatusV5.resource_id
                    == LibraryReadableResource.id,
                    ReaderResourceReadingStatusV5.user_id == user_id,
                ),
            )
            .where(LibraryReadableResource.id.in_(normalized_ids))
        ).all()
        return {
            row.id: MobileReadingState(
                state=resource_reading_state(
                    resource_id=row.id,
                    sort_order=0,
                    display_percent=row.display_percent,
                    updated_at=row.updated_at,
                    explicit_status=cast(
                        Literal["UNREAD", "FINISHED"] | None, row.status
                    ),
                ),
                revision=int(row.revision or 0) if mobile else 0,
                mutation_id=row.mutation_id if mobile else None,
                chapter=row.chapter_title if mobile else None,
            )
            for row in rows
        }

    def list_presentations(
        self, *, user_id: str, resource_ids: Sequence[str]
    ) -> Mapping[str, ReaderV5PresentationView]:
        normalized_ids = tuple(
            dict.fromkeys(str(resource_id) for resource_id in resource_ids)
        )
        if not normalized_ids:
            return {}
        rows = self._db.scalars(
            select(ReaderResourceProgressV5).where(
                ReaderResourceProgressV5.user_id == user_id,
                ReaderResourceProgressV5.resource_id.in_(normalized_ids),
            )
        ).all()
        return {row.resource_id: _presentation_view(row) for row in rows}

    def get_presentation(
        self, *, user_id: str, resource_id: str
    ) -> ReaderV5PresentationView | None:
        row = self._db.scalar(
            select(ReaderResourceProgressV5).where(
                ReaderResourceProgressV5.user_id == user_id,
                ReaderResourceProgressV5.resource_id == resource_id,
            )
        )
        return _presentation_view(row) if row is not None else None

    def latest_progress_at(self, *, user_id: str) -> datetime | None:
        return self._db.scalar(
            select(ReaderResourceProgressV5.updated_at)
            .where(ReaderResourceProgressV5.user_id == user_id)
            .order_by(
                ReaderResourceProgressV5.updated_at.desc(),
                ReaderResourceProgressV5.resource_id.desc(),
            )
            .limit(1)
        )

    def recent_reading_book_ids(
        self,
        *,
        context: AuthorizationContext,
        user_id: str,
        limit: int,
    ) -> tuple[str, ...]:
        # Group only this actor's readable resources before joining Books.
        # Unread library books must not trigger per-book progress lookups.
        actor_resources = _actor_resource_progress(
            user_id, (ReaderResourceProgressV5.updated_at,)
        )
        resource = aliased(LibraryReadableResource, actor_resources)
        activity = (
            select(
                resource.book_id.label("book_id"),
                func.max(actor_resources.c.updated_at).label("last_read_at"),
            )
            .select_from(actor_resources)
            .where(resource_visibility_predicate(context, resource))
            .group_by(resource.book_id)
            .subquery()
        )
        return tuple(
            self._db.scalars(
                select(activity.c.book_id)
                .where(
                    exists(
                        select(LibraryBook.id).where(
                            LibraryBook.id == activity.c.book_id,
                            LibraryBook.visibility_state == "VISIBLE",
                            book_visibility_predicate(context),
                        )
                    )
                )
                .order_by(activity.c.last_read_at.desc(), activity.c.book_id.desc())
                .limit(limit)
            )
        )

    def latest_read_at_expression(
        self,
        *,
        context: AuthorizationContext,
        user_id: str,
        book_id_expression: object,
    ) -> object:
        return reader_v5_latest_read_at_expression(
            context=context,
            user_id=user_id,
            book_id_expression=book_id_expression,
        )

    def progress_expression(
        self,
        *,
        context: AuthorizationContext,
        user_id: str | None,
        book_id_expression: object,
        field: Literal["display_percent", "updated_at"],
    ) -> object:
        return reader_v5_progress_expression(
            context=context,
            user_id=user_id,
            book_id_expression=book_id_expression,
            field=field,
        )

    def reading_status_expression(
        self,
        *,
        context: AuthorizationContext,
        user_id: str,
        book_id_expression: object,
        status: str,
    ) -> object:
        return reader_v5_reading_status_expression(
            context=context,
            user_id=user_id,
            book_id_expression=book_id_expression,
            status=status,
        )

    def list_statuses(
        self, *, user_id: str, resource_ids: Sequence[str]
    ) -> Mapping[str, ReaderV5StatusView]:
        normalized_ids = tuple(
            dict.fromkeys(str(resource_id) for resource_id in resource_ids)
        )
        if not normalized_ids:
            return {}
        rows = self._db.scalars(
            select(ReaderResourceReadingStatusV5).where(
                ReaderResourceReadingStatusV5.user_id == user_id,
                ReaderResourceReadingStatusV5.resource_id.in_(normalized_ids),
            )
        ).all()
        return {row.resource_id: _status_view(row) for row in rows}

    def upsert_statuses(
        self,
        *,
        user_id: str,
        resource_ids: Sequence[str],
        status: str,
        updated_at: datetime,
    ) -> None:
        SqlAlchemyReaderV5Repository(self._db).set_v5_reading_statuses(
            user_id=user_id,
            resource_ids=resource_ids,
            status=cast(Literal["UNREAD", "FINISHED"], status),
            updated_at=updated_at,
        )


__all__ = [
    "SqlAlchemyReaderV5LibraryPresentationQueries",
    "reader_v5_latest_read_at_expression",
    "reader_v5_progress_expression",
    "reader_v5_reading_status_expression",
]
