"""Resource-first Reader v5 HTTP surface.

Progress is a transport envelope around an opaque Readium Locator.  The route
does not inspect Locator members; all user-facing position/progress values come
from the client's required ``presentation`` projection.
"""

from __future__ import annotations

import base64
import binascii
import json
import logging
import re
from collections.abc import Callable
from datetime import UTC, datetime
from hashlib import sha256
from pathlib import Path
from typing import Annotated, Literal, Never, cast
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Query, Request, Response, UploadFile
from pydantic import TypeAdapter
from sqlalchemy.orm import Session

from app.api.typed_route import TypedContractRoute
from app.bootstrap.media import (
    media_page_index,
    media_resource_query,
    media_streaming,
    pdf_page_text,
)
from app.contracts.http_errors import ErrorResponses
from app.contracts.publication_sources import PublicationAccessScope
from app.contracts.reader_safety_policy_generated import (
    READER_SAFETY_FORMATS,
    ReaderSafetyMorphology,
    ReaderSafetyRuleId,
    reader_safety_rule,
)
from app.core.auth import get_current_user
from app.core.authorization import authorization_context, can_access_resource
from app.core.config import Settings, get_settings
from app.core.exception_diagnostics import capture_exception, record_exception
from app.db.session import get_db
from app.models.auth import User
from app.modules.media.public import (
    PdfAssetVersionChanged,
    PdfPageTextNotFound,
    PdfTextPageTooLong,
    PdfTextUnavailable,
)
from app.modules.publications.public import (
    PublicationCorruptError,
    PublicationNotFoundError,
    PublicationReadError,
    PublicationResourceNotFoundError,
    PublicationResourceTooLargeError,
    PublicationUnsupportedError,
)
from app.modules.reader.application.annotations import (
    AnnotationContent,
    AnnotationRecord,
)
from app.modules.reader.application.dto import ReaderAccessScope, ReaderResourceDto
from app.modules.reader.application.resource_reader_v5 import (
    ReaderV5CapturedAtInvalid,
    ReaderV5MutationReuse,
    ReaderV5ProgressChanged,
    ReaderV5ResourceFormatUnsupported,
    ReaderV5ResourceNotFound,
    ReplaceBookmarksV5Command,
    ResourceReaderV5Service,
    SaveProgressV5Command,
    SetReadingStatusV5Command,
)
from app.modules.reader.application.v5_dto import (
    ReaderV5BookmarkCollectionDto,
    ReaderV5BookmarkDto,
    ReaderV5BookmarkInputDto,
    ReaderV5BootstrapDto,
    ReaderV5ChapterDto,
    ReaderV5PageDto,
    ReaderV5PlaybackDto,
    ReaderV5PositionDto,
    ReaderV5PresentationDto,
    ReaderV5ProgressDto,
)
from app.modules.reader.application.v5_locator import OpaqueLocator
from app.modules.reader.application.v5_position import presentation_json
from app.modules.reader.domain.resource_format import (
    capabilities_for_reader_type,
    reader_type_for_format,
)
from app.modules.reader.presentation.common_schemas import (
    ReaderAssetSummary,
    ReaderBookSummary,
    ReaderCapabilities,
    ReaderComicManifestData,
    ReaderComicManifestPage,
    ReaderComicManifestResponse,
    ReaderComicPageResponse,
    ReaderJsonValue,
    ReaderNavigationUnitSummary,
    ReaderPublicationAccess,
    ReaderReadingStatusData,
    ReaderReadingStatusPut,
    ReaderReadingStatusResponse,
    ReaderResourceSummary,
    ReaderSourceFormat,
)
from app.modules.reader.presentation.preference_schemas import (
    FileId,
    ReaderDeviceInfo,
    ReaderDeviceMissingFiles,
    ReaderDeviceResponse,
    ReaderDevices,
    ReaderDeviceSettings,
    ReaderFileStored,
    ReaderPreferencePatch,
    ReaderPreferenceResponse,
)
from app.modules.reader.presentation.v5_schemas import (
    AnnotationAnchor,
    AnnotationChanges,
    AnnotationMutation,
    AnnotationResponse,
    AnnotationValue,
    LibraryAnnotations,
    LibraryAnnotationsResponse,
    LibraryAnnotationSummary,
    ReaderV5Bookmark,
    ReaderV5BookmarksChangedError,
    ReaderV5BookmarksData,
    ReaderV5BookmarksReplaceRequest,
    ReaderV5BookmarksResponse,
    ReaderV5BootstrapData,
    ReaderV5BootstrapResponse,
    ReaderV5Chapter,
    ReaderV5ErrorBody,
    ReaderV5MutationReuseBody,
    ReaderV5MutationReuseError,
    ReaderV5NotFoundError,
    ReaderV5Page,
    ReaderV5PdfPageTextData,
    ReaderV5PdfPageTextResponse,
    ReaderV5PdfVersionError,
    ReaderV5Playback,
    ReaderV5Position,
    ReaderV5ProgressChangedError,
    ReaderV5ProgressPut,
    ReaderV5ProgressSnapshot,
    ReaderV5ProgressStateData,
    ReaderV5ProgressStateResponse,
    ReaderV5ProgressWriteData,
    ReaderV5ProgressWriteResponse,
    ReaderV5PublicationResourceResponse,
    ReaderV5UnauthorizedError,
    ReaderV5ValidationError,
)
from app.modules.reader.public import ResourceReadingState, display_percent_for_status
from app.schemas.responses import fail

router = APIRouter(
    prefix="/reader/v5",
    tags=["reader-v5"],
    route_class=TypedContractRoute,
)

