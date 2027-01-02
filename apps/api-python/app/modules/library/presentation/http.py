"""Book, ReadableResource, and ResourceAsset HTTP adapters."""

from __future__ import annotations

import json
import logging
from dataclasses import asdict
from datetime import UTC, datetime
from typing import Annotated, Literal, cast
from urllib.parse import quote

from anyio import from_thread
from fastapi import APIRouter, Depends, File, Form, Path, Query, Request, UploadFile
from fastapi.responses import Response
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.api.deps import require_user
from app.api.typed_route import TypedContractRoute
from app.bootstrap.library import (
    apply_recognized_metadata,
    browse_book_contents,
    bulk_find_replace,
    bulk_find_replace_preview,
    bulk_metadata,
    bulk_reading_status,
    bulk_shelf_membership,
    dashboard_queries,
    delete_library_facet,
    delete_resource_asset,
    effective_book_cover_paths,
    library_catalog,
    library_filter_options,
    library_filter_schema,
    library_groupings,
    library_navigation_sources,
    list_books,
    merge_library_facets,
    recognize_source_node_metadata,
    rename_library_facet,
    resource_details,
    resource_metadata,
    undo_library_operation,
    update_book,
    update_source_node_metadata,
    update_source_node_presentation,
)
from app.bootstrap.library_resource_actions import (
    bulk_covers,
    regenerate_local_metadata_covers,
    upload_resource_cover,
)
from app.bootstrap.media import build_cover_url_resolver, versioned_cover_url
from app.bootstrap.readable_resource_pipeline import build_readable_resource_pipeline
from app.contracts.library_views import ExternalEntryRef
from app.core.authorization import (
    authorization_context,
    can_access_asset,
    can_access_book,
    can_access_resource,
    can_manage_system,
)
from app.core.config import Settings, get_settings
from app.core.exception_diagnostics import (
    capture_exception,
    exception_message,
    record_exception,
)
from app.db.session import get_db, release_read_transaction
from app.models import LibraryReadableResource
from app.models.auth import User
from app.modules.library.application.asset_commands import (
    ResourceAssetNotFoundError,
)
from app.modules.library.application.book_commands import UpdateBookCommand
from app.modules.library.application.book_contents import (
    BookContentNode,
    BookContentsNotFoundError,
)
from app.modules.library.application.book_list import BookListQuery, ReadingState
from app.modules.library.application.bulk_operations import (
    BookShelfChanges,
    BulkBookAccessError,
    BulkBookAuthorizationError,
    BulkCoverCommand,
    BulkFindReplaceCommand,
    BulkMetadataCommand,
    BulkReadingStatusCommand,
    BulkShelfMembershipCommand,
    InvalidBulkBookOperationError,
)
from app.modules.library.application.catalog import ListCatalogFacets
from app.modules.library.application.commands.manage_source_tree import (
    DeleteBookSourcesCommand,
    SourceFileDeletionError,
)
from app.modules.library.application.filter_ast import (
    InvalidFilterExpression,
    parse_filter_expression,
)
from app.modules.library.application.local_cover_regeneration import (
    LocalCoverRegenerationResult,
    LocalCoverUnavailableError,
    SourceNodeNotFoundError,
)
from app.modules.library.application.management_commands import (
    InvalidLibraryOperationError,
    LibraryOperationAuthorizationError,
    LibraryOperationNotFoundError,
)
from app.modules.library.application.recognized_metadata import (
    ApplyRecognizedMetadataCommand,
    InvalidRecognizedMetadataError,
    RecognizedMetadataAuthorizationError,
    RecognizedMetadataCandidate,
    RecognizedMetadataTargetNotFoundError,
)
from app.modules.library.application.resource_commands import (
    BookNotFoundError,
    InvalidResourceChangeError,
    LibraryActor,
    LibraryAuthorizationError,
    ResourceMetadataChanges,
    ResourceNotFoundError,
    update_resource,
)
from app.modules.library.application.resource_cover import (
    MAX_RESOURCE_COVER_BYTES,
    InvalidResourceCover,
    UploadResourceCoverCommand,
)
from app.modules.library.application.resource_details import (
    ResourceDetailAccessScope,
    ResourceDetailNotFoundError,
)
from app.modules.library.application.source_node_commands import (
    MAX_SOURCE_NODE_COVER_BYTES,
    InvalidSourceNodeCover,
    InvalidSourceNodeTitle,
    SourceNodeMetadataChanges,
)
from app.modules.library.application.source_node_metadata_recognition import (
    MetadataProviderSearchError,
    SourceNodeMetadataCandidate,
)
from app.modules.library.domain.facets import InvalidLibraryFacetRequest, MetadataOrder
from app.modules.library.presentation.filter_mappers import (
    filter_options_payload,
    filter_schema_payload,
)
from app.modules.library.presentation.schemas import (
    ApplyRecognizedMetadataPayload,
    ApplyRecognizedMetadataRequest,
    ApplyRecognizedMetadataResponse,
    AssetDeletedResponse,
    AssetsPayload,
    AssetsResponse,
    BookContentEntryView,
    BookContentsPayload,
    BookContentsResponse,
    BookImportStatusSummary,
    BookPayload,
    BookResponse,
    BookshelfBookSummary,
    BookShelfChangesPayload,
    BookShelfChangesRequest,
    BookShelfChangesResponse,
    BooksPayload,
    BooksResponse,
    BookView,
    BulkBookCoverPayload,
    BulkBookCoverResponse,
    BulkBookFindReplacePreviewPayload,
    BulkBookFindReplacePreviewResponse,
    BulkBookFindReplaceRequest,
    BulkBookMetadataRequest,
    BulkBookOperationPayload,
    BulkBookOperationResponse,
    BulkBookReadingStatusRequest,
    BulkBookShelfMembershipRequest,
    BulkBookSourceDeletePayload,
    BulkBookSourceDeleteRequest,
    BulkBookSourceDeleteResponse,
    ContinueReadingItem,
    ContinueReadingPayload,
    ContinueReadingResponse,
    DashboardBooksPayload,
    DashboardBooksResponse,
    FilterOptionsResponse,
    FilterSchemaResponse,
    LibraryAdminBook,
    LibraryFacetDeletePayload,
    LibraryFacetDeleteResponse,
    LibraryFacetMergePayload,
    LibraryFacetMergeResponse,
    LibraryFacetPagePayload,
    LibraryFacetPageResponse,
    LibraryFacetRenamePayload,
    LibraryFacetRenameResponse,
    LibraryFacetView,
    LibraryGroupingBookView,
    LibraryGroupingPagePayload,
    LibraryGroupingPageResponse,
    LibraryGroupingView,
    LibraryNavigationSourcePayload,
    LibraryNavigationSourcesPayload,
    LibraryNavigationSourcesResponse,
    LibraryOperationUndoPayload,
    LibraryOperationUndoResponse,
    LocalCoverRegenerationPayload,
    LocalCoverRegenerationResponse,
    ManagementBookListSummary,
    MergeLibraryFacetsRequest,
    MetadataIdentityView,
    ReadingUnitsResponse,
    RenameLibraryFacetRequest,
    ResourceAssetView,
    ResourceDeletedResponse,
    ResourcePayload,
    ResourceResponse,
    ResourcesPayload,
    ResourcesResponse,
    ResourceView,
    SourceNodeMetadataCandidateView,
    SourceNodeMetadataSearchPayload,
    SourceNodeMetadataSearchRequest,
    SourceNodeMetadataSearchResponse,
    SourceNodeMetadataUpdatedPayload,
    SourceNodeMetadataUpdatedResponse,
    UpdateBookRequest,
    UpdateResourceRequest,
    UpdateSourceNodeMetadataRequest,
)
from app.modules.library.presentation.views import (
    book_view,
    bookshelf_book_list_view,
    bookshelf_item_views,
    get_book,
    list_resource_views,
    management_book_list_view,
    resource_view,
)
from app.modules.metadata.public import selected_provider_entries
from app.modules.publications.public import (
    PublicationCorruptError,
    PublicationNotFoundError,
    PublicationReadError,
    PublicationResourceTooLargeError,
    PublicationUnsupportedError,
)
from app.modules.reader.public import presentation_json
from app.schemas.responses import fail, ok

