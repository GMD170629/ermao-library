"""Paged selection and an explicit, bounded manual organize request."""

from typing import Annotated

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
from app.bootstrap.organize_admin import admin_selection
from app.contracts.http import MessageError, SuccessEnvelope
from app.contracts.http_errors import (
    BasicConflictError,
    BasicForbiddenError,
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.exception_diagnostics import capture_exception
from app.db.session import get_db
from app.modules.organize.application.admin_selection import (
    AdminSelection,
    ProviderRequired,
    SelectionChanged,
    SelectionMode,
)

router = APIRouter(
    prefix="/management/library/organize",
    tags=["organize"],
    route_class=TypedContractRoute,
)
BookId = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=191)
]


class LibraryAdminCandidate(AdminProjection):
    id: str
    title: str
    author: str | None
    library_name: str
    unrecognized: bool
    missing_metadata: bool


class LibraryAdminCandidates(AdminProjection):
    items: list[LibraryAdminCandidate]
    total: int


class LibraryAdminSelection(AdminProjection):
    book_ids: list[BookId] = Field(min_length=1, max_length=100)


class LibraryAdminRun(AdminProjection):
    run_id: str
    queued: int


def _selection(
    access: AdminAccess, db: Session = Depends(get_db)
) -> AdminSelection | Response:
    if isinstance(access, Response):
        return access
    return admin_selection(db, access)


Selection = Annotated[AdminSelection | Response, Depends(_selection)]


@router.get("", response_model=SuccessEnvelope[LibraryAdminCandidates])
def candidates(
    selection: Selection,
    library_id: LibraryId = None,
    search: str = Query(default="", max_length=256),
    mode: SelectionMode = "rules",
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[SuccessEnvelope[LibraryAdminCandidates] | Response, AccessErrors]:
    if isinstance(selection, Response):
        return selection
    data = selection.candidates(library_id, search, mode, page, page_size)
    return SuccessEnvelope(data=LibraryAdminCandidates.model_validate(data))


@router.post("", response_model=SuccessEnvelope[LibraryAdminRun], status_code=202)
def organize_selection(
    selection: Selection,
    body: LibraryAdminSelection,
) -> Annotated[
    SuccessEnvelope[LibraryAdminRun] | Response,
    ErrorResponses(
        BasicForbiddenError,
        BasicUnauthorizedError,
        BasicConflictError,
    ),
]:
    if isinstance(selection, Response):
        return selection
    try:
        run = selection.start(tuple(body.book_ids))
    except ProviderRequired as error:
        capture_exception(error, level="debug")
        raise BasicConflictError(
            MessageError(
                code="ORGANIZE_PROVIDER_REQUIRED",
                message="请先启用元数据来源，再提交整理任务。",
            )
        ) from error
    except SelectionChanged as error:
        capture_exception(error, level="debug")
        raise BasicConflictError(
            MessageError(
                code="ORGANIZE_SELECTION_CHANGED",
                message="所选图书已在整理中或不可用，请刷新后重选",
            )
        ) from error
    return SuccessEnvelope(data=LibraryAdminRun.model_validate(run))