DatabaseSession = Annotated[Session, Depends(get_db)]
ApplicationSettings = Annotated[Settings, Depends(get_settings)]
_COMIC_SOURCE_FORMATS = frozenset(
    policy.id.value.lower()
    for policy in READER_SAFETY_FORMATS.values()
    if policy.morphology is ReaderSafetyMorphology.COMIC
)
_COMIC_IMAGE_VARIANTS: list[Literal["original", "data-saver"]] = [
    "original",
    "data-saver",
]
_METADATA_ADAPTER: TypeAdapter[dict[str, ReaderJsonValue]] = TypeAdapter(
    dict[str, ReaderJsonValue]
)


def _current_user(db: Session, request: Request, settings: Settings) -> User:
    user, _token, _refresh = get_current_user(db, request, settings)
    if user is None:
        raise ReaderV5UnauthorizedError(
            ReaderV5ErrorBody(message="未登录", code="UNAUTHORIZED")
        )
    return user


def _access_scope(db: Session, user: User) -> ReaderAccessScope:
    context = authorization_context(db, user)
    return ReaderAccessScope(
        is_admin=context.is_admin,
        can_view_manual_imports=context.can_view_manual_imports,
        library_ids=context.library_ids,
    )


def _publication_scope(scope: ReaderAccessScope) -> PublicationAccessScope:
    return PublicationAccessScope(
        is_admin=scope.is_admin,
        can_view_manual_imports=scope.can_view_manual_imports,
        library_ids=scope.library_ids,
    )


def _not_found() -> ReaderV5NotFoundError:
    return ReaderV5NotFoundError(
        ReaderV5ErrorBody(message="资源不存在", code="RESOURCE_NOT_FOUND")
    )


def _service(
    request: Request, db: Session, settings: Settings
) -> ResourceReaderV5Service:
    """Resolve the v5 application service from the process composition root."""

    factory = getattr(request.app.state, "reader_v5_service_factory", None)
    if not callable(factory):
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="Reader 服务尚未就绪", code="READER_SERVICE_UNAVAILABLE"
            )
        )
    return cast(Callable[[Session, Settings], ResourceReaderV5Service], factory)(
        db, settings
    )


def _authorized_bootstrap(
    db: Session,
    request: Request,
    settings: Settings,
    resource_id: str,
) -> tuple[User, ReaderAccessScope, ReaderV5BootstrapDto]:
    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    scope = _access_scope(db, user)
    try:
        bootstrap = _service(request, db, settings).load_bootstrap(
            user_id=user.id,
            resource_id=resource_id,
            access_scope=scope,
        )
    except (ReaderV5ResourceNotFound, ReaderV5ResourceFormatUnsupported) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5._authorized_bootstrap.failed",
            error,
        )
        _raise_service_error(error)
    return user, scope, bootstrap


def _resource_summary(
    resource: ReaderResourceDto,
    progress: ReaderV5ProgressDto | None,
    *,
    reading_state: ResourceReadingState,
) -> ReaderResourceSummary:
    reader_type = reader_type_for_format(resource.source_format)
    if reader_type is None:
        raise ReaderV5ResourceFormatUnsupported
    display_percent = reading_state.display_percent
    return ReaderResourceSummary(
        id=resource.id,
        bookId=resource.book_id,
        sourceNodeId=resource.source_node_id,
        title=resource.title,
        resourceIndex=resource.resource_index,
        sortOrder=resource.sort_order,
        format=resource.source_format,
        readerType=reader_type.value,
        pageCount=resource.page_count,
        chapterCount=resource.chapter_count,
        durationMs=resource.duration_ms,
        trackCount=resource.track_count,
        progress=display_percent,
        resourceCompleted=reading_state.completed,
        lastReadAt=progress.captured_at if progress else None,
    )


def _presentation_payload(progress: ReaderV5ProgressDto) -> dict[str, object]:
    return presentation_json(progress.position.presentation)


def _position_model(progress: ReaderV5ProgressDto) -> ReaderV5Position:
    locator = json.loads(progress.position.locator.serialized)
    return ReaderV5Position.model_validate(
        {"locator": locator, "presentation": _presentation_payload(progress)}
    )


def _bookmark_model(bookmark: ReaderV5BookmarkDto) -> ReaderV5Bookmark:
    locator = json.loads(bookmark.position.locator.serialized)
    return ReaderV5Bookmark(
        id=bookmark.bookmark_id,
        position=ReaderV5Position.model_validate(
            {
                "locator": locator,
                "presentation": presentation_json(bookmark.position.presentation),
            }
        ),
        label=bookmark.label,
        createdAt=bookmark.created_at,
    )


def _bookmark_models(bookmarks: list[ReaderV5BookmarkDto]) -> list[ReaderV5Bookmark]:
    result: list[ReaderV5Bookmark] = []
    for bookmark in bookmarks:
        try:
            result.append(_bookmark_model(bookmark))
        except (TypeError, ValueError) as error:
            # Only the wire boundary opens the opaque JSON envelope.
            capture_exception(error, level="debug")
    return result


def _snapshot(progress: ReaderV5ProgressDto) -> ReaderV5ProgressSnapshot:
    return ReaderV5ProgressSnapshot(
        schemaVersion=5,
        revision=progress.revision,
        clientId=progress.client_id,
        mutationId=UUID(progress.mutation_id),
        capturedAtEpochMillis=_epoch_millis(progress.captured_at),
        receivedAtEpochMillis=_epoch_millis(progress.received_at),
        position=_position_model(progress),
    )


def _epoch_millis(value: datetime) -> int:
    aware = value.replace(tzinfo=UTC) if value.tzinfo is None else value.astimezone(UTC)
    return int(aware.timestamp() * 1000)


