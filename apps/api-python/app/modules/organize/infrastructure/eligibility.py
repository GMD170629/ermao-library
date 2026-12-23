"""ORM eligibility queries for organize scheduling."""

from __future__ import annotations

from typing import Any

from sqlalchemy import ColumnElement, Select, and_, false, func, or_, select
from sqlalchemy.orm import Session
from sqlalchemy.sql.selectable import ScalarSelect

from app.core.authorization import AuthorizationContext, visible_library_ids_statement
from app.core.library_lifecycle import active_library
from app.core.time import timestamp_ms_to_datetime, to_timestamp_ms
from app.models import (
    Library,
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
)
from app.models.organize import OrganizeJob
from app.modules.organize.application.admin_selection import (
    Candidate,
    CandidatePage,
    SelectionMode,
)
from app.modules.organize.infrastructure.policy import get_organize_policy

UNRESOLVED_JOB_STATUSES = (
    "LOOKUP_PENDING",
    "PENDING",
    "QUEUED",
    "RUNNING",
    "RETRY_WAIT",
    "REVIEWING",
    "FAILED",
)


def book_entity_record(
    entity: LibraryBook,
    metadata: LibraryBookMetadata | None,
) -> dict[str, Any]:
    return {
        "id": entity.id,
        "libraryId": entity.library_id,
        "title": metadata.title if metadata else "",
        "normalizedTitle": metadata.normalized_title if metadata else "",
        "author": metadata.author if metadata else None,
        "normalizedAuthor": metadata.normalized_author if metadata else None,
        "description": metadata.description if metadata else None,
        "publicationStatus": metadata.publication_status if metadata else "UNKNOWN",
        "trackingStatus": metadata.tracking_status if metadata else "NOT_TRACKING",
        "tags": "[]",
        "seriesName": metadata.series_name if metadata else None,
        "seriesIndex": metadata.series_index if metadata else None,
        "metadataQuality": metadata.metadata_quality if metadata else 0,
        "organizeStatus": None,
        "coverPath": metadata.cover_path if metadata else None,
        "coverStatus": metadata.cover_status if metadata else "PENDING",
        "hidden": entity.visibility_state != "VISIBLE",
        "organized": entity.curation_state not in {"PENDING", "UNASSESSED"},
        "createdAt": entity.created_at,
        "updatedAt": entity.updated_at,
    }


def _available() -> ColumnElement[bool]:
    unresolved = (
        select(OrganizeJob.id)
        .where(
            OrganizeJob.book_id == LibraryBook.id,
            OrganizeJob.status.in_(UNRESOLVED_JOB_STATUSES),
        )
        .exists()
    )
    return and_(
        LibraryBook.visibility_state == "VISIBLE",
        LibraryBook.curation_state != "DISMISSED",
        ~unresolved,
    )


def _reasons() -> tuple[ColumnElement[bool], ColumnElement[bool]]:
    def blank(field: ColumnElement[str | None]) -> ColumnElement[bool]:
        return func.trim(func.coalesce(field, ""), " \t\r\n\u3000") == ""

    return (
        LibraryBook.curation_state.in_(("PENDING", "UNASSESSED")),
        or_(
            blank(LibraryBookMetadata.author.expression),
            blank(LibraryBookMetadata.cover_path.expression),
        ),
    )


def _matches_rules(
    rules: dict[str, bool],
    unrecognized: ColumnElement[bool],
    missing: ColumnElement[bool],
) -> ColumnElement[bool]:
    return or_(
        unrecognized if rules.get("unrecognized") else false(),
        missing if rules.get("missingMetadata") else false(),
    )


def _enabled_resources() -> Select[tuple[str]]:
    return (
        select(LibraryReadableResource.id)
        .where(
            LibraryReadableResource.book_id == LibraryBook.id,
            LibraryReadableResource.enablement_state == "ENABLED",
        )
        .correlate(LibraryBook)
    )


def _first_resource() -> ScalarSelect[str]:
    return (
        _enabled_resources()
        .order_by(LibraryReadableResource.created_at, LibraryReadableResource.id)
        .limit(1)
        .scalar_subquery()
    )


def _manual_scope(scope: AuthorizationContext) -> ColumnElement[bool]:
    return and_(
        _available(),
        LibraryBook.library_id.in_(
            visible_library_ids_statement(scope).where(Library.enabled.is_(True))
        ),
    )


