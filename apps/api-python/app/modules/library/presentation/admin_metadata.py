"""Catalog administration for custom fields and publishers."""

from collections.abc import Iterator
from contextlib import contextmanager
from datetime import datetime
from typing import Annotated

from fastapi import APIRouter, Depends, Path, Query
from fastapi.responses import Response
from pydantic import AwareDatetime, Field, StringConstraints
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
from app.bootstrap.library import admin_fields, admin_publishers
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
from app.modules.library.application.admin_metadata import (
    AdminFields,
    AdminPublishers,
    FieldDefinitionDenied,
    FieldFilter,
    FieldNameTaken,
    FieldUnavailable,
    MetadataChanged,
    PublisherSelection,
)
from app.modules.library.domain.custom_fields import FieldKind, InvalidFieldValue
from app.modules.library.domain.facets import MetadataOrder

router = APIRouter(
    prefix="/management/library", tags=["library"], route_class=TypedContractRoute
)
Identifier = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=191)
]
FieldId = Annotated[str, Path(min_length=1, max_length=191)]
Search = Annotated[str, Query(max_length=256)]
Revision = Annotated[int, Field(ge=1, le=2**53 - 1, strict=True)]
FieldLabel = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=64)
]
EditErrors = ErrorResponses(
    BasicUnauthorizedError,
    BasicForbiddenError,
    BasicBadRequestError,
    BasicConflictError,
)


class LibraryAdminField(AdminProjection):
    id: str
    name: str
    kind: FieldKind
    revision: int
    filled: int


class LibraryAdminFields(AdminProjection):
    items: list[LibraryAdminField]
    total: int


class LibraryAdminFieldBook(AdminProjection):
    id: str
    title: str
    author: str | None
    library_name: str
    value: str | None


class LibraryAdminFieldBooks(AdminProjection):
    field: LibraryAdminField
    items: list[LibraryAdminFieldBook]
    total: int


class LibraryAdminNewField(AdminProjection):
    name: FieldLabel
    kind: FieldKind


class LibraryAdminRenameField(AdminProjection):
    revision: Revision
    name: FieldLabel


class LibraryAdminFieldValues(AdminProjection):
    revision: Revision
    book_ids: list[Identifier] = Field(min_length=1, max_length=500)
    value: str | None = Field(max_length=1000)


class LibraryAdminFieldResult(AdminProjection):
    id: str