def _progress_etag(progress: ReaderV5ProgressDto | None) -> str:
    return f'"reader-v5-progress-{progress.revision if progress else 0}"'


def _chapter_dto(value: ReaderV5Chapter | None) -> ReaderV5ChapterDto | None:
    if value is None:
        return None
    return ReaderV5ChapterDto(
        navigation_key=value.navigation_key,
        href=value.href,
        title=value.title,
        index=value.index,
    )


def _page_dto(value: ReaderV5Page | None) -> ReaderV5PageDto | None:
    if value is None:
        return None
    return ReaderV5PageDto(number=value.number, total=value.total)


def _playback_dto(value: ReaderV5Playback | None) -> ReaderV5PlaybackDto | None:
    if value is None:
        return None
    return ReaderV5PlaybackDto(
        position_millis=value.position_millis,
        duration_millis=value.duration_millis,
    )


def _position_dto(position: ReaderV5Position) -> ReaderV5PositionDto:
    presentation = position.presentation
    return ReaderV5PositionDto(
        locator=OpaqueLocator.from_object(position.locator),
        presentation=ReaderV5PresentationDto(
            display_percent=presentation.display_percent,
            total_progression=presentation.total_progression,
            current_href=presentation.current_href,
            chapter=_chapter_dto(presentation.chapter),
            page=_page_dto(presentation.page),
            playback=_playback_dto(presentation.playback),
        ),
    )


def _raise_service_error(error: Exception) -> Never:
    if isinstance(error, ReaderV5ResourceNotFound):
        raise _not_found() from error
    if isinstance(error, ReaderV5ResourceFormatUnsupported):
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="资源格式不支持直接阅读", code="RESOURCE_FORMAT_UNSUPPORTED"
            )
        ) from error
    if isinstance(error, ReaderV5CapturedAtInvalid):
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="capturedAtEpochMillis 超出服务端可表示范围",
                code="READER_PROGRESS_TIMESTAMP_INVALID",
            )
        ) from error
    raise error


def _raise_publication_error(error: Exception) -> Never:
    if isinstance(error, PublicationNotFoundError):
        raise _not_found() from error
    if isinstance(error, PublicationResourceNotFoundError):
        raise ReaderV5NotFoundError(
            ReaderV5ErrorBody(message="出版物资源不存在", code=error.code)
        ) from error
    if isinstance(
        error,
        (
            PublicationCorruptError,
            PublicationReadError,
            PublicationResourceTooLargeError,
            PublicationUnsupportedError,
        ),
    ):
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="出版物资源不可用",
                code=getattr(error, "code", "PUBLICATION_READ_FAILED"),
            )
        ) from error
    raise error


@router.get(
    "/resources/{resource_id}/pdf/pages/{page_index}/text",
    response_model=ReaderV5PdfPageTextResponse,
)
def reader_pdf_page_text_v5(
    resource_id: str,
    page_index: int,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    asset_id: Annotated[str, Query(alias="assetId", min_length=1)],
    max_units: Annotated[int, Query(alias="maxUnits", ge=1)],
    version: Annotated[
        str, Header(alias="X-Asset-Version", pattern=r"^[0-9]+:[0-9]+$")
    ],
) -> Annotated[
    ReaderV5PdfPageTextResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5PdfVersionError,
        ReaderV5ValidationError,
    ),
]:
    user = _current_user(db, request, settings)
    try:
        page = pdf_page_text(db).execute(
            actor=authorization_context(db, user),
            resource_id=resource_id,
            asset_id=asset_id,
            page_index=page_index,
            expected_version=version,
            max_units=max_units,
        )
    except PdfPageTextNotFound as error:
        capture_exception(error, persist=False)
        raise _not_found() from error
    except PdfAssetVersionChanged as error:
        capture_exception(error, persist=False)
        raise ReaderV5PdfVersionError(
            ReaderV5ErrorBody(message="原文件版本已变更", code="ASSET_VERSION_CHANGED")
        ) from error
    except PdfTextPageTooLong as error:
        capture_exception(error, persist=False)
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="本页文字超过客户端容量", code="PDF_TEXT_PAGE_TOO_LONG"
            )
        ) from error
    except PdfTextUnavailable as error:
        capture_exception(error, persist=False)
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(message="无法读取 PDF 页面", code="PDF_INVALID")
        ) from error
    return ReaderV5PdfPageTextResponse(
        ok=True, data=ReaderV5PdfPageTextData(text=page.text, boxes=page.boxes)
    )


