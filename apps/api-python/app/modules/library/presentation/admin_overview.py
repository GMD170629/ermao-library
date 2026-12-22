"""Authenticated, scoped views for /admin. List pages contain at most 50 entries."""

from datetime import datetime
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
from app.bootstrap.library import admin_overview
from app.contracts.http import SuccessEnvelope
from app.db.session import get_db
from app.modules.library.application.admin_overview import (
    AdminOverview,
    ChangeFilter,
    ChangeKind,
    IssueKind,
)

router = APIRouter(
    prefix="/management/library", tags=["library"], route_class=TypedContractRoute
)


class LibraryAdminFormat(AdminProjection):
    format: str
    count: int


class LibraryAdminSummary(AdminProjection):
    id: str
    name: str
    enabled: bool
    mode: Literal["FLAT", "VOLUMES"]
    books: int
    added: int
    formats: list[LibraryAdminFormat]
    scan_task_id: str | None
    last_scan: datetime | None
    scan_state: Literal["QUEUED", "RUNNING", "FAILED", "SUCCEEDED"] | None


class LibraryAdminChange(AdminProjection):
    kind: ChangeKind
    id: str
    library_name: str
    at: datetime
    title: str | None
    author: str | None


class LibraryAdminChanges(AdminProjection):
    items: list[LibraryAdminChange]
    has_more: bool


class LibraryAdminCounts(AdminProjection):
    failed: int
    review: int
    unreadable: int
    author: int
    cover: int


class LibraryAdminIssue(AdminProjection):
    id: str
    library_name: str
    title: str | None
    at: datetime


class LibraryAdminIssues(AdminProjection):
    kind: IssueKind
    items: list[LibraryAdminIssue]
    has_more: bool


class LibraryAdminDisk(AdminProjection):
    total_bytes: int
    free_bytes: int


class LibraryAdminStorage(AdminProjection):
    id: str
    name: str
    files: int
    size_bytes: int
    disk: LibraryAdminDisk | None


def _manager(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminOverview | Response:
    if isinstance(scope, Response):
        return scope
    return admin_overview(db, scope)


Manager = Annotated[AdminOverview | Response, Depends(_manager)]


@router.get("/summary", response_model=SuccessEnvelope[list[LibraryAdminSummary]])
def summary(
    manager: Manager,
) -> Annotated[SuccessEnvelope[list[LibraryAdminSummary]] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    return SuccessEnvelope(
        data=[LibraryAdminSummary.model_validate(row) for row in manager.summary()]
    )


@router.get("/changes", response_model=SuccessEnvelope[LibraryAdminChanges])
def changes(
    manager: Manager,
    library_id: LibraryId = None,
    kind: ChangeFilter = "all",
    days: int = Query(default=30, ge=0, le=365),
    page: Page = 1,
    page_size: PageSize = 12,
) -> Annotated[SuccessEnvelope[LibraryAdminChanges] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    rows, more = manager.changes(library_id, kind, days, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminChanges(
            items=[LibraryAdminChange.model_validate(row) for row in rows],
            has_more=more,
        )
    )


@router.get("/issue-counts", response_model=SuccessEnvelope[LibraryAdminCounts])
def issue_counts(
    manager: Manager,
    library_id: LibraryId = None,
) -> Annotated[SuccessEnvelope[LibraryAdminCounts] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    return SuccessEnvelope(
        data=LibraryAdminCounts.model_validate(manager.issue_counts(library_id))
    )


@router.get("/issues", response_model=SuccessEnvelope[LibraryAdminIssues])
def issues(
    manager: Manager,
    kind: IssueKind,
    library_id: LibraryId = None,
    page: Page = 1,
    page_size: PageSize = 12,
) -> Annotated[SuccessEnvelope[LibraryAdminIssues] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    rows, more = manager.issue_items(library_id, kind, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminIssues(
            kind=kind,
            items=[LibraryAdminIssue.model_validate(row) for row in rows],
            has_more=more,
        )
    )


@router.get("/storage", response_model=SuccessEnvelope[list[LibraryAdminStorage]])
def storage(
    manager: Manager,
) -> Annotated[SuccessEnvelope[list[LibraryAdminStorage]] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    return SuccessEnvelope(
        data=[LibraryAdminStorage.model_validate(row) for row in manager.storage()]
    )
