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
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.exception_diagnostics import capture_exception
from app.db.session import get_db
from app.modules.library.application.admin_maintenance import (
    AdminMaintenance,
    HistoryFilter,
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