router = APIRouter(tags=["library"], route_class=TypedContractRoute)
LOGGER = logging.getLogger(__name__)
DatabaseSession = Annotated[Session, Depends(get_db)]
ApplicationSettings = Annotated[Settings, Depends(get_settings)]


def _auth(db: Session, request: Request, settings: Settings):
    return require_user(db, request, settings)


def _actor(db: Session, user: User) -> LibraryActor:
    context = authorization_context(db, user)
    return LibraryActor(
        user_id=context.user_id,
        can_manage_system=context.can_manage_system,
        is_admin=context.is_admin,
        can_view_manual_imports=context.can_view_manual_imports,
        library_ids=context.library_ids,
    )


def _require_manager(user: User):
    if not can_manage_system(user):
        return fail("需要系统管理权限", status_code=403, code="SYSTEM_MANAGER_REQUIRED")
    return None


def _book_contract(value: object) -> BookView:
    return BookView.model_validate(value)


def _bookshelf_book_contract(value: object) -> BookshelfBookSummary:
    return BookshelfBookSummary.model_validate(value)


def _management_book_contract(value: object) -> ManagementBookListSummary:
    return ManagementBookListSummary.model_validate(value)


def _resource_contract(value: object) -> ResourceView:
    return ResourceView.model_validate(value)


def _asset_contract(value: object) -> ResourceAssetView:
    return ResourceAssetView.model_validate(value)


def _book_response(value: object) -> BookResponse:
    return cast(BookResponse, value)


def _bulk_source_delete_response(value: object) -> BulkBookSourceDeleteResponse:
    return cast(BulkBookSourceDeleteResponse, value)


def _books_response(value: object) -> BooksResponse:
    return cast(BooksResponse, value)


def _resources_response(value: object) -> ResourcesResponse:
    return cast(ResourcesResponse, value)


def _book_contents_response(value: object) -> BookContentsResponse:
    return cast(BookContentsResponse, value)


def _source_node_updated_response(value: object) -> SourceNodeMetadataUpdatedResponse:
    return cast(SourceNodeMetadataUpdatedResponse, value)


def _source_node_search_response(value: object) -> SourceNodeMetadataSearchResponse:
    return cast(SourceNodeMetadataSearchResponse, value)


def _recognized_metadata_response(value: object) -> ApplyRecognizedMetadataResponse:
    return cast(ApplyRecognizedMetadataResponse, value)


def _book_content_entry(value: object) -> BookContentEntryView:
    return BookContentEntryView.model_validate(value)


def _resource_response(value: object) -> ResourceResponse:
    return cast(ResourceResponse, value)


def _assets_response(value: object) -> AssetsResponse:
    return cast(AssetsResponse, value)


def _cover_response(value: object) -> LocalCoverRegenerationResponse:
    return cast(LocalCoverRegenerationResponse, value)


def _cover_payload(
    result: LocalCoverRegenerationResult,
) -> LocalCoverRegenerationPayload:
    return LocalCoverRegenerationPayload.model_validate(asdict(result))


def _deleted_response(value: object) -> ResourceDeletedResponse:
    return cast(ResourceDeletedResponse, value)


def _reading_units_response(value: object) -> ReadingUnitsResponse:
    return cast(ReadingUnitsResponse, value)


def _publication_navigation_error(error: Exception):
    if isinstance(error, PublicationNotFoundError):
        return fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
    if isinstance(error, PublicationUnsupportedError):
        return fail(
            "当前图书格式暂不支持目录解析",
            status_code=422,
            code="PUBLICATION_UNSUPPORTED",
        )
    if isinstance(error, PublicationResourceTooLargeError):
        code = getattr(error, "code", "PUBLICATION_RESOURCE_TOO_LARGE")
        rule_id = getattr(error, "rule_id", None)
        corrupt_params: dict[str, object] | None = (
            {"ruleId": rule_id} if isinstance(rule_id, str) else None
        )
        return fail(
            "图书文件超过可解析大小限制",
            status_code=413,
            code=code,
            params=corrupt_params,
        )
    if isinstance(error, PublicationReadError):
        return fail(
            "图书文件暂时无法读取",
            status_code=503,
            code="PUBLICATION_READ_FAILED",
        )
    if isinstance(error, PublicationCorruptError):
        code = getattr(error, "code", PublicationCorruptError.code)
        rule_id = getattr(error, "rule_id", None)
        params: dict[str, object] | None = (
            {"ruleId": rule_id} if isinstance(rule_id, str) else None
        )
        return fail(
            "图书文件无法解析",
            status_code=422,
            code=code,
            params=params,
        )
    return fail("图书目录解析失败", status_code=422, code="PUBLICATION_PARSE_FAILED")


def _asset_deleted_response(value: object) -> AssetDeletedResponse:
    return cast(AssetDeletedResponse, value)


def _facet_page_response(value: object) -> LibraryFacetPageResponse:
    return cast(LibraryFacetPageResponse, value)


def _facet_merge_response(value: object) -> LibraryFacetMergeResponse:
    return cast(LibraryFacetMergeResponse, value)


def _facet_rename_response(value: object) -> LibraryFacetRenameResponse:
    return cast(LibraryFacetRenameResponse, value)


def _facet_delete_response(value: object) -> LibraryFacetDeleteResponse:
    return cast(LibraryFacetDeleteResponse, value)


def _bulk_operation_response(value: object) -> BulkBookOperationResponse:
    return cast(BulkBookOperationResponse, value)


def _bulk_preview_response(value: object) -> BulkBookFindReplacePreviewResponse:
    return cast(BulkBookFindReplacePreviewResponse, value)


def _bulk_cover_response(value: object) -> BulkBookCoverResponse:
    return cast(BulkBookCoverResponse, value)


def _operation_undo_response(value: object) -> LibraryOperationUndoResponse:
    return cast(LibraryOperationUndoResponse, value)


def _grouping_page_response(value: object) -> LibraryGroupingPageResponse:
    return cast(LibraryGroupingPageResponse, value)


def _filter_options_response(value: object) -> FilterOptionsResponse:
    return cast(FilterOptionsResponse, value)


def _dashboard_books_response(value: object) -> DashboardBooksResponse:
    return cast(DashboardBooksResponse, value)


def _continue_reading_response(value: object) -> ContinueReadingResponse:
    return cast(ContinueReadingResponse, value)


def _bulk_error(error: Exception):
    if isinstance(error, BulkBookAuthorizationError):
        return fail(
            "需要系统管理权限",
            status_code=403,
            code="SYSTEM_MANAGER_REQUIRED",
        )
    if isinstance(error, BulkBookAccessError):
        return fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
    return fail(
        str(error),
        status_code=422,
        code="INVALID_BULK_BOOK_OPERATION",
    )


@router.get("/dashboard/recent-books", response_model=DashboardBooksResponse)
def get_dashboard_recent_books(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    limit: int = Query(default=10, ge=1, le=50),
) -> DashboardBooksResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _dashboard_books_response(auth_error)
    items = dashboard_queries(db).recent_books(
        context=authorization_context(db, user),
        limit=limit,
    )
    return DashboardBooksResponse(
        data=DashboardBooksPayload.model_validate(
            {
                "books": bookshelf_item_views(
                    items, cover_url_resolver=build_cover_url_resolver(settings)
                )
            }
        )
    )


