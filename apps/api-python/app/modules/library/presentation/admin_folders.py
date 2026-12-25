"""Management endpoints over the indexed source tree and existing move queue."""

from collections.abc import Iterator
from contextlib import contextmanager
from typing import Annotated

from fastapi import APIRouter, Depends, Path, Query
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
from app.bootstrap.library import admin_folders
from app.contracts.http import MessageError, SuccessEnvelope
from app.contracts.http_errors import (
    BasicBadRequestError,
    BasicConflictError,
    BasicForbiddenError,
    BasicNotFoundError,
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.exception_diagnostics import capture_exception
from app.db.session import get_db
from app.modules.library.application.admin_folders import AdminFolders
from app.modules.library.domain.file_moves import FileMoveError

router = APIRouter(
    prefix="/management/library/folders",
    tags=["library"],
    route_class=TypedContractRoute,
)
FolderErrors = ErrorResponses(
    BasicUnauthorizedError,
    BasicForbiddenError,
    BasicBadRequestError,
    BasicNotFoundError,
    BasicConflictError,
)


class LibraryAdminMoveResult(AdminProjection):
    operation_id: str


class LibraryAdminMove(AdminProjection):
    source: str
    destination: str
    id: str
    library_id: str
    library_name: str
    created_at_ms: int
    status: str
    cancel_requested: bool
    error_code: str | None


class LibraryAdminMoves(AdminProjection):
    items: list[LibraryAdminMove]
    has_more: bool


def _folders(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminFolders | Response:
    if isinstance(scope, Response):
        return scope
    return admin_folders(db, scope)


Folders = Annotated[AdminFolders | Response, Depends(_folders)]
RequiredLibrary = Annotated[str, Query(alias="libraryId", min_length=1, max_length=191)]
MoveResult = SuccessEnvelope[LibraryAdminMoveResult]


@contextmanager
def _errors() -> Iterator[None]:
    try:
        yield
    except FileMoveError as error:
        capture_exception(error, level="debug")
        code = str(error)
        if code == "RESOURCE_NOT_FOUND":
            raise BasicNotFoundError(
                MessageError(code=code, message="书库或目录不可用")
            ) from error
        if code == "AUTHORIZATION_REVOKED":
            raise BasicForbiddenError(
                MessageError(code=code, message="书库权限已变化")
            ) from error
        raise BasicConflictError(
            MessageError(code=code, message="当前文件或目录无法移动")
        ) from error


@router.get("/moves", response_model=SuccessEnvelope[LibraryAdminMoves])
def folder_moves(
    folders: Folders,
    library_id: LibraryId = None,
    page: Page = 1,
    page_size: PageSize = 15,
    operation_id: str | None = Query(
        default=None, alias="operationId", min_length=1, max_length=191
    ),
) -> Annotated[SuccessEnvelope[LibraryAdminMoves] | Response, AccessErrors]:
    if isinstance(folders, Response):
        return folders
    rows, more = folders.history(library_id, operation_id, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminMoves(
            items=[LibraryAdminMove.model_validate(row) for row in rows],
            has_more=more,
        )
    )


@router.post("/moves/{operation_id}/cancel", response_model=MoveResult)
def cancel_move(
    folders: Folders,
    operation_id: Annotated[str, Path(min_length=1, max_length=191)],
    library_id: RequiredLibrary,
) -> Annotated[MoveResult | Response, FolderErrors]:
    if isinstance(folders, Response):
        return folders
    with _errors():
        folders.cancel(library_id, operation_id)
    return MoveResult(data=LibraryAdminMoveResult(operation_id=operation_id))
