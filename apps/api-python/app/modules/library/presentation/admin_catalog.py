"""Manager-only, paginated views for editions and source files."""

from datetime import datetime
from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Query
from fastapi.responses import Response
from pydantic import StringConstraints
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
from app.bootstrap.library import admin_catalog
from app.contracts.http import SuccessEnvelope
from app.contracts.http_errors import (
    BasicBadRequestError,
    BasicForbiddenError,
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.exception_diagnostics import capture_exception
from app.db.session import get_db
from app.modules.library.application.admin_catalog import (
    AdminCatalog,
    InvalidEditionSelection,
    ResourceFilter,
    ResourceOrder,
    ResourceQuery,
)
from app.schemas.responses import fail

router = APIRouter(
    prefix="/management/library", tags=["library"], route_class=TypedContractRoute
)


class LibraryAdminGroup(AdminProjection):
    key: str
    title: str
    books: int
    libraries: int
    author: str | None
    authors: int


class LibraryAdminGroups(AdminProjection):
    items: list[LibraryAdminGroup]
    has_more: bool


class LibraryAdminEditionResource(AdminProjection):
    title: str | None
    format: str
    publisher: str | None
    isbn: str | None
    published: str | None
    language: str | None
    pages: int | None


class LibraryAdminEdition(AdminProjection):
    id: str
    title: str
    author: str | None
    library_name: str
    path: str
    series_name: str | None
    series_index: float | None
    imported_at: datetime
    ready: int
    resources: list[LibraryAdminEditionResource]


class LibraryAdminEditions(AdminProjection):
    items: list[LibraryAdminEdition]
    has_more: bool


class LibraryAdminResource(AdminProjection):
    id: str
    book_id: str
    book_title: str | None
    library_name: str
    title: str | None
    format: str
    path: str
    enabled: bool
    state: Literal["PENDING", "READY", "FAILED"]
    files: int
    failed_files: int
    size_bytes: int | None


class LibraryAdminResources(AdminProjection):
    items: list[LibraryAdminResource]
    has_more: bool


class LibraryAdminAsset(AdminProjection):
    id: str
    can_download: bool
    path: str
    size_bytes: int | None
    role: Literal["PRIMARY", "TRACK", "PAGE", "SIDECAR", "SUPPLEMENT"]
    state: Literal["PENDING", "READY", "FAILED"]


class LibraryAdminAssets(AdminProjection):
    items: list[LibraryAdminAsset]
    has_more: bool


def _catalog(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminCatalog | Response:
    if isinstance(scope, Response):
        return scope
    return admin_catalog(db, scope)


Catalog = Annotated[AdminCatalog | Response, Depends(_catalog)]
BookId = Annotated[str | None, Query(alias="bookId", min_length=1, max_length=191)]
SourceNodeId = Annotated[
    str | None, Query(alias="sourceNodeId", min_length=1, max_length=191)
]
Search = Annotated[str, Query(max_length=256)]
Id = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=191)
]
SelectionErrors = ErrorResponses(
    BasicUnauthorizedError, BasicForbiddenError, BasicBadRequestError
)


@router.get("/edition-groups", response_model=SuccessEnvelope[LibraryAdminGroups])
def groups(
    catalog: Catalog, library_id: LibraryId = None, search: Search = "", page: Page = 1
) -> Annotated[SuccessEnvelope[LibraryAdminGroups] | Response, AccessErrors]:
    if isinstance(catalog, Response):
        return catalog
    rows, more = catalog.groups(library_id, search, page)
    return SuccessEnvelope(
        data=LibraryAdminGroups(
            items=[LibraryAdminGroup.model_validate(row) for row in rows], has_more=more
        )
    )


@router.get("/editions", response_model=SuccessEnvelope[LibraryAdminEditions])
def editions(
    catalog: Catalog,
    library_id: LibraryId = None,
    page: Page = 1,
    key: str | None = Query(default=None, min_length=1, max_length=4096),
    ids: list[Id] | None = Query(default=None, alias="bookId", max_length=4),
) -> Annotated[SuccessEnvelope[LibraryAdminEditions] | Response, SelectionErrors]:
    if isinstance(catalog, Response):
        return catalog
    try:
        rows, more = catalog.editions(library_id, key, tuple(ids or ()), page)
    except InvalidEditionSelection as error:
        capture_exception(error, level="debug")
        return fail(
            "请选择一个同名组或最多四本图书",
            status_code=400,
            code="INVALID_EDITION_SELECTION",
        )
    return SuccessEnvelope(
        data=LibraryAdminEditions(
            items=[LibraryAdminEdition.model_validate(row) for row in rows],
            has_more=more,
        )
    )


@router.get("/resource-formats", response_model=SuccessEnvelope[list[str]])
def resource_formats(
    catalog: Catalog,
    library_id: LibraryId = None,
    book_id: BookId = None,
    source_node_id: SourceNodeId = None,
) -> Annotated[SuccessEnvelope[list[str]] | Response, AccessErrors]:
    if isinstance(catalog, Response):
        return catalog
    return SuccessEnvelope(
        data=list(catalog.formats(library_id, book_id, source_node_id))
    )


@router.get("/resources", response_model=SuccessEnvelope[LibraryAdminResources])
def resources(
    catalog: Catalog,
    library_id: LibraryId = None,
    book_id: BookId = None,
    source_node_id: SourceNodeId = None,
    search: Search = "",
    file_format: str | None = Query(
        default=None, alias="format", min_length=1, max_length=32
    ),
    state: ResourceFilter = "all",
    order: ResourceOrder = "recent",
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[SuccessEnvelope[LibraryAdminResources] | Response, AccessErrors]:
    if isinstance(catalog, Response):
        return catalog
    query = ResourceQuery(
        library_id, book_id, search, file_format, state, order, source_node_id
    )
    rows, more = catalog.resources(query, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminResources(
            items=[LibraryAdminResource.model_validate(row) for row in rows],
            has_more=more,
        )
    )


@router.get("/assets", response_model=SuccessEnvelope[LibraryAdminAssets])
def assets(
    catalog: Catalog,
    resource_id: str = Query(alias="resourceId", min_length=1, max_length=191),
    page: Page = 1,
) -> Annotated[SuccessEnvelope[LibraryAdminAssets] | Response, AccessErrors]:
    if isinstance(catalog, Response):
        return catalog
    rows, more = catalog.assets(resource_id, page)
    return SuccessEnvelope(
        data=LibraryAdminAssets(
            items=[LibraryAdminAsset.model_validate(row) for row in rows], has_more=more
        )
    )
