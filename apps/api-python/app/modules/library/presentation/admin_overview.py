"""Authenticated, scoped views for /admin. List pages contain at most 50 entries."""

from datetime import datetime
from typing import Annotated, Literal

from fastapi import APIRouter, Depends
from fastapi.responses import Response
from sqlalchemy.orm import Session

from app.api.management_access import (
    AccessErrors,
    AdminAccess,
    AdminProjection,
)
from app.api.typed_route import TypedContractRoute
from app.bootstrap.library import admin_overview
from app.contracts.http import SuccessEnvelope
from app.db.session import get_db
from app.modules.library.application.admin_overview import (
    AdminOverview,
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


@router.get("/storage", response_model=SuccessEnvelope[list[LibraryAdminStorage]])
def storage(
    manager: Manager,
) -> Annotated[SuccessEnvelope[list[LibraryAdminStorage]] | Response, AccessErrors]:
    if isinstance(manager, Response):
        return manager
    return SuccessEnvelope(
        data=[LibraryAdminStorage.model_validate(row) for row in manager.storage()]
    )
