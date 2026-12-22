"""Scoped catalog maintenance contracts for the library manager."""

from datetime import datetime
from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Query
from fastapi.responses import Response
from pydantic import Field, StringConstraints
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
from app.bootstrap.library import admin_maintenance
from app.contracts.http import MessageError, SuccessEnvelope
from app.contracts.http_errors import (
    BasicConflictError,
    BasicForbiddenError,
    BasicNotFoundError,
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.exception_diagnostics import capture_exception
from app.db.session import get_db
from app.modules.library.application.admin_maintenance import (
    AdminMaintenance,
    HistoryFilter,
    IndexUnavailable,
    ScanState,
    StaleTrashSelection,
    TrashAction,
)

router = APIRouter(
    prefix="/management/library", tags=["library"], route_class=TypedContractRoute
)
Identifier = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=191)
]
Search = Annotated[str, Query(max_length=256)]


class LibraryAdminIndex(AdminProjection):
    id: str
    name: str
    enabled: bool
    books: int
    files: int
    ready: int
    pending: int
    failed: int
    active_tasks: int
    scan_task_id: str | None
    scan_state: ScanState | None
    last_scan: datetime | None


class LibraryAdminIndexes(AdminProjection):
    libraries: list[LibraryAdminIndex]


class LibraryAdminIndexCheck(AdminProjection):
    checked: int
    stale_ids: list[str]
    next_after: str | None


class LibraryAdminIndexRepair(AdminProjection):
    library_id: Identifier
    book_ids: list[Identifier] = Field(min_length=1, max_length=100)


class LibraryAdminIndexResult(AdminProjection):
    repaired: int


class LibraryAdminOperation(AdminProjection):
    id: str
    action: str
    summary: str
    actor: str | None
    move_id: str | None
    created_at: datetime
    expires_at: datetime | None
    undone_at: datetime | None
    status: Literal["available", "undone", "closed"]


class LibraryAdminHistory(AdminProjection):
    items: list[LibraryAdminOperation]
    total: int
    actions: list[str]
    own_only: bool


class LibraryAdminTrashedBook(AdminProjection):
    id: str
    title: str | None
    author: str | None
    library_name: str
    updated_at: datetime


class LibraryAdminTrash(AdminProjection):
    items: list[LibraryAdminTrashedBook]
    total: int


class LibraryAdminTrashRequest(AdminProjection):
    book_ids: list[Identifier] = Field(min_length=1, max_length=500)
    action: TrashAction


class LibraryAdminTrashResult(AdminProjection):
    changed: int


def _maintenance(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminMaintenance | Response:
    if isinstance(scope, Response):
        return scope
    return admin_maintenance(db, scope)


Maintenance = Annotated[AdminMaintenance | Response, Depends(_maintenance)]


@router.get("/index", response_model=SuccessEnvelope[LibraryAdminIndexes])
def library_indexes(
    maintenance: Maintenance,
    library_id: LibraryId = None,
) -> Annotated[SuccessEnvelope[LibraryAdminIndexes] | Response, AccessErrors]:
    if isinstance(maintenance, Response):
        return maintenance
    return SuccessEnvelope(
        data=LibraryAdminIndexes(
            libraries=[
                LibraryAdminIndex.model_validate(row)
                for row in maintenance.indexes(library_id)
            ]
        )
    )


IndexErrors = ErrorResponses(
    BasicUnauthorizedError, BasicForbiddenError, BasicNotFoundError
)


def _unavailable(error: IndexUnavailable) -> BasicNotFoundError:
    capture_exception(error, persist=False)
    return BasicNotFoundError(
        MessageError(message="书库不可用", code="INDEX_UNAVAILABLE")
    )


@router.get("/index/check", response_model=SuccessEnvelope[LibraryAdminIndexCheck])
def check_search_index(
    maintenance: Maintenance,
    library_id: Annotated[str, Query(alias="libraryId", min_length=1, max_length=191)],
    after: Annotated[str | None, Query(min_length=1, max_length=191)] = None,
) -> Annotated[SuccessEnvelope[LibraryAdminIndexCheck] | Response, IndexErrors]:
    if isinstance(maintenance, Response):
        return maintenance
    try:
        result = maintenance.check_index(library_id, after)
    except IndexUnavailable as error:
        raise _unavailable(error) from error
    return SuccessEnvelope(data=LibraryAdminIndexCheck.model_validate(result))


@router.post("/index/repair", response_model=SuccessEnvelope[LibraryAdminIndexResult])
def repair_search_index(
    maintenance: Maintenance,
    body: LibraryAdminIndexRepair,
) -> Annotated[SuccessEnvelope[LibraryAdminIndexResult] | Response, IndexErrors]:
    if isinstance(maintenance, Response):
        return maintenance
    try:
        count = maintenance.repair_index(body.library_id, tuple(body.book_ids))
    except IndexUnavailable as error:
        raise _unavailable(error) from error
    return SuccessEnvelope(data=LibraryAdminIndexResult(repaired=count))


@router.get("/history", response_model=SuccessEnvelope[LibraryAdminHistory])
def library_history(
    maintenance: Maintenance,
    search: Search = "",
    action: Annotated[str | None, Query(min_length=1, max_length=191)] = None,
    status: HistoryFilter = "all",
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[SuccessEnvelope[LibraryAdminHistory] | Response, AccessErrors]:
    if isinstance(maintenance, Response):
        return maintenance
    result = maintenance.history(search, action, status, page, page_size)
    return SuccessEnvelope(data=LibraryAdminHistory.model_validate(result))


@router.get("/trash", response_model=SuccessEnvelope[LibraryAdminTrash])
def library_trash(
    maintenance: Maintenance,
    library_id: LibraryId = None,
    search: Search = "",
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[SuccessEnvelope[LibraryAdminTrash] | Response, AccessErrors]:
    if isinstance(maintenance, Response):
        return maintenance
    result = maintenance.trash(library_id, search, page, page_size)
    return SuccessEnvelope(data=LibraryAdminTrash.model_validate(result))


@router.post("/trash", response_model=SuccessEnvelope[LibraryAdminTrashResult])
def change_trash(
    maintenance: Maintenance,
    body: LibraryAdminTrashRequest,
) -> Annotated[
    SuccessEnvelope[LibraryAdminTrashResult] | Response,
    ErrorResponses(BasicUnauthorizedError, BasicForbiddenError, BasicConflictError),
]:
    if isinstance(maintenance, Response):
        return maintenance
    try:
        changed = maintenance.change_visibility(tuple(body.book_ids), body.action)
    except StaleTrashSelection as error:
        capture_exception(error, persist=False)
        raise BasicConflictError(
            MessageError(
                message="所选图书已变化或不可用，请刷新后重试",
                code="TRASH_SELECTION_CHANGED",
            )
        ) from error
    return SuccessEnvelope(data=LibraryAdminTrashResult(changed=changed))