class SqlAlchemyCandidates:
    def __init__(self, db: Session) -> None:
        self.db = db

    def page(
        self,
        scope: AuthorizationContext,
        library_id: str | None,
        search: str,
        mode: SelectionMode,
        offset: int,
        size: int,
    ) -> CandidatePage:
        unrecognized, missing = _reasons()
        query = select(LibraryBook.id).where(
            _manual_scope(scope), _enabled_resources().exists()
        )
        if search or mode == "rules":
            query = query.outerjoin(
                LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id
            )
        if library_id:
            query = query.where(LibraryBook.library_id == library_id)
        if search:
            query = query.where(
                or_(
                    LibraryBookMetadata.title.icontains(search, autoescape=True),
                    LibraryBookMetadata.author.icontains(search, autoescape=True),
                )
            )
        if mode == "rules":
            rules = get_organize_policy(self.db)["rules"]
            query = query.where(_matches_rules(rules, unrecognized, missing))
        total = self.db.scalar(query.with_only_columns(func.count())) or 0
        if total <= offset:
            return CandidatePage((), total)
        # Page the IDs first. Reverse the shorter tail when navigating near
        # the end and restore the public order after the bounded join.
        remaining = total - offset
        reverse = remaining < offset
        order = (LibraryBook.created_at, LibraryBook.id)
        page = (
            query.order_by(*(key.desc() if reverse else key for key in order))
            .limit(min(size, remaining))
            .offset(max(remaining - size, 0) if reverse else offset)
            .subquery()
        )
        rows = self.db.execute(
            select(
                LibraryBook.id,
                LibraryBookMetadata.title,
                LibraryBookMetadata.author,
                Library.name,
                unrecognized,
                missing,
            )
            .select_from(page)
            .join(LibraryBook, LibraryBook.id == page.c.id)
            .join(Library, Library.id == LibraryBook.library_id)
            .outerjoin(
                LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id
            )
            .order_by(*order)
        )
        return CandidatePage(
            tuple(
                Candidate(key, title or "", author, name, unknown, incomplete)
                for key, title, author, name, unknown, incomplete in rows
            ),
            total,
        )


def first_enabled_resources(
    db: Session, ids: tuple[str, ...], *, scope: AuthorizationContext | None = None
) -> dict[str, str]:
    if not ids:
        return {}
    stmt = select(LibraryBook.id, _first_resource()).where(LibraryBook.id.in_(ids))
    if scope is not None:
        stmt = stmt.where(_manual_scope(scope))
    return {key: resource for key, resource in db.execute(stmt) if resource}


def select_eligible_books(
    db: Session,
    *,
    rules: dict[str, Any],
    book_ids: list[str] | None = None,
    trigger: str = "MANUAL",
    limit: int = 500,
    force_selected: bool = False,
    auto_run_on_new_since: Any = None,
) -> list[dict[str, Any]]:
    bounded = min(max(int(limit), 1), 2000)
    filters = [
        _available(),
        active_library(LibraryBook.library_id.expression),
    ]
    if trigger in {"NEW", "SCHEDULE"}:
        filters.extend(
            (
                LibraryBookMetadata.metadata_pending.is_(False),
                LibraryBookMetadata.metadata_state == "COMPLETED",
            )
        )
    if book_ids:
        normalized_ids = list(
            dict.fromkeys(str(item) for item in book_ids if str(item).strip())
        )
        if not normalized_ids:
            return []
        filters.append(LibraryBook.id.in_(normalized_ids))

    if trigger == "NEW":
        new_trigger_exists = (
            select(OrganizeJob.id)
            .where(OrganizeJob.book_id == LibraryBook.id, OrganizeJob.trigger == "NEW")
            .exists()
        )
        filters.append(~new_trigger_exists)

    if trigger == "NEW":
        if not auto_run_on_new_since:
            return []
        since_ms = to_timestamp_ms(auto_run_on_new_since)
        since_dt = timestamp_ms_to_datetime(since_ms)
        if since_dt is None:
            return []
        filters.append(LibraryBook.created_at >= since_dt)

    unknown, missing = _reasons()
    if not force_selected:
        filters.append(_matches_rules(rules, unknown, missing))
    books = db.execute(
        select(LibraryBook, LibraryBookMetadata, unknown, missing)
        .outerjoin(LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id)
        .where(*filters)
        .order_by(LibraryBook.created_at.asc(), LibraryBook.id.asc())
        .limit(bounded)
    ).all()

    result: list[dict[str, Any]] = []
    for entity, metadata, is_unknown, is_missing in books:
        book = book_entity_record(entity, metadata)
        reasons = ["MANUAL_SELECTED"] if force_selected else []
        if not force_selected and is_unknown and rules.get("unrecognized"):
            reasons.append("UNRECOGNIZED")
        if not force_selected and is_missing and rules.get("missingMetadata"):
            reasons.append("MISSING_METADATA")
        result.append({**book, "reasonCodes": reasons})
    return result


def first_resource_selection_for_book(
    db: Session, book_id: str, preferred_resource_id: str | None = None
) -> tuple[str, str] | None:
    filters = [
        LibraryReadableResource.book_id == book_id,
        LibraryReadableResource.enablement_state == "ENABLED",
    ]
    if preferred_resource_id:
        filters.append(LibraryReadableResource.id == preferred_resource_id)
    row = db.execute(
        select(LibraryReadableResource.id, LibraryReadableResource.format)
        .where(*filters)
        .order_by(
            LibraryReadableResource.created_at.asc(),
            LibraryReadableResource.id.asc(),
        )
        .limit(1)
    ).first()
    if row is None:
        return None
    return (str(row.id), str(row.format))