@router.get(
    "/resources/{resource_id}/bootstrap",
    response_model=ReaderV5BootstrapResponse,
    response_model_by_alias=True,
)
def reader_bootstrap_v5(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderV5BootstrapResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5ValidationError,
    ),
]:
    user, _scope, bootstrap = _authorized_bootstrap(db, request, settings, resource_id)
    context = bootstrap.context
    reader_type = reader_type_for_format(context.resource.format)
    if reader_type is None:
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="资源格式不支持直接阅读", code="RESOURCE_FORMAT_UNSUPPORTED"
            )
        )
    normalized_format = context.resource.source_format.strip().lower()
    publication = None
    if normalized_format in _COMIC_SOURCE_FORMATS:
        publication = ReaderPublicationAccess(
            kind="comic",
            manifestUrl=f"/api/reader/v5/resources/{resource_id}/comic/manifest",
            pageUrlTemplate=(
                f"/api/reader/v5/resources/{resource_id}/comic/pages/{{pageIndex}}"
            ),
            imageVariants=_COMIC_IMAGE_VARIANTS,
        )
    capabilities = capabilities_for_reader_type(reader_type)
    return ReaderV5BootstrapResponse(
        ok=True,
        data=ReaderV5BootstrapData(
            schemaVersion=5,
            userId=user.id,
            readerType=reader_type.value,
            sourceFormat=cast(ReaderSourceFormat, normalized_format),
            book=ReaderBookSummary(
                id=context.book.id,
                title=context.book.title,
                author=context.book.author,
                coverUrl=f"/api/books/{context.book.id}/cover",
            ),
            resource=_resource_summary(
                context.resource,
                bootstrap.progress,
                reading_state=bootstrap.reading_states[context.resource.id],
            ),
            availableResources=[
                _resource_summary(
                    resource,
                    bootstrap.progress_by_resource_id.get(resource.id),
                    reading_state=bootstrap.reading_states[resource.id],
                )
                for resource in bootstrap.available_resources
            ],
            assets=[
                ReaderAssetSummary(
                    id=asset.id,
                    title=asset.title,
                    resourceId=asset.resource_id,
                    sourceNodeId=asset.source_node_id,
                    role=asset.role,
                    mimeType=asset.mime_type,
                    sizeBytes=asset.size_bytes,
                    durationMs=asset.duration_ms,
                    discNumber=asset.disc_number,
                    trackNumber=asset.track_number,
                    sortOrder=asset.sort_order,
                    url=f"/api/assets/{asset.id}",
                    codec=asset.codec,
                )
                for asset in bootstrap.assets
            ],
            units=[
                ReaderNavigationUnitSummary(
                    id=unit.id,
                    index=unit.sort_order,
                    title=unit.title,
                    href=unit.href,
                    assetId=unit.asset_id,
                    startMs=unit.start_ms,
                    endMs=unit.end_ms,
                    durationMs=unit.duration_ms,
                    metadata=_metadata(unit.metadata_json),
                )
                for unit in bootstrap.units
            ],
            resourceUrl=f"/api/reader/v5/resources/{resource_id}/publication",
            capabilities=ReaderCapabilities(
                canGoNext=capabilities.can_go_next,
                canGoPrevious=capabilities.can_go_previous,
                canJumpToProgress=capabilities.can_jump_to_progress,
                canJumpToHref=capabilities.can_jump_to_href,
                canJumpToIndex=capabilities.can_jump_to_index,
                canZoom=capabilities.can_zoom,
                canSelectText=capabilities.can_select_text,
                supportsPagination=capabilities.supports_pagination,
                supportsScrolling=capabilities.supports_scrolling,
                supportsSpreads=capabilities.supports_spreads,
            ),
            publication=publication,
            progressSnapshot=(
                _snapshot(bootstrap.progress)
                if bootstrap.progress is not None
                else None
            ),
        ),
    )


def _metadata(raw_json: str) -> dict[str, ReaderJsonValue]:
    try:
        return _METADATA_ADAPTER.validate_python(json.loads(raw_json))
    except (TypeError, ValueError) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5._metadata.failed",
            error,
        )
        return {}


@router.put(
    "/resources/{resource_id}/progress",
    response_model=ReaderV5ProgressWriteResponse,
    response_model_by_alias=True,
)
def save_progress_v5(
    resource_id: str,
    payload: ReaderV5ProgressPut,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderV5ProgressWriteResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5MutationReuseError,
        ReaderV5ProgressChangedError,
        ReaderV5ValidationError,
    ),
]:
    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    expected = None
    expected_mutation_id = None
    if (validator := request.headers.get("if-match")) is not None:
        match = re.fullmatch(r'"reader-v5-progress-([0-9]+)(?:[.]([0-9a-fA-F-]{36}))?"', validator.strip())
        if (not match or len(match[1]) > 19 or int(match[1]) > 2**63 - 1
                or (int(match[1]) == 0 and match[2] is not None)):
            raise ReaderV5ProgressChangedError(ReaderV5ErrorBody(
                code="READER_PROGRESS_CHANGED", message="请重新获取阅读进度。",
            ))
        expected = int(match[1])
        expected_mutation_id = match[2]
    try:
        result = _service(request, db, settings).save_progress(
            SaveProgressV5Command(
                user_id=user.id,
                resource_id=resource_id,
                access_scope=_access_scope(db, user),
                client_id=payload.client_id,
                mutation_id=str(payload.mutation_id),
                captured_at_epoch_millis=payload.captured_at_epoch_millis,
                position=_position_dto(payload.position),
                expected_revision=expected,
                expected_mutation_id=expected_mutation_id,
            )
        )
    except (
        ReaderV5ResourceNotFound,
        ReaderV5ResourceFormatUnsupported,
        ReaderV5CapturedAtInvalid,
    ) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.save_progress_v5.failed",
            error,
        )
        _raise_service_error(error)
    except ReaderV5ProgressChanged as error:
        raise ReaderV5ProgressChangedError(ReaderV5ErrorBody(
            code="READER_PROGRESS_CHANGED", message="阅读进度已更新，请确认要保留的位置。",
        )) from error
    except ReaderV5MutationReuse as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.save_progress_v5.failed",
            error,
        )
        raise ReaderV5MutationReuseError(
            ReaderV5MutationReuseBody(
                message="mutationId 已被不同 payload 使用",
                code="READER_PROGRESS_MUTATION_REUSE",
            )
        ) from error
    return ReaderV5ProgressWriteResponse(
        ok=True,
        data=ReaderV5ProgressWriteData(
            acceptedMutationId=payload.mutation_id,
            acceptedRevision=result.accepted_revision,
            currentSnapshot=_snapshot(result.current_progress),
        ),
    )


