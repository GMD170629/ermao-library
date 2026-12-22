"""Management endpoints over the indexed source tree and existing move queue."""

from collections.abc import Iterator
from contextlib import contextmanager
from typing import Annotated

from fastapi import APIRouter, Depends, Path, Query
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
from app.modules.library.application.source_browser import SourceAccessError
from app.modules.library.domain.file_moves import FileMoveError
from app.modules.library.domain.source_nodes import SourceNodePhysicalKind

router = APIRouter(
    prefix="/management/library/folders",
    tags=["library"],
    route_class=TypedContractRoute,
)
Identifier = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=191)
]
FolderErrors = ErrorResponses(
    BasicUnauthorizedError,
    BasicForbiddenError,
    BasicBadRequestError,
    BasicNotFoundError,
    BasicConflictError,
)


class LibraryAdminEntry(AdminProjection):
    id: str
    name: str
    physical_kind: SourceNodePhysicalKind
    observed_size_bytes: int | None


class LibraryAdminFolder(AdminProjection):
    path: str
    up_id: str | None
    total: int
    can_move: bool
    items: list[LibraryAdminEntry]


class LibraryAdminMoveRequest(AdminProjection):
    library_id: Identifier
    node_id: Identifier
    destination: str = Field(min_length=1, max_length=4096)


class LibraryAdminMovePath(AdminProjection):
    source: str
    destination: str


class LibraryAdminMovePreview(AdminProjection):
    plan_id: str
    expires_at_ms: int
    files: int
    books: int
    size_bytes: int
    directories: list[str]
    paths: list[LibraryAdminMovePath]


class LibraryAdminMoveConfirmation(AdminProjection):
    library_id: Identifier
    plan_id: Identifier


class LibraryAdminMoveResult(AdminProjection):
    operation_id: str


class LibraryAdminMove(LibraryAdminMovePath):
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
    except (FileMoveError, SourceAccessError) as error:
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
        if code in {
            "INVALID_RELATIVE_PATH",
            "INVALID_FILE_NAME",
            "PATH_TOO_LONG",
            "PATH_TOO_DEEP",
            "EXTENSION_CHANGE",
        }:
            raise BasicBadRequestError(
                MessageError(code=code, message="请检查目标文件名和目录")
            ) from error
        raise BasicConflictError(
            MessageError(code=code, message="当前文件或目录无法移动")
        ) from error
    except OSError as error:
        capture_exception(error)
        raise BasicConflictError(
            MessageError(code="SOURCE_UNAVAILABLE", message="暂时无法访问目录")
        ) from error


@router.get("", response_model=SuccessEnvelope[LibraryAdminFolder])
def browse_folder(
    folders: Folders,
    library_id: RequiredLibrary,
    page: Page = 1,
    page_size: PageSize = 20,
    parent_id: str | None = Query(
        default=None, alias="parentId", min_length=1, max_length=191
    ),
) -> Annotated[SuccessEnvelope[LibraryAdminFolder] | Response, FolderErrors]:
    if isinstance(folders, Response):
        return folders
    with _errors():
        result = folders.browse(library_id, parent_id, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminFolder(
            path=result.parent.relative_path if result.parent else "",
            up_id=result.parent.parent_id if result.parent else None,
            total=result.total,
            can_move=folders.scope.can_move,
            items=[LibraryAdminEntry.model_validate(row) for row in result.nodes],
        )
    )


@router.post("/preview", response_model=SuccessEnvelope[LibraryAdminMovePreview])
def preview_move(
    folders: Folders, body: LibraryAdminMoveRequest
) -> Annotated[SuccessEnvelope[LibraryAdminMovePreview] | Response, FolderErrors]:
    if isinstance(folders, Response):
        return folders
    with _errors():
        plan = folders.preview(body.library_id, body.node_id, body.destination)
    primary = plan.moves[-1]
    return SuccessEnvelope(
        data=LibraryAdminMovePreview(
            plan_id=plan.id,
            expires_at_ms=plan.expires_at_ms,
            files=sum(move.inventory.file_count for move in plan.moves),
            books=len(primary.source.book_ids),
            size_bytes=sum(move.inventory.byte_count for move in plan.moves),
            directories=list(primary.destination_inspection.missing_directories),
            paths=[
                LibraryAdminMovePath(
                    source=move.source.relative_path,
                    destination=move.destination.relative_path,
                )
                for move in reversed(plan.moves)
            ],
        )
    )


@router.post("/moves", response_model=MoveResult, status_code=202)
def confirm_move(
    folders: Folders, body: LibraryAdminMoveConfirmation
) -> Annotated[MoveResult | Response, FolderErrors]:
    if isinstance(folders, Response):
        return folders
    with _errors():
        operation_id = folders.submit(body.library_id, body.plan_id)
    return MoveResult(data=LibraryAdminMoveResult(operation_id=operation_id))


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
