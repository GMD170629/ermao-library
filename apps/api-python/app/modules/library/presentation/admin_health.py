"""Read-only diagnostics for the manager's accessible libraries."""

from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Query
from fastapi.responses import Response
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
from app.bootstrap.library import admin_health
from app.contracts.http import SuccessEnvelope
from app.db.session import get_db
from app.modules.library.application.admin_health import (
    AdminHealth,
    BookProblem,
    DuplicateMatch,
    GapSource,
    HealthQuery,
    MissingField,
    QualityIssue,
)
from app.modules.library.domain.file_health import FileProblem

router = APIRouter(
    prefix="/management/library/health",
    tags=["library"],
    route_class=TypedContractRoute,
)


class LibraryAdminDuplicateMember(AdminProjection):
    id: str
    title: str
    author: str | None
    library_name: str
    path: str


class LibraryAdminDuplicateGroup(AdminProjection):
    key: str
    books: int
    members: list[LibraryAdminDuplicateMember]


class LibraryAdminDuplicates(AdminProjection):
    items: list[LibraryAdminDuplicateGroup]
    has_more: bool


class LibraryAdminHealthBook(AdminProjection):
    id: str
    title: str
    author: str | None
    library_name: str
    issues: list[BookProblem]


class LibraryAdminHealthCount(AdminProjection):
    issue: BookProblem
    count: int


class LibraryAdminHealthReport(AdminProjection):
    items: list[LibraryAdminHealthBook]
    counts: list[LibraryAdminHealthCount]
    affected: int
    total: int


class LibraryAdminVolumeGap(AdminProjection):
    book_id: str | None
    name: str
    library_name: str | None
    source: Literal["series", "volumes"]
    previous: int
    following: int


class LibraryAdminVolumeGaps(AdminProjection):
    items: list[LibraryAdminVolumeGap]
    has_more: bool


class LibraryAdminFileFinding(AdminProjection):
    book_id: str
    title: str
    library_name: str
    path: str
    issue: FileProblem


class LibraryAdminFileBatch(AdminProjection):
    total: int | None
    checked: int
    text_samples: int
    next_cursor: str | None
    items: list[LibraryAdminFileFinding]


def _health(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminHealth | Response:
    if isinstance(scope, Response):
        return scope
    return admin_health(db, scope)


Health = Annotated[AdminHealth | Response, Depends(_health)]
Search = Annotated[str, Query(max_length=256)]


def _filters(
    library_id: LibraryId = None,
    search: Search = "",
    page: Page = 1,
    page_size: PageSize = 15,
) -> HealthQuery:
    return HealthQuery(library_id, search.strip(), page, page_size)


Filters = Annotated[HealthQuery, Depends(_filters)]


@router.get("/duplicates", response_model=SuccessEnvelope[LibraryAdminDuplicates])
def duplicates(
    health: Health,
    library_id: LibraryId = None,
    search: Search = "",
    page: Page = 1,
    match: DuplicateMatch = "identity",
    group: str | None = Query(default=None, min_length=1, max_length=191),
) -> Annotated[SuccessEnvelope[LibraryAdminDuplicates] | Response, AccessErrors]:
    if isinstance(health, Response):
        return health
    rows, more = health.duplicates(library_id, search, page, match, group)
    return SuccessEnvelope(
        data=LibraryAdminDuplicates(
            items=[LibraryAdminDuplicateGroup.model_validate(row) for row in rows],
            has_more=more,
        )
    )


@router.get("/incomplete", response_model=SuccessEnvelope[LibraryAdminHealthReport])
def incomplete(
    health: Health,
    filters: Filters,
    issue: MissingField = "all",
) -> Annotated[SuccessEnvelope[LibraryAdminHealthReport] | Response, AccessErrors]:
    if isinstance(health, Response):
        return health
    return SuccessEnvelope(
        data=LibraryAdminHealthReport.model_validate(health.incomplete(filters, issue))
    )


@router.get("/quality", response_model=SuccessEnvelope[LibraryAdminHealthReport])
def quality(
    health: Health,
    filters: Filters,
    issue: QualityIssue = "all",
) -> Annotated[SuccessEnvelope[LibraryAdminHealthReport] | Response, AccessErrors]:
    if isinstance(health, Response):
        return health
    return SuccessEnvelope(
        data=LibraryAdminHealthReport.model_validate(health.quality(filters, issue))
    )


@router.get("/gaps", response_model=SuccessEnvelope[LibraryAdminVolumeGaps])
def gaps(
    health: Health,
    filters: Filters,
    source: GapSource = "all",
) -> Annotated[SuccessEnvelope[LibraryAdminVolumeGaps] | Response, AccessErrors]:
    if isinstance(health, Response):
        return health
    rows, more = health.gaps(filters, source)
    return SuccessEnvelope(
        data=LibraryAdminVolumeGaps(
            items=[LibraryAdminVolumeGap.model_validate(row) for row in rows],
            has_more=more,
        )
    )


@router.get("/files", response_model=SuccessEnvelope[LibraryAdminFileBatch])
def files(
    health: Health,
    library_id: LibraryId = None,
    after: str | None = Query(default=None, min_length=1, max_length=191),
) -> Annotated[SuccessEnvelope[LibraryAdminFileBatch] | Response, AccessErrors]:
    if isinstance(health, Response):
        return health
    return SuccessEnvelope(
        data=LibraryAdminFileBatch.model_validate(health.files(library_id, after))
    )