@router.get(
    "/resources/{resource_id}/publication",
    response_class=ReaderV5PublicationResourceResponse,
)
def get_publication_root_v5(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Response:
    """Serve the resource's primary publication through the v5 namespace."""

    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    asset = media_resource_query(db).first_resource_asset(resource_id)
    if asset is None:
        raise _not_found()
    return media_streaming.send_file(
        media_streaming.stored_path(
            asset.path,
            settings,
            (Path(asset.source_root),),
        ),
        request,
        user.id,
        media_type=asset.mime_type,
        name=Path(asset.path).name,
        route="reader-v5-publication",
        asset_id=asset.id,
        as_attachment=False,
    )


@router.get(
    "/resources/{resource_id}/publication/{path:path}",
    response_class=ReaderV5PublicationResourceResponse,
)
def get_publication_resource_v5(
    resource_id: str,
    path: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Response:
    """Serve a publication resource through the shared safe adapter.

    This endpoint is intentionally not advertised as a progress/Locator
    source.  It exists for clients that need a resource URL and stays within
    the active Reader protocol namespace.
    """

    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    scope = _access_scope(db, user)
    runtime = getattr(request.app.state, "publication_navigation_runtime", None)
    if runtime is None:
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="出版物服务尚未就绪", code="PUBLICATION_SERVICE_UNAVAILABLE"
            )
        )
    try:
        publication = runtime.read_resource(
            session=db,
            resource_id=resource_id,
            access_scope=_publication_scope(scope),
            href=path,
        )
    except (
        PublicationNotFoundError,
        PublicationResourceNotFoundError,
        PublicationCorruptError,
        PublicationReadError,
        PublicationResourceTooLargeError,
        PublicationUnsupportedError,
    ) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.get_publication_resource_v5.failed",
            error,
        )
        _raise_publication_error(error)
    etag = f'"reader-v5-publication-{sha256(publication.content).hexdigest()}"'
    headers = {
        "Cache-Control": "private, no-store",
        "ETag": etag,
        "Vary": "Cookie",
    }
    if request.headers.get("if-none-match") == etag:
        return Response(status_code=304, headers=headers)
    return Response(
        content=publication.content,
        media_type=publication.media_type,
        headers=headers,
    )


@router.get(
    "/resources/{resource_id}/progress",
    response_model=ReaderV5ProgressStateResponse,
    response_model_by_alias=True,
)
def get_progress_v5(
    resource_id: str,
    request: Request,
    response: Response,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderV5ProgressStateResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5ValidationError,
    ),
]:
    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    try:
        progress = _service(request, db, settings).load_progress(
            user_id=user.id,
            resource_id=resource_id,
            access_scope=_access_scope(db, user),
        )
    except (ReaderV5ResourceNotFound, ReaderV5ResourceFormatUnsupported) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.get_progress_v5.failed",
            error,
        )
        _raise_service_error(error)
    headers = {
        "Cache-Control": "private, no-cache",
        "ETag": _progress_etag(progress),
        "Vary": "Cookie",
    }
    if request.headers.get("if-none-match") == headers["ETag"]:
        return cast(
            ReaderV5ProgressStateResponse,
            Response(status_code=304, headers=headers),
        )
    response.headers.update(headers)
    return ReaderV5ProgressStateResponse(
        ok=True,
        data=ReaderV5ProgressStateData(
            schemaVersion=5,
            progressSnapshot=_snapshot(progress) if progress is not None else None,
        ),
    )


def _preferences(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    payload: ReaderPreferencePatch,
) -> ReaderPreferenceResponse:
    actor = authorization_context(db, _current_user(db, request, settings))
    try:
        defaults, book = _service(request, db, settings).reader_preferences(
            actor,
            resource_id,
            json.dumps(payload.defaults, ensure_ascii=False)
            if payload.defaults is not None
            else None,
            json.dumps(payload.book, ensure_ascii=False)
            if payload.book is not None
            else None,
        )
    except ReaderV5ResourceNotFound as error:
        capture_exception(error)
        _raise_service_error(error)
    return ReaderPreferenceResponse(
        ok=True,
        data=ReaderPreferencePatch(
            defaults=json.loads(defaults) if defaults is not None else None,
            book=json.loads(book) if book is not None else None,
        ),
    )


def _bookmark_response(
    collection: ReaderV5BookmarkCollectionDto,
    response: Response,
) -> ReaderV5BookmarksResponse:
    response.headers.update(
        {
            "Cache-Control": "private, no-cache",
            "ETag": f'"reader-v5-bookmarks-{collection.revision}"',
            "Vary": "Cookie",
        }
    )
    return ReaderV5BookmarksResponse(
        ok=True,
        data=ReaderV5BookmarksData(
            bookmarks=_bookmark_models(list(collection.bookmarks))
        ),
    )


@router.get(
    "/resources/{resource_id}/preferences", response_model=ReaderPreferenceResponse
)
def get_reader_preferences(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderPreferenceResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError, ReaderV5NotFoundError, ReaderV5ValidationError
    ),
]:
    return _preferences(resource_id, request, db, settings, ReaderPreferencePatch())


@router.put(
    "/resources/{resource_id}/preferences", response_model=ReaderPreferenceResponse
)
def update_reader_preferences(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    payload: ReaderPreferencePatch,
) -> Annotated[
    ReaderPreferenceResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError, ReaderV5NotFoundError, ReaderV5ValidationError
    ),
]:
    return _preferences(resource_id, request, db, settings, payload)


@router.get("/device-settings", response_model=ReaderDevices)
def list_device_settings(
    request: Request, db: DatabaseSession, settings: ApplicationSettings
) -> ReaderDevices:
    user = _current_user(db, request, settings)
    rows = _service(request, db, settings).preference_devices(user.id)
    return ReaderDevices(
        ok=True,
        data=[
            ReaderDeviceInfo(id=key, name=name, updated=updated)
            for key, name, updated in rows
        ],
    )