@router.get("/dashboard/recent-reading", response_model=DashboardBooksResponse)
def get_dashboard_recent_reading(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    limit: int = Query(default=10, ge=1, le=50),
) -> DashboardBooksResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _dashboard_books_response(auth_error)
    items = dashboard_queries(db).recent_reading(
        context=authorization_context(db, user),
        user_id=user.id,
        limit=limit,
    )
    return DashboardBooksResponse(
        data=DashboardBooksPayload.model_validate(
            {
                "books": bookshelf_item_views(
                    items, cover_url_resolver=build_cover_url_resolver(settings)
                )
            }
        )
    )


@router.get("/dashboard/continue-reading", response_model=ContinueReadingResponse)
def get_dashboard_continue_reading(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> ContinueReadingResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _continue_reading_response(auth_error)
    item = dashboard_queries(db).continue_reading(
        context=authorization_context(db, user),
        user_id=user.id,
    )
    return ContinueReadingResponse(
        data=ContinueReadingPayload(
            item=(
                ContinueReadingItem(
                    bookId=item.book_id,
                    title=item.title,
                    author=item.author,
                    coverUrl=versioned_cover_url(
                        f"/api/books/{quote(item.book_id, safe='')}/cover",
                        effective_book_cover_paths(db, (item.book_id,)).get(
                            item.book_id
                        ),
                        settings,
                        size="medium",
                    ),
                    resourceFormat=item.resource_format,
                    readerType=item.reader_type,
                    resumeResourceId=item.resource_id,
                    progress=item.progress,
                    lastReadAt=item.updated_at,
                    chapter=None,
                    resourceTitle=item.resource_title,
                    narrator=item.narrator,
                )
                if item is not None
                else None
            )
        )
    )


@router.post(
    "/library/operations/books/metadata",
    response_model=BulkBookOperationResponse,
)
def execute_bulk_book_metadata(
    payload: BulkBookMetadataRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BulkBookOperationResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _bulk_operation_response(auth_error)
    try:
        result = bulk_metadata(db).execute(
            BulkMetadataCommand(
                context=authorization_context(db, user),
                book_ids=tuple(payload.ids),
                fields=payload.fields,
                add_tags=tuple(payload.add_tags),
                remove_tags=tuple(payload.remove_tags),
            )
        )
    except (
        BulkBookAccessError,
        BulkBookAuthorizationError,
        InvalidBulkBookOperationError,
    ) as error:
        capture_exception(error)
        return _bulk_operation_response(_bulk_error(error))
    return BulkBookOperationResponse(
        data=BulkBookOperationPayload.model_validate(asdict(result))
    )


@router.post(
    "/library/operations/books/delete-sources",
    response_model=BulkBookSourceDeleteResponse,
)
def execute_bulk_book_source_delete(
    payload: BulkBookSourceDeleteRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BulkBookSourceDeleteResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _bulk_source_delete_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _bulk_source_delete_response(manager_error)
    try:
        result = build_readable_resource_pipeline(db).delete_book_sources.execute(
            DeleteBookSourcesCommand(
                context=authorization_context(db, user),
                book_ids=tuple(payload.ids),
            )
        )
    except SourceFileDeletionError as error:
        capture_exception(error)
        return _bulk_source_delete_response(
            fail(
                exception_message(error),
                status_code=409,
                code=type(error).__name__,
            )
        )
    if not result.ok:
        return _bulk_source_delete_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    return BulkBookSourceDeleteResponse(
        data=BulkBookSourceDeletePayload(
            deleted=len(result.deleted_book_ids),
            deletedBookIds=list(result.deleted_book_ids),
        )
    )


def _find_replace_command(
    payload: BulkBookFindReplaceRequest,
    *,
    context,
) -> BulkFindReplaceCommand:
    return BulkFindReplaceCommand(
        context=context,
        book_ids=tuple(payload.ids),
        field=payload.field,
        find=payload.find,
        replacement=payload.replacement,
        regex=payload.regex,
        case_sensitive=payload.case_sensitive,
        start_number=payload.start_number,
    )


@router.post(
    "/library/operations/books/find-replace-preview",
    response_model=BulkBookFindReplacePreviewResponse,
)
def preview_bulk_book_find_replace(
    payload: BulkBookFindReplaceRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BulkBookFindReplacePreviewResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _bulk_preview_response(auth_error)
    try:
        result = bulk_find_replace_preview(db).execute(
            _find_replace_command(
                payload,
                context=authorization_context(db, user),
            )
        )
    except (
        BulkBookAccessError,
        BulkBookAuthorizationError,
        InvalidBulkBookOperationError,
    ) as error:
        capture_exception(error)
        return _bulk_preview_response(_bulk_error(error))
    return BulkBookFindReplacePreviewResponse(
        data=BulkBookFindReplacePreviewPayload.model_validate(asdict(result))
    )


@router.post(
    "/library/operations/books/find-replace",
    response_model=BulkBookOperationResponse,
)
def execute_bulk_book_find_replace(
    payload: BulkBookFindReplaceRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BulkBookOperationResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _bulk_operation_response(auth_error)
    try:
        result = bulk_find_replace(db).execute(
            _find_replace_command(
                payload,
                context=authorization_context(db, user),
            )
        )
    except (
        BulkBookAccessError,
        BulkBookAuthorizationError,
        InvalidBulkBookOperationError,
    ) as error:
        capture_exception(error)
        return _bulk_operation_response(_bulk_error(error))
    return BulkBookOperationResponse(
        data=BulkBookOperationPayload.model_validate(asdict(result))
    )


@router.post(
    "/library/operations/books/shelf-membership",
    response_model=BulkBookOperationResponse,
)
def execute_bulk_book_shelf_membership(
    payload: BulkBookShelfMembershipRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BulkBookOperationResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _bulk_operation_response(auth_error)
    try:
        result = bulk_shelf_membership(db).execute(
            BulkShelfMembershipCommand(
                context=authorization_context(db, user),
                book_ids=tuple(payload.ids),
                shelf_id=payload.shelf_id,
                membership=payload.membership,
            )
        )
    except (BulkBookAccessError, InvalidBulkBookOperationError) as error:
        capture_exception(error)
        return _bulk_operation_response(_bulk_error(error))
    return BulkBookOperationResponse(
        data=BulkBookOperationPayload.model_validate(asdict(result))
    )


@router.patch(
    "/books/{book_id}/shelf-memberships",
    response_model=BookShelfChangesResponse,
)
def update_book_shelves(
    book_id: Annotated[str, Path(min_length=1, max_length=191, pattern=r"\S")],
    payload: BookShelfChangesRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BookShelfChangesResponse | Response:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    try:
        updated = bulk_shelf_membership(db).for_book(
            BookShelfChanges(
                context=authorization_context(db, user),
                book_id=book_id,
                add_shelf_ids=tuple(payload.add_shelf_ids),
                remove_shelf_ids=tuple(payload.remove_shelf_ids),
            )
        )
    except (BulkBookAccessError, InvalidBulkBookOperationError) as error:
        capture_exception(error)
        return _bulk_error(error)
    return BookShelfChangesResponse(data=BookShelfChangesPayload(updated=updated))


@router.post(
    "/library/operations/books/reading-status",
    response_model=BulkBookOperationResponse,
)
def execute_bulk_book_reading_status(
    payload: BulkBookReadingStatusRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BulkBookOperationResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _bulk_operation_response(auth_error)
    try:
        result = bulk_reading_status(db).execute(
            BulkReadingStatusCommand(
                context=authorization_context(db, user),
                book_ids=tuple(payload.ids),
                status=payload.status,
            )
        )
    except (BulkBookAccessError, InvalidBulkBookOperationError) as error:
        capture_exception(error)
        return _bulk_operation_response(_bulk_error(error))
    return BulkBookOperationResponse(
        data=BulkBookOperationPayload.model_validate(asdict(result))
    )


@router.post(
    "/library/operations/books/covers",
    response_model=BulkBookCoverResponse,
)
async def execute_bulk_book_covers(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    ids: Annotated[str, Form()],
    action: Annotated[Literal["crop", "regenerate", "compress", "replace"], Form()],
    ratio: Annotated[str, Form()] = "2:3",
    quality: Annotated[int, Form(ge=40, le=95)] = 82,
    maxDimension: Annotated[int, Form(ge=600, le=3200)] = 1600,
    cover: Annotated[UploadFile | None, File()] = None,
) -> BulkBookCoverResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _bulk_cover_response(auth_error)
    try:
        raw_ids = json.loads(ids)
    except (json.JSONDecodeError, TypeError) as _caught_error:
        capture_exception(_caught_error)
        return _bulk_cover_response(
            fail(
                "图书选择无效",
                status_code=422,
                code="INVALID_BULK_BOOK_OPERATION",
            )
        )
    if not isinstance(raw_ids, list) or any(
        not isinstance(book_id, str) for book_id in raw_ids
    ):
        return _bulk_cover_response(
            fail(
                "图书选择无效",
                status_code=422,
                code="INVALID_BULK_BOOK_OPERATION",
            )
        )
    access = authorization_context(db, user)
    release_read_transaction(db)
    cover_content = None
    if cover is not None:
        cover_content = await cover.read(12 * 1024 * 1024 + 1)
        await cover.close()
    try:
        result = bulk_covers(db, settings).execute(
            BulkCoverCommand(
                context=access,
                book_ids=tuple(raw_ids),
                action=action,
                ratio=ratio,
                quality=quality,
                max_dimension=maxDimension,
                cover_content=cover_content,
            )
        )
    except (
        BulkBookAccessError,
        BulkBookAuthorizationError,
        InvalidBulkBookOperationError,
    ) as error:
        capture_exception(error)
        return _bulk_cover_response(_bulk_error(error))
    return BulkBookCoverResponse(
        data=BulkBookCoverPayload.model_validate(asdict(result))
    )


@router.post(
    "/library/operations/{operation_id}/undo",
    response_model=LibraryOperationUndoResponse,
)
def undo_operation(
    operation_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> LibraryOperationUndoResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _operation_undo_response(auth_error)
    try:
        result = undo_library_operation(db).execute(
            operation_id,
            user.id,
            can_manage_system=can_manage_system(user),
        )
    except LibraryOperationNotFoundError as _caught_error:
        capture_exception(_caught_error)
        return _operation_undo_response(
            fail("操作记录不存在", status_code=404, code="OPERATION_NOT_FOUND")
        )
    except LibraryOperationAuthorizationError as _caught_error:
        capture_exception(_caught_error)
        return _operation_undo_response(
            fail("无权撤销该操作", status_code=403, code="OPERATION_UNDO_FORBIDDEN")
        )
    except InvalidLibraryOperationError as error:
        capture_exception(error)
        return _operation_undo_response(
            fail(str(error), status_code=409, code="OPERATION_NOT_UNDOABLE")
        )
    return LibraryOperationUndoResponse(
        data=LibraryOperationUndoPayload.model_validate(result)
    )


FacetLibrary = Annotated[
    str | None, Query(alias="libraryId", min_length=1, max_length=191)
]
FacetVersions = Annotated[list[str] | None, Query(alias="version", max_length=100)]


@router.get("/library/facets", response_model=LibraryFacetPageResponse)
def list_library_facets(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    kind: str = Query(...),
    search: str = "",
    page: int = Query(default=1, ge=1),
    pageSize: int = Query(default=20, ge=1, le=100),
    library_id: FacetLibrary = None,
    order: MetadataOrder = "name",
    management: bool = False,
) -> LibraryFacetPageResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _facet_page_response(auth_error)
    try:
        result = ListCatalogFacets(library_catalog(db)).execute(
            context=authorization_context(db, user),
            library_id=library_id,
            order=order,
            management=management,
            kind=kind,
            search=search,
            page=page,
            page_size=pageSize,
        )
    except InvalidLibraryFacetRequest as error:
        capture_exception(error)
        return _facet_page_response(
            fail(str(error), status_code=422, code="INVALID_LIBRARY_FACET_QUERY")
        )
    return LibraryFacetPageResponse(
        data=LibraryFacetPagePayload(
            facets=[
                LibraryFacetView(
                    id=facet.id,
                    kind=facet.kind,
                    name=facet.name,
                    normalizedName=facet.normalized_name,
                    aliases=list(facet.aliases),
                    bookCount=facet.book_count,
                    updatedAt=facet.updated_at,
                    editVersion=facet.edit_version,
                )
                for facet in result.facets
            ],
            page=result.page,
            pageSize=result.page_size,
            total=result.total,
            totalPages=max(
                1, (result.total + result.page_size - 1) // result.page_size
            ),
        )
    )


@router.get("/library/groupings", response_model=LibraryGroupingPageResponse)
def list_library_groupings(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    kind: str = Query(...),
    search: str = "",
    page: int = Query(default=1, ge=1),
    pageSize: int = Query(default=48, ge=1, le=100),
) -> LibraryGroupingPageResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _grouping_page_response(auth_error)
    try:
        result = library_groupings(db).execute(
            context=authorization_context(db, user),
            kind=kind,
            search=search,
            page=page,
            page_size=pageSize,
        )
    except InvalidLibraryFacetRequest as error:
        capture_exception(error)
        return _grouping_page_response(
            fail(str(error), status_code=422, code="INVALID_LIBRARY_GROUPING_QUERY")
        )
    cover_paths = effective_book_cover_paths(
        db,
        tuple(
            book.id for group in result.groups for book in group.representative_books
        ),
    )
    return LibraryGroupingPageResponse(
        data=LibraryGroupingPagePayload(
            groups=[
                LibraryGroupingView(
                    id=group.id,
                    name=group.name,
                    bookCount=group.book_count,
                    updatedAt=group.updated_at,
                    representativeBooks=[
                        LibraryGroupingBookView(
                            id=book.id,
                            title=book.title,
                            author=book.author,
                            coverUrl=(
                                versioned_cover_url(
                                    f"/api/books/{quote(book.id, safe='')}/cover",
                                    cover_paths.get(book.id),
                                    settings,
                                    size="medium",
                                )
                            ),
                            updatedAt=book.updated_at,
                        )
                        for book in group.representative_books
                    ],
                )
                for group in result.groups
            ],
            page=page,
            pageSize=pageSize,
            total=result.total,
            totalPages=max(1, (result.total + pageSize - 1) // pageSize),
        )
    )


@router.get(
    "/library/navigation-sources", response_model=LibraryNavigationSourcesResponse
)
def get_library_navigation_sources(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> LibraryNavigationSourcesResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return cast(LibraryNavigationSourcesResponse, auth_error)
    sources = library_navigation_sources(db).execute(authorization_context(db, user))
    return LibraryNavigationSourcesResponse(
        data=LibraryNavigationSourcesPayload(
            sources=[
                LibraryNavigationSourcePayload(id=source.id, name=source.name)
                for source in sources
            ]
        )
    )


@router.get("/library/filter-schema", response_model=FilterSchemaResponse)
def get_library_filter_schema(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> FilterSchemaResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return cast(FilterSchemaResponse, auth_error)
    schema = library_filter_schema(db).execute(authorization_context(db, user))
    return FilterSchemaResponse(data=filter_schema_payload(schema))


@router.get("/library/filter-options", response_model=FilterOptionsResponse)
def get_library_filter_options(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    source: Literal["authors", "tags", "series"] = Query(...),
    query: str = "",
    limit: int = Query(default=20, ge=1, le=50),
) -> FilterOptionsResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _filter_options_response(auth_error)
    try:
        result = library_filter_options(db).execute(
            authorization_context(db, user),
            source=source,
            query=query,
            limit=limit,
        )
    except InvalidLibraryFacetRequest as error:
        capture_exception(error)
        return _filter_options_response(
            fail(str(error), status_code=422, code="INVALID_LIBRARY_FILTER_QUERY")
        )
    return FilterOptionsResponse(data=filter_options_payload(result))


@router.post("/library/facets/merge", response_model=LibraryFacetMergeResponse)
def merge_facets(
    payload: MergeLibraryFacetsRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    library_id: FacetLibrary = None,
    versions: FacetVersions = None,
) -> LibraryFacetMergeResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _facet_merge_response(auth_error)
    if manager_error := _require_manager(user):
        return _facet_merge_response(manager_error)
    try:
        result = merge_library_facets(db).execute(
            payload.kind,
            payload.source_ids,
            payload.target_id,
            authorization_context(db, user),
            library_id,
            tuple(versions or ()),
        )
    except InvalidLibraryFacetRequest as error:
        capture_exception(error)
        return _facet_merge_response(
            fail(str(error), status_code=422, code="INVALID_LIBRARY_FACET_MUTATION")
        )
    return LibraryFacetMergeResponse(
        data=LibraryFacetMergePayload.model_validate(result)
    )


@router.patch("/library/facets/{facet_id}", response_model=LibraryFacetRenameResponse)
def rename_facet(
    facet_id: str,
    payload: RenameLibraryFacetRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    library_id: FacetLibrary = None,
    versions: FacetVersions = None,
) -> LibraryFacetRenameResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _facet_rename_response(auth_error)
    if manager_error := _require_manager(user):
        return _facet_rename_response(manager_error)
    try:
        result = rename_library_facet(db).execute(
            facet_id,
            payload.name,
            authorization_context(db, user),
            library_id,
            tuple(versions or ()),
        )
    except InvalidLibraryFacetRequest as error:
        capture_exception(error)
        return _facet_rename_response(
            fail(str(error), status_code=422, code="INVALID_LIBRARY_FACET_MUTATION")
        )
    return LibraryFacetRenameResponse(
        data=LibraryFacetRenamePayload.model_validate(result)
    )


@router.delete("/library/facets/{facet_id}", response_model=LibraryFacetDeleteResponse)
def delete_facet(
    facet_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    library_id: FacetLibrary = None,
    versions: FacetVersions = None,
) -> LibraryFacetDeleteResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _facet_delete_response(auth_error)
    if manager_error := _require_manager(user):
        return _facet_delete_response(manager_error)
    try:
        result = delete_library_facet(db).execute(
            facet_id, authorization_context(db, user), library_id, tuple(versions or ())
        )
    except InvalidLibraryFacetRequest as error:
        capture_exception(error)
        return _facet_delete_response(
            fail(str(error), status_code=422, code="INVALID_LIBRARY_FACET_MUTATION")
        )
    return LibraryFacetDeleteResponse(
        data=LibraryFacetDeletePayload.model_validate(result)
    )


@router.get("/books", response_model=BooksResponse)
def list_library_books(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    page: int = Query(default=1, ge=1),
    pageSize: int = Query(default=50, ge=0, le=500),
    search: str | None = None,
    sort: str = "updated",
    sortDirection: Literal["asc", "desc"] | None = None,
    visibility: Literal["active", "ignored"] = "active",
    status: ReadingState | None = None,
    seriesName: str | None = None,
    facetKind: str | None = None,
    facetId: str | None = None,
    filters: str | None = None,
    view: Literal[
        "full", "bookshelf", "management", "admin", "search", "import-status"
    ] = "full",
    library_id: str | None = Query(
        default=None, alias="libraryId", min_length=1, max_length=191
    ),
) -> BooksResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _books_response(auth_error)
    if view == "admin":
        denied = _require_manager(user)
        if denied:
            return _books_response(denied)
        if visibility != "active" or not 1 <= pageSize <= 100:
            return _books_response(
                fail(
                    "管理列表参数无效", status_code=422, code="INVALID_ADMIN_BOOK_PAGE"
                )
            )
    filter_expression = None
    if filters:
        try:
            filter_payload = json.loads(filters)
            filter_expression = parse_filter_expression(filter_payload)
        except (InvalidFilterExpression, json.JSONDecodeError) as _caught_error:
            capture_exception(_caught_error)
            return _books_response(
                fail(
                    "筛选参数无效",
                    status_code=422,
                    code="INVALID_LIBRARY_FILTER",
                )
            )
    result = list_books(
        db,
        user,
        BookListQuery(
            page=page,
            requested_page_size=pageSize if pageSize > 0 else None,
            search=search,
            keyword=None,
            sort=sort,
            sort_direction=sortDirection,
            visibility=visibility,
            status=status,
            series_name=seriesName,
            facet_kind=facetKind,
            facet_id=facetId,
            filter_expression=filter_expression,
            projection=view,
            library_id=library_id,
        ),
    )
    books: list[
        BookView
        | BookshelfBookSummary
        | ManagementBookListSummary
        | BookImportStatusSummary
    ] = []
    if view in {"bookshelf", "search"}:
        for item in result.books:
            books.append(
                _bookshelf_book_contract(
                    bookshelf_book_list_view(
                        item, cover_url_resolver=build_cover_url_resolver(settings)
                    )
                )
            )
    elif view == "import-status":
        books.extend(
            BookImportStatusSummary.model_validate(item) for item in result.books
        )
    elif view in {"management", "admin"}:
        resolver = build_cover_url_resolver(settings)
        for item in result.books:
            summary = management_book_list_view(item, cover_url_resolver=resolver)
            if view == "admin":
                books.append(
                    LibraryAdminBook.model_validate(
                        {
                            **summary,
                            "libraryName": item["libraryName"],
                            "seriesIndex": item["seriesIndex"],
                            "formats": item["formats"],
                        }
                    )
                )
            else:
                books.append(_management_book_contract(summary))
    else:
        for item in result.books:
            books.append(
                _book_contract(book_view(db, dict(item), user.id, settings=settings))
            )
    return BooksResponse(
        data=BooksPayload(
            books=books,
            page=result.page,
            pageSize=result.page_size,
            total=result.total,
            totalPages=result.total_pages,
        )
    )


@router.get("/books/{book_id}", response_model=BookResponse)
def get_library_book(
    book_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BookResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _book_response(auth_error)
    if not can_access_book(db, user, book_id):
        return _book_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    book = get_book(db, book_id)
    if book is None:
        return _book_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    return BookResponse(
        data=BookPayload(
            book=_book_contract(book_view(db, dict(book), user.id, settings=settings))
        )
    )


@router.get("/books/{book_id}/contents", response_model=BookContentsResponse)
def browse_library_book_contents(
    book_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    sourceNodeId: str | None = None,
    sort: Literal["name", "type", "updated", "size"] = "name",
    direction: Literal["asc", "desc"] = "asc",
    page: int = Query(default=1, ge=1),
    pageSize: int = Query(default=100, ge=1, le=200),
) -> BookContentsResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _book_contents_response(auth_error)
    if not can_access_book(db, user, book_id):
        return _book_contents_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    try:
        result = browse_book_contents(db).execute(
            book_id=book_id,
            source_node_id=sourceNodeId,
            sort=sort,
            direction=direction,
            page=page,
            page_size=pageSize,
        )
    except BookContentsNotFoundError as _caught_error:
        capture_exception(_caught_error)
        return _book_contents_response(
            fail("图书目录不存在", status_code=404, code="BOOK_CONTENTS_NOT_FOUND")
        )

    def entry(node: BookContentNode) -> BookContentEntryView:
        values = asdict(node)
        physical_kind = str(values.pop("physical_kind"))
        values.pop("cover_path", None)
        values["kind"] = "FOLDER" if physical_kind == "DIRECTORY" else "FILE"
        values["physicalKind"] = physical_kind
        values["coverUrl"] = (
            versioned_cover_url(
                f"/api/books/{quote(book_id, safe='')}/source-nodes/{quote(node.source_node_id, safe='')}/cover",
                node.cover_path,
                settings,
            )
            or None
        )
        values.pop("library_id", None)
        return _book_content_entry(values)

    return BookContentsResponse(
        data=BookContentsPayload(
            bookId=result.book_id,
            currentSourceNodeId=result.current_source_node_id,
            currentResourceId=result.current_resource_id,
            currentNode=entry(result.current_node),
            currentResourceIds=list(result.current_resource_ids),
            parentSourceNodeId=result.parent_source_node_id,
            breadcrumbs=[entry(node) for node in result.breadcrumbs],
            entries=[entry(node) for node in result.entries],
            page=result.page,
            pageSize=result.page_size,
            total=result.total,
            totalPages=max(
                1, (result.total + result.page_size - 1) // result.page_size
            ),
        )
    )


@router.patch(
    "/books/{book_id}/source-nodes/{source_node_id}",
    response_model=SourceNodeMetadataUpdatedResponse,
)
def update_book_source_node_metadata(
    book_id: str,
    source_node_id: str,
    payload: UpdateSourceNodeMetadataRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> SourceNodeMetadataUpdatedResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _source_node_updated_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _source_node_updated_response(manager_error)
    if not can_access_book(db, user, book_id):
        return _source_node_updated_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    try:
        updated = update_source_node_metadata(db).execute(
            book_id=book_id,
            source_node_id=source_node_id,
            changes=SourceNodeMetadataChanges(
                title=payload.title,
                description=payload.description,
            ),
        )
    except InvalidSourceNodeTitle as _caught_error:
        capture_exception(_caught_error)
        return _source_node_updated_response(
            fail(
                "来源目录标题不能为空",
                status_code=400,
                code="INVALID_SOURCE_NODE_TITLE",
            )
        )
    if not updated:
        return _source_node_updated_response(
            fail("来源节点不存在", status_code=404, code="SOURCE_NODE_NOT_FOUND")
        )
    return SourceNodeMetadataUpdatedResponse(
        data=SourceNodeMetadataUpdatedPayload(
            sourceNodeId=source_node_id,
            updated=True,
        )
    )


@router.put(
    "/books/{book_id}/source-nodes/{source_node_id}",
    response_model=SourceNodeMetadataUpdatedResponse,
)
async def update_book_source_node_presentation(
    book_id: str,
    source_node_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    title: Annotated[str, Form(min_length=1, max_length=500)],
    description: Annotated[str | None, Form(max_length=10_000)] = None,
    removeCover: Annotated[bool, Form()] = False,
    cover: Annotated[UploadFile | None, File()] = None,
) -> SourceNodeMetadataUpdatedResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _source_node_updated_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _source_node_updated_response(manager_error)
    if not can_access_book(db, user, book_id):
        return _source_node_updated_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    release_read_transaction(db)
    cover_content = None
    if cover is not None:
        cover_content = await cover.read(MAX_SOURCE_NODE_COVER_BYTES + 1)
        await cover.close()
    try:
        updated = update_source_node_presentation(db, settings).execute(
            book_id=book_id,
            source_node_id=source_node_id,
            title=title,
            description=description,
            cover_content=cover_content,
            remove_cover=removeCover,
        )
    except InvalidSourceNodeTitle as _caught_error:
        capture_exception(_caught_error)
        return _source_node_updated_response(
            fail(
                "来源目录标题不能为空",
                status_code=400,
                code="INVALID_SOURCE_NODE_TITLE",
            )
        )
    except InvalidSourceNodeCover as _caught_error:
        capture_exception(_caught_error)
        return _source_node_updated_response(
            fail(
                "目录封面必须是不超过 10 MB 的 JPEG、PNG 或 WebP 图片",
                status_code=400,
                code="INVALID_SOURCE_NODE_COVER",
            )
        )
    if not updated:
        return _source_node_updated_response(
            fail("来源节点不存在", status_code=404, code="SOURCE_NODE_NOT_FOUND")
        )
    return SourceNodeMetadataUpdatedResponse(
        data=SourceNodeMetadataUpdatedPayload(
            sourceNodeId=source_node_id,
            updated=True,
        )
    )


@router.post(
    "/books/{book_id}/source-nodes/{source_node_id}/metadata/search",
    response_model=SourceNodeMetadataSearchResponse,
)
def search_book_source_node_metadata(
    book_id: str,
    source_node_id: str,
    payload: SourceNodeMetadataSearchRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> SourceNodeMetadataSearchResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _source_node_search_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _source_node_search_response(manager_error)
    if not can_access_book(db, user, book_id):
        return _source_node_search_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    try:
        result = recognize_source_node_metadata(db).execute(
            book_id=book_id,
            source_node_id=source_node_id,
            provider_id=payload.provider_id,
            query=payload.query,
            scope=payload.scope,
            resource_id=payload.resource_id,
            manual_query=payload.manual_query,
            selected_candidate=payload.selected_candidate.model_dump(
                by_alias=True, mode="json"
            )
            if payload.selected_candidate
            else None,
            is_active=lambda: not from_thread.run(request.is_disconnected),
        )
    except MetadataProviderSearchError as error:
        capture_exception(error, persist=False)
        record_exception(
            LOGGER,
            "metadata_search.provider_failed",
            error,
        )
        return _source_node_search_response(
            fail(
                "元数据来源暂时不可用，请稍后重试",
                status_code=502,
                code="METADATA_PROVIDER_UNAVAILABLE",
            )
        )
    if result is None:
        return _source_node_search_response(
            fail("来源节点不存在", status_code=404, code="SOURCE_NODE_NOT_FOUND")
        )

    def candidate_view(
        candidate: SourceNodeMetadataCandidate,
    ) -> SourceNodeMetadataCandidateView:
        return SourceNodeMetadataCandidateView(
            id=candidate.id,
            externalEntries=[
                ExternalEntryRef.model_validate(entry.payload())
                for entry in candidate.external_entries
            ],
            source=candidate.source,
            title=candidate.title,
            author=candidate.author,
            description=candidate.description,
            tags=list(candidate.tags),
            seriesName=candidate.series_name,
            seriesIndex=candidate.series_index,
            publisher=candidate.publisher,
            publishedAt=candidate.published_at,
            language=candidate.language,
            isbn=candidate.isbn,
            identifier=candidate.identifier,
            narrator=candidate.narrator,
            abridged=candidate.abridged,
            resourceIndex=candidate.resource_index,
            coverUrl=candidate.cover_url,
            confidence=candidate.confidence,
            generatedFields=cast(
                list[Literal["description", "tags"]], list(candidate.generated_fields)
            ),
            generationSource="AI_GENERATED" if candidate.generated_fields else None,
            generationNeedsReview=candidate.generation_needs_review,
            generationReason=candidate.generation_reason,
            generationRevision=candidate.generation_revision,
            sourceIssues=list(candidate.source_issues),
        )

    return SourceNodeMetadataSearchResponse(
        data=SourceNodeMetadataSearchPayload(
            sourceNodeId=result.source_node_id,
            providerId=result.provider_id,
            query=result.query,
            identity=MetadataIdentityView(
                title=result.identity.title,
                author=result.identity.author,
                needsReview=result.identity.needs_review,
                reason=result.identity.reason,
            )
            if result.identity
            else None,
            selectedId=result.selected_id,
            preferLocalMetadata=result.prefer_local_metadata,
            message=result.message,
            candidates=[candidate_view(candidate) for candidate in result.candidates],
            selectedMetadata=candidate_view(result.selected_metadata)
            if result.selected_metadata
            else None,
        )
    )


@router.post(
    "/books/{book_id}/metadata/apply",
    response_model=ApplyRecognizedMetadataResponse,
)
def apply_book_recognized_metadata(
    book_id: str,
    payload: ApplyRecognizedMetadataRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> ApplyRecognizedMetadataResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _recognized_metadata_response(auth_error)
    candidate = payload.candidate
    try:
        result = apply_recognized_metadata(
            db,
            settings,
        ).execute(
            ApplyRecognizedMetadataCommand(
                actor=_actor(db, user),
                book_id=book_id,
                scope=payload.scope,
                resource_id=payload.resource_id,
                candidate=RecognizedMetadataCandidate(
                    id=candidate.id,
                    external_entries=selected_provider_entries(
                        candidate.source,
                        candidate.id,
                        (
                            (entry.provider_id, entry.external_id)
                            for entry in candidate.external_entries
                        ),
                    ),
                    generated_fields=tuple(candidate.generated_fields),
                    generation_revision=candidate.generation_revision,
                    source=candidate.source,
                    title=candidate.title,
                    author=candidate.author,
                    description=candidate.description,
                    tags=tuple(candidate.tags),
                    series_name=candidate.series_name,
                    series_index=candidate.series_index,
                    publisher=candidate.publisher,
                    published_at=candidate.published_at,
                    language=candidate.language,
                    isbn=candidate.isbn,
                    identifier=candidate.identifier,
                    narrator=candidate.narrator,
                    abridged=candidate.abridged,
                    resource_index=candidate.resource_index,
                    cover_url=candidate.cover_url,
                ),
                fields=tuple(payload.fields),
                now=datetime.now(UTC),
            )
        )
    except RecognizedMetadataAuthorizationError as _caught_error:
        capture_exception(_caught_error)
        return _recognized_metadata_response(
            fail(
                "需要系统管理权限",
                status_code=403,
                code="SYSTEM_MANAGER_REQUIRED",
            )
        )
    except RecognizedMetadataTargetNotFoundError as _caught_error:
        capture_exception(_caught_error)
        return _recognized_metadata_response(
            fail(
                "元数据目标不存在",
                status_code=404,
                code="METADATA_TARGET_NOT_FOUND",
            )
        )
    except InvalidRecognizedMetadataError as _caught_error:
        capture_exception(_caught_error)
        return _recognized_metadata_response(
            fail(
                "所选元数据字段无效",
                status_code=422,
                code="INVALID_METADATA_APPLY",
            )
        )
    LOGGER.info(
        "metadata_apply provider=%s target_scope=%s resource_id=%s "
        "stage=complete outcome=success book_id=%s applied_count=%s "
        "skipped_count=%s cover_status=%s",
        candidate.source,
        payload.scope.value,
        payload.resource_id,
        book_id,
        len(result.applied_fields),
        len(result.skipped_fields),
        result.cover_status,
    )
    return ApplyRecognizedMetadataResponse(
        data=ApplyRecognizedMetadataPayload(
            appliedFields=list(result.applied_fields),
            skippedFields=list(result.skipped_fields),
            coverStatus=result.cover_status,
        )
    )


@router.patch("/books/{book_id}", response_model=BookResponse)
def update_library_book(
    book_id: str,
    payload: UpdateBookRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> BookResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _book_response(auth_error)
    if not can_access_book(db, user, book_id):
        return _book_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    # The editor sends explicit nulls to clear series fields in a partial update.
    values = {
        key: value
        for key, value in payload.model_dump(by_alias=True, exclude_unset=True).items()
        if value is not None or key in {"seriesName", "seriesIndex"}
    }
    book = update_book(db).execute(UpdateBookCommand(book_id=book_id, values=values))
    if book is None:
        return _book_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    return BookResponse(
        data=BookPayload(
            book=_book_contract(book_view(db, dict(book), user.id, settings=settings))
        )
    )


@router.get("/books/{book_id}/resources", response_model=ResourcesResponse)
def list_book_resources(
    book_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    page: int = Query(default=1, ge=1),
    pageSize: int = Query(default=50, ge=1, le=500),
) -> ResourcesResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _resources_response(auth_error)
    if not can_access_book(db, user, book_id):
        return _resources_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    book = get_book(db, book_id)
    if book is None:
        return _resources_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    resources, normalized_page, normalized_size, total = list_resource_views(
        db,
        book_id,
        user.id,
        page=page,
        page_size=pageSize,
        settings=settings,
    )
    return ResourcesResponse(
        data=ResourcesPayload(
            bookId=book_id,
            resources=[_resource_contract(resource) for resource in resources],
            page=normalized_page,
            pageSize=normalized_size,
            total=total,
            totalPages=max(1, (total + normalized_size - 1) // normalized_size),
        )
    )


@router.get("/resources/{resource_id}", response_model=ResourceResponse)
def get_library_resource(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> ResourceResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _resource_response(auth_error)
    if not can_access_resource(db, user, resource_id):
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    resource = resource_view(db, resource_id, user.id, settings=settings)
    if resource is None:
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    return ResourceResponse(data=ResourcePayload(resource=_resource_contract(resource)))


@router.get("/resources/{resource_id}/assets", response_model=AssetsResponse)
def list_resource_assets(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    page: int = Query(default=1, ge=1),
    pageSize: int = Query(default=500, ge=1, le=500),
) -> AssetsResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _assets_response(auth_error)
    if not can_access_resource(db, user, resource_id):
        return _assets_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    resource = resource_view(db, resource_id, user.id, settings=settings)
    if resource is None:
        return _assets_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    all_assets = [_asset_contract(asset) for asset in resource["assets"]]
    normalized_page = max(1, page)
    normalized_size = min(500, max(1, pageSize))
    start = (normalized_page - 1) * normalized_size
    return AssetsResponse(
        data=AssetsPayload(
            resourceId=resource_id,
            assets=all_assets[start : start + normalized_size],
            page=normalized_page,
            pageSize=normalized_size,
            total=len(all_assets),
            totalPages=max(
                1, (len(all_assets) + normalized_size - 1) // normalized_size
            ),
        )
    )


@router.patch(
    "/books/{book_id}/resources/{resource_id}",
    response_model=ResourceResponse,
)
def update_library_resource(
    book_id: str,
    resource_id: str,
    payload: UpdateResourceRequest,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> ResourceResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _resource_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _resource_response(manager_error)
    if not can_access_book(db, user, book_id):
        return _resource_response(
            fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        )
    if not can_access_resource(db, user, resource_id):
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    resource_book_id = db.scalar(
        select(LibraryReadableResource.book_id).where(
            LibraryReadableResource.id == resource_id
        )
    )
    if resource_book_id != book_id:
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    changes = cast(
        ResourceMetadataChanges,
        payload.model_dump(exclude_unset=True, by_alias=False),
    )
    try:
        update_resource(
            resource_metadata(db),
            db,
            actor=_actor(db, user),
            book_id=book_id,
            resource_id=resource_id,
            changes=changes,
            now=datetime.now(UTC),
        )
    except (BookNotFoundError, ResourceNotFoundError) as _caught_error:
        capture_exception(_caught_error)
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    except (LibraryAuthorizationError, InvalidResourceChangeError) as exc:
        capture_exception(exc)
        return _resource_response(fail(str(exc) or "资源参数无效", status_code=400))
    updated = resource_view(db, resource_id, user.id, settings=settings)
    if updated is None:
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    return ResourceResponse(data=ResourcePayload(resource=_resource_contract(updated)))


@router.post(
    "/books/{book_id}/resources/{resource_id}/cover/regenerate",
    response_model=LocalCoverRegenerationResponse,
)
def regenerate_library_resource_cover(
    book_id: str,
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> LocalCoverRegenerationResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _cover_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _cover_response(manager_error)
    try:
        result = regenerate_local_metadata_covers(db, settings).regenerate_resource(
            actor=_actor(db, user),
            book_id=book_id,
            resource_id=resource_id,
        )
    except (BookNotFoundError, ResourceNotFoundError) as _caught_error:
        capture_exception(_caught_error)
        return _cover_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    except LocalCoverUnavailableError as exc:
        capture_exception(exc)
        return _cover_response(
            fail(
                "未能从当前本地元数据中解析出可用封面",
                status_code=422,
                code=exc.code,
            )
        )
    return LocalCoverRegenerationResponse(data=_cover_payload(result))


@router.post(
    "/books/{book_id}/source-nodes/{source_node_id}/cover/regenerate",
    response_model=LocalCoverRegenerationResponse,
)
def regenerate_library_source_node_cover(
    book_id: str,
    source_node_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> LocalCoverRegenerationResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _cover_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _cover_response(manager_error)
    try:
        result = regenerate_local_metadata_covers(
            db,
            settings,
        ).regenerate_source_node(
            actor=_actor(db, user),
            book_id=book_id,
            source_node_id=source_node_id,
        )
    except (BookNotFoundError, SourceNodeNotFoundError) as _caught_error:
        capture_exception(_caught_error)
        return _cover_response(
            fail("来源目录不存在", status_code=404, code="SOURCE_NODE_NOT_FOUND")
        )
    except LocalCoverUnavailableError as exc:
        capture_exception(exc)
        return _cover_response(
            fail(
                "未能从当前目录的本地元数据中解析出可用封面",
                status_code=422,
                code=exc.code,
            )
        )
    return LocalCoverRegenerationResponse(data=_cover_payload(result))


@router.put(
    "/books/{book_id}/resources/{resource_id}/cover",
    response_model=ResourceResponse,
)
async def upload_library_resource_cover(
    book_id: str,
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    cover: Annotated[UploadFile, File()],
) -> ResourceResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _resource_response(auth_error)
    actor = _actor(db, user)
    release_read_transaction(db)
    cover_content = await cover.read(MAX_RESOURCE_COVER_BYTES + 1)
    await cover.close()
    try:
        upload_resource_cover(db, settings).execute(
            UploadResourceCoverCommand(
                actor=actor,
                book_id=book_id,
                resource_id=resource_id,
                content=cover_content,
                now=datetime.now(UTC),
            )
        )
    except LibraryAuthorizationError as _caught_error:
        capture_exception(_caught_error)
        return _resource_response(
            fail(
                "需要系统管理权限",
                status_code=403,
                code="SYSTEM_MANAGER_REQUIRED",
            )
        )
    except (BookNotFoundError, ResourceNotFoundError) as _caught_error:
        capture_exception(_caught_error)
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    except InvalidResourceCover as _caught_error:
        capture_exception(_caught_error)
        return _resource_response(
            fail(
                "资源封面必须是不超过 10 MB 的 JPEG、PNG 或 WebP 图片",
                status_code=400,
                code="INVALID_RESOURCE_COVER",
            )
        )
    updated = resource_view(db, resource_id, user.id, settings=settings)
    if updated is None:
        return _resource_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    return ResourceResponse(data=ResourcePayload(resource=_resource_contract(updated)))


@router.delete(
    "/books/{book_id}/resources/{resource_id}/source",
    response_model=ResourceDeletedResponse,
)
def delete_library_resource_source(
    book_id: str,
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> ResourceDeletedResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _deleted_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _deleted_response(manager_error)
    if not can_access_book(db, user, book_id) or not can_access_resource(
        db, user, resource_id
    ):
        return _deleted_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    resource = db.get(LibraryReadableResource, resource_id)
    if resource is None or resource.book_id != book_id:
        return _deleted_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    result = build_readable_resource_pipeline(db).delete_source_node.execute(
        resource.source_node_id
    )
    if not result.ok:
        return _deleted_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    return _deleted_response(ok({"resourceId": resource_id, "deleted": True}))


@router.get(
    "/books/{book_id}/resources/{resource_id}/reading-units",
    response_model=ReadingUnitsResponse,
)
def list_library_reading_units(
    book_id: str,
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    page: int = Query(default=1, ge=1),
    pageSize: int = Query(default=50, ge=1, le=500),
) -> ReadingUnitsResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _reading_units_response(auth_error)
    authorization = authorization_context(db, user)
    context = ResourceDetailAccessScope(
        is_admin=authorization.is_admin,
        can_view_manual_imports=authorization.can_view_manual_imports,
        library_ids=authorization.library_ids,
    )
    try:
        result = resource_details(
            db,
            user_id=user.id,
            navigation=request.app.state.publication_navigation_runtime,
        ).execute(
            context=context,
            book_id=book_id,
            resource_id=resource_id,
            page=page,
            page_size=pageSize,
        )
    except ResourceDetailNotFoundError as _caught_error:
        capture_exception(_caught_error)
        return _reading_units_response(
            fail("资源不存在", status_code=404, code="RESOURCE_NOT_FOUND")
        )
    except (
        PublicationCorruptError,
        PublicationNotFoundError,
        PublicationResourceTooLargeError,
        PublicationUnsupportedError,
    ) as error:
        capture_exception(error)
        return _reading_units_response(_publication_navigation_error(error))
    return _reading_units_response(
        ok(
            {
                "bookId": book_id,
                "resourceId": resource_id,
                "units": [
                    {
                        "id": unit.id,
                        "title": unit.title,
                        "href": unit.href,
                        "sortOrder": unit.sort_order,
                        "unitType": unit.unit_type,
                        "assetId": unit.asset_id,
                        "pageNumber": unit.page_number,
                        "mediaType": unit.media_type,
                        "previewUrl": unit.preview_url,
                        "level": unit.level,
                        "navigationKey": unit.navigation_key,
                        "durationMs": unit.duration_ms,
                        "discNumber": unit.disc_number,
                        "trackNumber": unit.track_number,
                        "metadataJson": unit.metadata_json or "{}",
                    }
                    for unit in result.units
                ],
                "page": {
                    "page": result.page,
                    "pageSize": result.page_size,
                    "total": result.total,
                    "totalPages": max(
                        1,
                        (result.total + result.page_size - 1) // result.page_size,
                    ),
                },
                "currentHref": result.current_href,
                "currentChapterIndex": result.current_chapter_index,
                "currentChapterTitle": result.current_chapter_title,
                "currentChapterSortOrder": result.current_chapter_sort_order,
                "chapterCount": result.chapter_count,
                "currentPageNumber": result.current_page_number,
                "progress": result.progress,
                "presentation": presentation_json(result.presentation)
                if result.presentation is not None
                else None,
            }
        )
    )


@router.delete("/assets/{asset_id}", response_model=AssetDeletedResponse)
def delete_library_asset(
    asset_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> AssetDeletedResponse:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return _asset_deleted_response(auth_error)
    manager_error = _require_manager(user)
    if manager_error:
        return _asset_deleted_response(manager_error)
    if not can_access_asset(db, user, asset_id):
        return _asset_deleted_response(
            fail("资源资产不存在", status_code=404, code="ASSET_NOT_FOUND")
        )
    try:
        result = delete_resource_asset(db).execute(asset_id=asset_id)
    except ResourceAssetNotFoundError as _caught_error:
        capture_exception(_caught_error)
        return _asset_deleted_response(
            fail("资源资产不存在", status_code=404, code="ASSET_NOT_FOUND")
        )
    return _asset_deleted_response(
        ok({"assetId": result.asset_id, "deleted": result.deleted})
    )


__all__ = ["router"]