def _fields(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminFields | Response:
    if isinstance(scope, Response):
        return scope
    return admin_fields(db, scope)


Fields = Annotated[AdminFields | Response, Depends(_fields)]
FieldResult = SuccessEnvelope[LibraryAdminFieldResult]


@contextmanager
def _edit_errors() -> Iterator[None]:
    try:
        yield
    except FieldDefinitionDenied as error:
        capture_exception(error, level="debug")
        raise BasicForbiddenError(
            MessageError(
                message="仅管理员可以管理字段定义", code="FIELD_DEFINITION_DENIED"
            )
        ) from error
    except FieldNameTaken as error:
        capture_exception(error, level="debug")
        raise BasicConflictError(
            MessageError(message="字段名称已存在", code="FIELD_NAME_TAKEN")
        ) from error
    except InvalidFieldValue as error:
        capture_exception(error, level="debug")
        raise BasicBadRequestError(
            MessageError(message="请检查字段名称或填写的值", code="INVALID_FIELD_VALUE")
        ) from error
    except MetadataChanged as error:
        capture_exception(error, level="debug")
        raise BasicConflictError(
            MessageError(
                message="数据或可管理范围已变化，请刷新后重试", code="METADATA_CHANGED"
            )
        ) from error


@router.get("/custom-fields", response_model=SuccessEnvelope[LibraryAdminFields])
def list_fields(
    fields: Fields,
    search: Search = "",
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[SuccessEnvelope[LibraryAdminFields] | Response, AccessErrors]:
    if isinstance(fields, Response):
        return fields
    items, total = fields.fields(search, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminFields(
            items=[LibraryAdminField.model_validate(item) for item in items],
            total=total,
        )
    )


@router.get(
    "/custom-fields/{field_id}/books",
    response_model=SuccessEnvelope[LibraryAdminFieldBooks],
)
def field_books(
    field_id: FieldId,
    fields: Fields,
    library_id: LibraryId = None,
    search: Search = "",
    status: FieldFilter = "all",
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[
    SuccessEnvelope[LibraryAdminFieldBooks] | Response,
    ErrorResponses(BasicUnauthorizedError, BasicForbiddenError, BasicNotFoundError),
]:
    if isinstance(fields, Response):
        return fields
    try:
        result = fields.books(field_id, library_id, search, status, page, page_size)
    except FieldUnavailable as error:
        capture_exception(error, level="debug")
        raise BasicNotFoundError(
            MessageError(message="自定义字段不存在", code="FIELD_UNAVAILABLE")
        ) from error
    return SuccessEnvelope(data=LibraryAdminFieldBooks.model_validate(result))


@router.post("/custom-fields", response_model=FieldResult)
def create_field(
    fields: Fields,
    body: LibraryAdminNewField,
) -> Annotated[FieldResult | Response, EditErrors]:
    if isinstance(fields, Response):
        return fields
    with _edit_errors():
        field_id = fields.create(body.name, body.kind)
    return FieldResult(data=LibraryAdminFieldResult(id=field_id))


@router.patch("/custom-fields/{field_id}", response_model=FieldResult)
def rename_field(
    field_id: FieldId,
    fields: Fields,
    body: LibraryAdminRenameField,
) -> Annotated[FieldResult | Response, EditErrors]:
    if isinstance(fields, Response):
        return fields
    with _edit_errors():
        fields.rename(field_id, body.revision, body.name)
    return FieldResult(data=LibraryAdminFieldResult(id=field_id))


@router.delete("/custom-fields/{field_id}", response_model=FieldResult)
def delete_field(
    field_id: FieldId,
    fields: Fields,
    revision: Annotated[int, Query(ge=1, le=2**53 - 1)],
    filled: Annotated[int, Query(ge=0, le=2**53 - 1)],
) -> Annotated[FieldResult | Response, EditErrors]:
    if isinstance(fields, Response):
        return fields
    with _edit_errors():
        fields.remove(field_id, revision, filled)
    return FieldResult(data=LibraryAdminFieldResult(id=field_id))


@router.put("/custom-fields/{field_id}/values", response_model=FieldResult)
def set_field_values(
    field_id: FieldId,
    fields: Fields,
    body: LibraryAdminFieldValues,
) -> Annotated[FieldResult | Response, EditErrors]:
    if isinstance(fields, Response):
        return fields
    with _edit_errors():
        fields.set_values(field_id, body.revision, tuple(body.book_ids), body.value)
    return FieldResult(data=LibraryAdminFieldResult(id=field_id))


class LibraryAdminPublisher(AdminProjection):
    name: str
    books: int
    resources: int
    updated_at: datetime


class LibraryAdminPublishers(AdminProjection):
    items: list[LibraryAdminPublisher]
    total: int


class LibraryAdminPublisherResource(AdminProjection):
    id: str
    book_id: str
    book_title: str | None
    title: str
    library_name: str
    format: str
    isbn: str | None
    updated_at: datetime


class LibraryAdminPublisherResources(AdminProjection):
    items: list[LibraryAdminPublisherResource]
    total: int


class LibraryAdminPublisherSelection(AdminProjection):
    name: str = Field(min_length=1, max_length=1000)
    resources: int = Field(ge=1, le=2**53 - 1, strict=True)
    updated_at: AwareDatetime


class LibraryAdminPublisherChange(AdminProjection):
    library_id: Identifier | None = None
    resource_id: Identifier | None = None
    selection: list[LibraryAdminPublisherSelection] = Field(min_length=1, max_length=50)
    name: str | None = Field(min_length=1, max_length=1000)


class LibraryAdminPublisherResult(AdminProjection):
    updated: int


def _publishers(
    scope: AdminAccess, db: Session = Depends(get_db)
) -> AdminPublishers | Response:
    if isinstance(scope, Response):
        return scope
    return admin_publishers(db, scope)


Publishers = Annotated[AdminPublishers | Response, Depends(_publishers)]


@router.get("/publishers", response_model=SuccessEnvelope[LibraryAdminPublishers])
def list_publishers(
    publishers: Publishers,
    library_id: LibraryId = None,
    search: Search = "",
    order: MetadataOrder = "books",
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[SuccessEnvelope[LibraryAdminPublishers] | Response, AccessErrors]:
    if isinstance(publishers, Response):
        return publishers
    items, total = publishers.publishers(library_id, search, order, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminPublishers(
            items=[LibraryAdminPublisher.model_validate(item) for item in items],
            total=total,
        )
    )


@router.get(
    "/publishers/resources",
    response_model=SuccessEnvelope[LibraryAdminPublisherResources],
)
def publisher_resources(
    publishers: Publishers,
    name: Annotated[str, Query(min_length=1, max_length=1000)],
    library_id: LibraryId = None,
    page: Page = 1,
    page_size: PageSize = 20,
) -> Annotated[
    SuccessEnvelope[LibraryAdminPublisherResources] | Response, AccessErrors
]:
    if isinstance(publishers, Response):
        return publishers
    items, total = publishers.resources(library_id, name, page, page_size)
    return SuccessEnvelope(
        data=LibraryAdminPublisherResources(
            items=[
                LibraryAdminPublisherResource.model_validate(item) for item in items
            ],
            total=total,
        )
    )


@router.post(
    "/publishers/change", response_model=SuccessEnvelope[LibraryAdminPublisherResult]
)
def change_publisher(
    publishers: Publishers,
    body: LibraryAdminPublisherChange,
) -> Annotated[SuccessEnvelope[LibraryAdminPublisherResult] | Response, EditErrors]:
    if isinstance(publishers, Response):
        return publishers
    with _edit_errors():
        updated = publishers.replace(
            body.library_id,
            tuple(
                PublisherSelection(item.name, item.resources, item.updated_at)
                for item in body.selection
            ),
            body.resource_id,
            body.name,
        )
    return SuccessEnvelope(data=LibraryAdminPublisherResult(updated=updated))