@router.get("/device-settings/{device_id}", response_model=ReaderDeviceResponse)
def get_device_settings(
    device_id: FileId,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> ReaderDeviceResponse:
    user = _current_user(db, request, settings)
    payload = _service(request, db, settings).device_settings(user.id, device_id)
    if payload is None:
        raise _not_found()
    return ReaderDeviceResponse(
        ok=True, data=ReaderDeviceSettings.model_validate_json(payload)
    )


@router.put("/device-settings/{device_id}", response_model=ReaderDeviceMissingFiles)
def put_device_settings(
    device_id: FileId,
    payload: ReaderDeviceSettings,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> ReaderDeviceMissingFiles:
    user = _current_user(db, request, settings)
    values = payload.values
    assets = set()
    for key, field in (("fonts", "id"), ("themes", "backgroundId")):
        items = values.get("epub.personal." + key)
        if isinstance(items, list):
            for item in items:
                if (
                    isinstance(item, dict)
                    and isinstance(asset := item.get(field), str)
                    and asset
                ):
                    assets.add(asset)
    paper = values.get("epub.personal.paperImage")
    if isinstance(paper, str) and paper:
        assets.add(paper)
    missing = _service(request, db, settings).save_device_settings(
        user.id,
        device_id,
        json.dumps(payload.model_dump(), sort_keys=True, ensure_ascii=False),
        assets,
    )
    return ReaderDeviceMissingFiles(ok=True, data=missing)


@router.put("/preference-files/{asset_id}", response_model=ReaderFileStored)
def put_preference_file(
    asset_id: FileId,
    file: UploadFile,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderFileStored,
    ErrorResponses(ReaderV5UnauthorizedError, ReaderV5ValidationError),
]:
    user = _current_user(db, request, settings)
    _service(request, db, settings).store_reader_preference_file(
        user.id, asset_id, file.file.read()
    )
    return ReaderFileStored(ok=True, data=True)


@router.get(
    "/preference-files/{asset_id}", response_class=ReaderV5PublicationResourceResponse
)
def get_preference_file(
    asset_id: FileId,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Response:
    user = _current_user(db, request, settings)
    payload = _service(request, db, settings).reader_preference_file(user.id, asset_id)
    if payload is None:
        raise _not_found()
    return Response(
        content=payload,
        media_type="application/octet-stream",
        headers={
            "Cache-Control": "private, no-store",
            "X-Content-Type-Options": "nosniff",
        },
    )


def _annotation_model(row: AnnotationRecord) -> AnnotationMutation:
    content = row.value
    value = None
    if content is not None:
        value = AnnotationValue(
            anchor=AnnotationAnchor(
                edition=content.edition,
                spine=content.spine,
                offset=content.offset,
                locator=json.loads(content.locator.serialized),
            ),
            **json.loads(content.summary_json),
        )
    return AnnotationMutation(
        id=row.id, revision=row.revision, mutationId=row.mutation_id, value=value
    )


@router.get(
    "/resources/{resource_id}/annotations",
    response_model=AnnotationResponse,
    response_model_by_alias=True,
)
def list_annotations_v5(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    after: Annotated[int, Query(ge=0)] = 0,
) -> Annotated[
    AnnotationResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError, ReaderV5NotFoundError, ReaderV5ValidationError
    ),
]:
    actor = authorization_context(db, _current_user(db, request, settings))
    try:
        rows = _service(request, db, settings).list_annotations(
            actor, resource_id, after
        )
    except ReaderV5ResourceNotFound as error:
        capture_exception(error)
        _raise_service_error(error)
    return AnnotationResponse(
        ok=True, data=AnnotationChanges(items=[_annotation_model(row) for row in rows])
    )


@router.put(
    "/resources/{resource_id}/annotations",
    response_model=AnnotationResponse,
    response_model_by_alias=True,
)
def save_annotation_v5(
    resource_id: str,
    payload: AnnotationMutation,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    AnnotationResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError, ReaderV5NotFoundError, ReaderV5ValidationError
    ),
]:
    actor = authorization_context(db, _current_user(db, request, settings))
    value = payload.value
    content = (
        None
        if value is None
        else AnnotationContent(
            edition=value.anchor.edition,
            spine=value.anchor.spine,
            offset=value.anchor.offset,
            locator=OpaqueLocator.from_object(value.anchor.locator),
            summary_json=value.model_dump_json(by_alias=True, exclude={"anchor"}),
        )
    )
    change = AnnotationRecord(
        payload.id, payload.revision, payload.mutation_id, content
    )
    try:
        current = _service(request, db, settings).save_annotation(
            actor, resource_id, change
        )
    except ReaderV5ResourceNotFound as error:
        capture_exception(error)
        _raise_service_error(error)
    return AnnotationResponse(
        ok=True,
        data=AnnotationChanges(
            items=[] if current is None else [_annotation_model(current)]
        ),
    )


@router.get(
    "/annotations",
    response_model=LibraryAnnotationsResponse,
    response_model_by_alias=True,
)
def library_annotations_v5(
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    LibraryAnnotationsResponse,
    ErrorResponses(ReaderV5UnauthorizedError, ReaderV5ValidationError),
]:
    actor = authorization_context(db, _current_user(db, request, settings))
    rows = _service(request, db, settings).library_annotations(actor)
    return LibraryAnnotationsResponse(
        ok=True,
        data=LibraryAnnotations(
            items=[
                LibraryAnnotationSummary(
                    id=row.id,
                    bookId=row.book_id,
                    resourceId=row.resource_id,
                    title=row.title,
                    **json.loads(row.summary_json),
                )
                for row in rows
            ]
        ),
    )


def _bookmark_revisions(if_match: str | None) -> frozenset[str] | None:
    if if_match is None or if_match.strip() == "*":
        return None
    prefix = '"reader-v5-bookmarks-'
    return frozenset(
        tag[len(prefix) : -1]
        for part in if_match.split(",")
        if (tag := part.strip()).startswith(prefix) and tag.endswith('"')
    )


@router.get(
    "/resources/{resource_id}/bookmarks",
    response_model=ReaderV5BookmarksResponse,
    response_model_by_alias=True,
)
def list_bookmarks_v5(
    resource_id: str,
    request: Request,
    response: Response,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderV5BookmarksResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5ValidationError,
    ),
]:
    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    try:
        bookmarks = _service(request, db, settings).load_bookmarks(
            user_id=user.id,
            resource_id=resource_id,
            access_scope=_access_scope(db, user),
        )
    except (ReaderV5ResourceNotFound, ReaderV5ResourceFormatUnsupported) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.list_bookmarks_v5.failed",
            error,
        )
        _raise_service_error(error)
    return _bookmark_response(bookmarks, response)


