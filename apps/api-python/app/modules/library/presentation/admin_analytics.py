"""Management analytics. Reading progress is always scoped to the signed-in actor."""

from datetime import date, datetime
from typing import Annotated
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from fastapi import APIRouter, Depends, Query
from fastapi.responses import Response
from pydantic import AfterValidator
from sqlalchemy.orm import Session

from app.api.management_access import (
    AccessErrors,
    AdminAccess,
    AdminProjection,
    LibraryId,
    Page,
    PageSize,
)
from app.api.typed_route import TypedContractRoute
from app.bootstrap.library import admin_analytics
from app.contracts.http import SuccessEnvelope
from app.core.exception_diagnostics import capture_exception
from app.db.session import get_db
from app.modules.library.application.admin_analytics import (
    AdminAnalytics,
    Period,
    ReadingState,
    SizeBand,
)
from app.modules.library.presentation.admin_overview import LibraryAdminFormat

router = APIRouter(
    prefix="/management/library/analytics",
    tags=["library"],
    route_class=TypedContractRoute,
)


class LibraryAdminBookCount(AdminProjection):
    id: str
    name: str
    books: int


class LibraryAdminRanking(AdminProjection):
    total: int
    top: list[LibraryAdminBookCount]


class LibraryAdminCollectionStats(AdminProjection):
    libraries: list[LibraryAdminBookCount]
    formats: list[LibraryAdminFormat]
    authors: LibraryAdminRanking
    series: LibraryAdminRanking
    tags: LibraryAdminRanking


class LibraryAdminAddition(AdminProjection):
    id: str
    title: str | None
    author: str | None
    library_name: str
    added_at: datetime


class LibraryAdminTrendPoint(AdminProjection):
    start: date
    added: int
    cumulative: int


class LibraryAdminCollectionTrend(AdminProjection):
    previous: int
    points: list[LibraryAdminTrendPoint]
    selected: date | None
    items: list[LibraryAdminAddition]


class LibraryAdminReadingBook(AdminProjection):
    id: str
    title: str | None
    author: str | None
    library_name: str
    status: ReadingState
    progress_at: datetime | None
    progress_percent: float | None


class LibraryAdminReadingLibrary(AdminProjection):
    id: str
    name: str
    unread: int
    reading: int
    finished: int


class LibraryAdminReadingStats(AdminProjection):
    libraries: list[LibraryAdminReadingLibrary]
    items: list[LibraryAdminReadingBook]


class LibraryAdminFileCount(AdminProjection):
    band: SizeBand
    min_bytes: int
    files: int
    size_bytes: int


class LibraryAdminLibraryUsage(AdminProjection):
    id: str
    name: str
    files: int
    size_bytes: int


class LibraryAdminSourceFile(AdminProjection):
    source_node_id: str
    path: str
    library_name: str
    size_bytes: int
    resources: int


class LibraryAdminSpaceStats(AdminProjection):
    bands: list[LibraryAdminFileCount]
    libraries: list[LibraryAdminLibraryUsage]
    largest_bytes: int
    items: list[LibraryAdminSourceFile]


def _manager(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminAnalytics | Response:
    if isinstance(scope, Response):
        return scope
    return admin_analytics(db, scope)


def _known_zone(name: str) -> str:
    try:
        ZoneInfo(name)
    except (ZoneInfoNotFoundError, ValueError) as error:
        capture_exception(error, level="debug")
        raise ValueError("Unknown time zone") from error
    return name


Manager = Annotated[AdminAnalytics | Response, Depends(_manager)]
TimeZoneName = Annotated[
    str,
    Query(alias="timeZone", min_length=1, max_length=80, pattern=r"^[A-Za-z0-9_+/-]+$"),
    AfterValidator(_known_zone),
]


@router.get("/stats", response_model=SuccessEnvelope[LibraryAdminCollectionStats])
def collection_stats(
    manager: Manager, library_id: LibraryId = None
) -> Annotated[SuccessEnvelope[LibraryAdminCollectionStats] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    return SuccessEnvelope(
        data=LibraryAdminCollectionStats.model_validate(manager.stats(library_id))
    )


@router.get("/trends", response_model=SuccessEnvelope[LibraryAdminCollectionTrend])
def collection_trends(
    manager: Manager,
    library_id: LibraryId = None,
    period: Period = "30d",
    time_zone: TimeZoneName = "UTC",
    bucket: date | None = None,
    page: Page = 1,
    page_size: PageSize = 8,
) -> Annotated[SuccessEnvelope[LibraryAdminCollectionTrend] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    trend = manager.trends(
        library_id, period, ZoneInfo(time_zone), bucket, page, page_size
    )
    return SuccessEnvelope(data=LibraryAdminCollectionTrend.model_validate(trend))


@router.get("/reading", response_model=SuccessEnvelope[LibraryAdminReadingStats])
def reading_stats(
    manager: Manager,
    library_id: LibraryId = None,
    status: ReadingState | None = None,
    page: Page = 1,
    page_size: PageSize = 8,
) -> Annotated[SuccessEnvelope[LibraryAdminReadingStats] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    stats = manager.reading(library_id, status, page, page_size)
    return SuccessEnvelope(data=LibraryAdminReadingStats.model_validate(stats))


@router.get("/space", response_model=SuccessEnvelope[LibraryAdminSpaceStats])
def space_stats(
    manager: Manager,
    library_id: LibraryId = None,
    band: SizeBand | None = None,
    page: Page = 1,
    page_size: PageSize = 8,
) -> Annotated[SuccessEnvelope[LibraryAdminSpaceStats] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    stats = manager.space(library_id, band, page, page_size)
    return SuccessEnvelope(data=LibraryAdminSpaceStats.model_validate(stats))