@router.put(
    "/resources/{resource_id}/bookmarks",
    response_model=ReaderV5BookmarksResponse,
    response_model_by_alias=True,
)
def replace_bookmarks_v5(
    resource_id: str,
    payload: ReaderV5BookmarksReplaceRequest,
    request: Request,
    response: Response,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderV5BookmarksResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5BookmarksChangedError,
        ReaderV5ValidationError,
    ),
]:
    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    try:
        bookmarks = _service(request, db, settings).replace_bookmarks(
            ReplaceBookmarksV5Command(
                user_id=user.id,
                resource_id=resource_id,
                access_scope=_access_scope(db, user),
                expected_revisions=_bookmark_revisions(request.headers.get("if-match")),
                bookmarks=tuple(
                    ReaderV5BookmarkInputDto(
                        bookmark_id=bookmark.id,
                        position=_position_dto(bookmark.position),
                        label=bookmark.label,
                        created_at=bookmark.created_at,
                    )
                    for bookmark in payload.bookmarks
                ),
            )
        )
    except (ReaderV5ResourceNotFound, ReaderV5ResourceFormatUnsupported) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.replace_bookmarks_v5.failed",
            error,
        )
        _raise_service_error(error)
    if bookmarks is None:
        raise ReaderV5BookmarksChangedError(
            ReaderV5ErrorBody(
                message="书签已在其他设备更新，请刷新后重试。",
                code="READER_BOOKMARKS_CHANGED",
            )
        )
    return _bookmark_response(bookmarks, response)


@router.put(
    "/resources/{resource_id}/reading-status",
    response_model=ReaderReadingStatusResponse,
    response_model_by_alias=True,
)
def set_reading_status_v5(
    resource_id: str,
    payload: ReaderReadingStatusPut,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderReadingStatusResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5ValidationError,
    ),
]:
    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    try:
        service = _service(request, db, settings)
        service.set_reading_status(
            SetReadingStatusV5Command(
                user_id=user.id,
                resource_id=resource_id,
                access_scope=_access_scope(db, user),
                status=payload.status,
            )
        )
        progress = service.load_progress(
            user_id=user.id,
            resource_id=resource_id,
            access_scope=_access_scope(db, user),
        )
    except (ReaderV5ResourceNotFound, ReaderV5ResourceFormatUnsupported) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.set_reading_status_v5.failed",
            error,
        )
        _raise_service_error(error)
    return ReaderReadingStatusResponse(
        data=ReaderReadingStatusData(
            resourceId=resource_id,
            status=payload.status,
            percent=display_percent_for_status(
                progress.position.presentation.display_percent if progress else 0,
                payload.status,
            ),
        )
    )


@router.get(
    "/resources/{resource_id}/reading-status",
    response_model=ReaderReadingStatusResponse,
    response_model_by_alias=True,
)
def get_reading_status_v5(
    resource_id: str,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderReadingStatusResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5ValidationError,
    ),
]:
    """Read independent v5 status without creating or deriving a Locator."""

    user = _current_user(db, request, settings)
    if not can_access_resource(db, user, resource_id):
        raise _not_found()
    service = _service(request, db, settings)
    try:
        status = service.get_reading_status(
            user_id=user.id,
            resource_id=resource_id,
            access_scope=_access_scope(db, user),
        )
        progress = service.load_progress(
            user_id=user.id,
            resource_id=resource_id,
            access_scope=_access_scope(db, user),
        )
    except (ReaderV5ResourceNotFound, ReaderV5ResourceFormatUnsupported) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.reader.presentation.v5.get_reading_status_v5.failed",
            error,
        )
        _raise_service_error(error)
    return ReaderReadingStatusResponse(
        data=ReaderReadingStatusData(
            resourceId=resource_id,
            status=status.status if status is not None else "UNREAD",
            percent=(
                display_percent_for_status(
                    progress.position.presentation.display_percent if progress else 0,
                    status.status,
                )
                if status is not None
                else (progress.position.presentation.display_percent if progress else 0)
            ),
        )
    )


def _comic_password(request: Request) -> str | None:
    value = request.headers.get("X-Comic-Password")
    if not value:
        return None
    try:
        return base64.b64decode(value, validate=True).decode("utf-8") or None
    except (binascii.Error, UnicodeError, ValueError) as error:
        capture_exception(error, persist=False)
        raise _password_prompt(invalid=True) from error


def _password_prompt(*, invalid: bool) -> ReaderV5ValidationError:
    return ReaderV5ValidationError(
        ReaderV5ErrorBody(
            message="密码不正确，请重试" if invalid else "请输入压缩包密码",
            code="COMIC_PASSWORD_INVALID" if invalid else "COMIC_PASSWORD_REQUIRED",
        )
    )


@router.get(
    "/resources/{resource_id}/comic/manifest",
    response_model=ReaderComicManifestResponse,
    response_model_by_alias=True,
)
def get_comic_manifest_v5(
    resource_id: str,
    request: Request,
    response: Response,
    db: DatabaseSession,
    settings: ApplicationSettings,
) -> Annotated[
    ReaderComicManifestResponse,
    ErrorResponses(
        ReaderV5UnauthorizedError,
        ReaderV5NotFoundError,
        ReaderV5ValidationError,
    ),
]:
    _user, _scope, bootstrap = _authorized_bootstrap(db, request, settings, resource_id)
    source_format = bootstrap.context.resource.source_format.strip().lower()
    if source_format not in _COMIC_SOURCE_FORMATS:
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="当前资源不是漫画 Publication",
                code="READER_LOCATION_FORMAT_MISMATCH",
            )
        )
    projection = media_page_index.load_read_only(db, resource_id)
    db.expunge_all()
    db.close()
    password = _comic_password(request)
    index = media_page_index.resolve_read_only(
        projection, password=password, verify_password=bool(password)
    )
    if any(source.password_required for source in index.sources):
        raise _password_prompt(invalid=bool(password))
    etag = f'"comic-manifest-{index.revision.removeprefix("sha256:")}"'
    headers = {"Cache-Control": "private, no-cache", "ETag": etag, "Vary": "Cookie"}
    if password:
        headers["Cache-Control"] = "private, no-store"
    if request.headers.get("if-none-match") == etag:
        return cast(
            ReaderComicManifestResponse, Response(status_code=304, headers=headers)
        )
    if not index.pages:
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="漫画页索引尚未就绪", code="COMIC_MANIFEST_UNAVAILABLE"
            )
        )
    pages = [
        ReaderComicManifestPage(
            pageIndex=page_index,
            resourceHref=f"pages/{page_index}",
            title=page.title or None,
            mediaType=page.media_type or "application/octet-stream",
            width=page.width,
            height=page.height,
            sizeBytes=page.size,
        )
        for page_index, page in enumerate(index.pages)
    ]
    response.headers.update(headers)
    result = ReaderComicManifestResponse(
        data=ReaderComicManifestData(
            schemaVersion=2,
            kind="comic",
            resourceId=resource_id,
            revision=index.revision,
            sourceFormat=cast(
                Literal["cbz", "zip", "cbr", "rar", "cb7", "7z", "image_dir"], source_format
            ),
            pageCount=len(pages),
            readingDirection=next(
                (s.reading_direction for s in index.sources if s.role == "PRIMARY"), None
            ),
            readingOrder=pages,
        )
    )
    return result


@router.get(
    "/resources/{resource_id}/comic/pages/{page_index}",
    response_class=ReaderComicPageResponse,
)
def get_comic_page_v5(
    resource_id: str,
    page_index: int,
    request: Request,
    db: DatabaseSession,
    settings: ApplicationSettings,
    image_variant: Annotated[
        Literal["original", "data-saver"], Query(alias="imageVariant")
    ] = "original",
    revision: str | None = None,
    portable: bool = False,
) -> Response:
    user, _scope, bootstrap = _authorized_bootstrap(db, request, settings, resource_id)
    source_format = bootstrap.context.resource.source_format.strip().lower()
    if source_format not in _COMIC_SOURCE_FORMATS:
        raise ReaderV5ValidationError(
            ReaderV5ErrorBody(
                message="当前资源不是漫画 Publication",
                code="READER_LOCATION_FORMAT_MISMATCH",
            )
        )
    actor_id = user.id
    projection = media_page_index.load_read_only(db, resource_id)
    db.expunge_all()
    db.close()
    password = _comic_password(request)
    index = media_page_index.resolve_read_only(projection, password=password)
    if any(item.password_required for item in index.sources):
        raise _password_prompt(invalid=bool(password))
    if revision != index.revision:
        rule = reader_safety_rule(ReaderSafetyRuleId.COMIC_MANIFEST_REVISION)
        return fail(
            "Comic resource changed",
            status_code=412,
            code=rule.error_code.value if rule.error_code is not None else None,
            params={"ruleId": rule.id.value},
        )
    if page_index < 0 or page_index >= len(index.pages):
        raise ReaderV5NotFoundError(
            ReaderV5ErrorBody(message="漫画页面不存在", code="COMIC_PAGE_OUT_OF_RANGE")
        )
    page = index.pages[page_index]
    source = index.source_for(page.asset_id)
    if source is None or source.role not in {"PRIMARY", "PAGE"}:
        raise _not_found()
    _ = image_variant
    if source.role == "PRIMARY":
        page_response = media_streaming.send_comic_page_zip_entry(
            media_streaming.stored_path(
                source.path, settings, (Path(source.source_root),)
            ),
            page.href,
            request,
            actor_id,
            settings,
            page.media_type,
            route="reader-v5-comic-page",
            asset_id=page.id,
            password=password, portable=portable,
        )
    else:
        page_response = media_streaming.send_comic_page_file(
            media_streaming.stored_path(
                page.href, settings, (Path(source.source_root),)
            ),
            request,
            actor_id,
            settings,
            media_type=page.media_type,
            route="reader-v5-comic-page",
            asset_id=page.id,
            portable=portable,
        )
    page_response.headers["Cache-Control"] = "private, no-store"
    page_response.headers["X-Comic-Page-Index"] = str(page_index)
    page_response.headers["X-Comic-Resource-Href"] = f"pages/{page_index}"
    page_response.headers["X-Comic-Revision"] = index.revision
    return page_response


__all__ = ["router"]
