"""Write HTTP adapters for upload and ContinueImport."""

from __future__ import annotations

import logging
import time
from pathlib import Path
from typing import Annotated, Never
from urllib.parse import unquote

from fastapi import APIRouter, Depends, File, Form, Request, UploadFile
from fastapi.responses import Response
from sqlalchemy.orm import Session
from starlette.concurrency import run_in_threadpool
from starlette.datastructures import UploadFile as IncomingFile
from starlette.formparsers import MultiPartException, MultiPartParser

from app.api.deps import require_user
from app.api.typed_route import TypedContractRoute
from app.bootstrap.download import Receiving, Transfers, WifiGrants
from app.bootstrap.imports import (
    continue_import_task,
    continue_library_import,
    continue_source_import,
    get_import_task,
    get_library,
    source_node_library_id,
)
from app.bootstrap.system import (
    persist_system_setting_values,
    prepare_system_setting_values,
)
from app.contracts.http import HttpContractModel, SuccessEnvelope
from app.contracts.http_errors import ErrorResponses
from app.core.authorization import authorization_context, can_access_library
from app.core.config import Settings, get_settings
from app.core.exception_diagnostics import capture_exception, record_exception
from app.db.session import get_db
from app.models.auth import User
from app.models.common import cuid
from app.modules.imports.application.file_types import is_directory_member
from app.modules.imports.application.library_paths import InvalidTargetDirectory
from app.modules.imports.application.readable_resource.continue_import import (
    ContinueImportResult,
)
from app.modules.imports.application.save_uploaded_files import upload_relative_path
from app.modules.imports.presentation.path_helpers import enabled_library_for_path
from app.modules.imports.presentation.schemas import (
    ContinueImportPayload,
    ContinueImportResponse,
    ImportBadRequestError,
    ImportErrorBody,
    ImportFileListDetails,
    ImportForbiddenError,
    ImportInternalError,
    ImportNotFoundError,
    ImportPayloadTooLargeError,
    ImportUploadPayload,
    ImportUploadResponse,
)
from app.modules.imports.public import (
    MissingEntryPolicy,
    UploadFileTooLargeError,
    UploadPublicationError,
    UploadSource,
    is_supported_import_filename,
    safe_upload_filename,
    target_directory_from_path,
)
from app.services.import_preferences import (
    extension_is_allowed,
    load_raw_import_preferences_projection,
    matches_ignore_patterns,
    prepare_import_preferences,
)

router = APIRouter(tags=["imports-write"], route_class=TypedContractRoute)
logger = logging.getLogger(__name__)


def _raise_import_error(
    message: str,
    status_code: int = 400,
    details: ImportFileListDetails | None = None,
    *,
    code: str | None = None,
    cause: BaseException | None = None,
) -> Never:
    body = ImportErrorBody(message=message, code=code, details=details)
    error: Exception
    if status_code == 403:
        error = ImportForbiddenError(body)
    elif status_code == 404:
        error = ImportNotFoundError(body)
    elif status_code == 413:
        error = ImportPayloadTooLargeError(body)
    elif status_code == 500:
        error = ImportInternalError(body)
    else:
        error = ImportBadRequestError(body)
    if cause is None:
        raise error
    raise error from cause


def _auth(
    db: Session, request: Request, settings: Settings
) -> tuple[User | None, Response | None]:
    return require_user(db, request, settings)


def _continue_payload(result: ContinueImportResult) -> dict[str, object]:
    return {
        "taskId": result.task_id,
        "libraryId": result.library_id,
        "sourceNodeId": result.source_node_id,
        "enqueued": result.enqueued,
    }


@router.post("/books/import", status_code=202, response_model=ImportUploadResponse)
def import_book_files(
    request: Request,
    file: Annotated[list[UploadFile] | None, File()] = None,
    files: Annotated[list[UploadFile] | None, File()] = None,
    target_path: Annotated[str | None, Form(alias="targetPath")] = None,
    paths: Annotated[list[str] | None, Form(alias="relativePaths")] = None,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Annotated[
    ImportUploadResponse | Response,
    ErrorResponses(
        ImportBadRequestError,
        ImportForbiddenError,
        ImportNotFoundError,
        ImportPayloadTooLargeError,
        ImportInternalError,
    ),
]:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    if user is None:
        _raise_import_error("当前用户无权导入文件", status_code=403)

    return publish_selection(
        db, user, [*(file or []), *(files or [])], target_path, paths
    )


def publish_selection(
    db: Session,
    user: User,
    uploads: list[IncomingFile],
    target_path: str | None,
    paths: list[str] | None,
    received: Receiving | None = None,
) -> ImportUploadResponse:
    transfer_id = received.id if received else cuid()
    if not uploads:
        _raise_import_error("请选择要导入的文件")

    upload_names = tuple(
        safe_upload_filename(upload.filename or "upload") for upload in uploads
    )
    if paths:
        try:
            upload_names = tuple(
                upload_relative_path(path, name)
                for path, name in zip(paths, upload_names, strict=True)
            )
        except ValueError as exc:
            capture_exception(exc)
            _raise_import_error(
                "上传文件相对路径无效 / Invalid relative path",
                code="INVALID_UPLOAD_PATH",
                cause=exc,
            )
    unsupported = [
        name
        for name in upload_names
        if not is_supported_import_filename(name) and not is_directory_member(name)
    ]
    if unsupported:
        _raise_import_error(
            "当前版本不支持以下文件后缀。",
            details=ImportFileListDetails(files=unsupported),
        )

    import_preferences = prepare_import_preferences(
        load_raw_import_preferences_projection(db)
    )
    disabled_extensions = [
        name
        for name in upload_names
        if not is_directory_member(name)
        and not extension_is_allowed(Path(name), import_preferences)
    ]
    if disabled_extensions:
        _raise_import_error(
            "部分文件后缀已在导入偏好中关闭。",
            details=ImportFileListDetails(files=disabled_extensions),
        )

    try:
        upload_directory = target_directory_from_path(target_path, "上传")
    except InvalidTargetDirectory as exc:
        capture_exception(exc, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.imports.presentation.writes.import_book_files.failed",
            exc,
        )
        _raise_import_error(str(exc), cause=exc)
    ignored_files = [
        name
        for name in upload_names
        if matches_ignore_patterns(
            upload_directory / name,
            import_preferences.ignore_patterns,
        )
    ]
    if ignored_files:
        _raise_import_error(
            "部分文件命中全局导入忽略规则。",
            details=ImportFileListDetails(files=ignored_files),
        )

    library = enabled_library_for_path(db, upload_directory)
    library_id = str((library or {}).get("id") or "") or None
    if library_id is None:
        _raise_import_error(
            "上传目录必须位于已启用的书库中",
            code="UPLOAD_TARGET_OUTSIDE_LIBRARY",
        )
    if received and (
        received.session.target.library_id != library_id
        or received.directory != upload_directory
    ):
        _raise_import_error("传书目录已失效", status_code=404, code="LIBRARY_NOT_FOUND")
    if not can_access_library(db, user, library_id):
        _raise_import_error(
            "目标文件夹不存在或无权访问",
            status_code=404,
            code="LIBRARY_NOT_FOUND",
        )

    actor_id = user.id
    sources = tuple(
        UploadSource(
            filename=name,
            stream=upload.file,
            size_bytes=upload.size,
        )
        for upload, name in zip(uploads, upload_names, strict=True)
    )

    # End any read transaction before touching the filesystem.  ContinueImport
    # opens its own short database transaction after publication succeeds.
    db.close()

    def publication_failure(error: UploadPublicationError) -> None:
        record_exception(
            logger,
            "modules.imports.presentation.writes.import_book_files.failed",
            error,
        )

    try:
        saved_uploads, scan_id = Transfers(
            db, scan=continue_library_import, on_failure=publication_failure
        ).upload(
            actor_id,
            library_id,
            Path(str((library or {})["rootPath"])),
            upload_directory,
            sources,
            transfer_id=transfer_id,
            wifi=received is not None,
        )
    except UploadPublicationError as error:
        capture_exception(
            error, persist=False
        )  # Already logged by publication_failure.
        details = ImportFileListDetails(
            files=list(upload_names[len(error.saved_files) :]), transferId=transfer_id
        )
        if isinstance(error, UploadFileTooLargeError):
            _raise_import_error(
                "单个文件不能超过 2 GiB（2,147,483,648 字节） / "
                "Each file must be no larger than 2 GiB (2,147,483,648 bytes).",
                status_code=413,
                details=details,
                code=error.code,
                cause=error,
            )
        _raise_import_error(
            "保存上传文件失败", status_code=500, details=details, cause=error
        )

    if not received:
        persist_system_setting_values(
            db,
            prepare_system_setting_values(
                {"library.lastUploadTargetPath": str(upload_directory)}
            ),
        )
    logger.info(
        "upload.files_saved",
        extra={
            "actor_id": actor_id,
            "target_directory": str(upload_directory),
            "file_count": len(saved_uploads),
            "library_id": library_id,
            "task_id": scan_id,
        },
    )
    return ImportUploadResponse(
        data=ImportUploadPayload.model_validate(
            {
                "results": [
                    {
                        "sourcePath": str(saved.path),
                        "file": saved.filename,
                        "sizeBytes": saved.size_bytes,
                    }
                    for saved in saved_uploads
                ],
                "saved": len(saved_uploads),
                "taskId": scan_id,
                "transferId": transfer_id,
            }
        )
    )


@router.post(
    "/libraries/{library_id}/scan",
    status_code=202,
    response_model=ContinueImportResponse,
)
def continue_library(
    library_id: str,
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Annotated[
    ContinueImportResponse | Response,
    ErrorResponses(ImportForbiddenError, ImportNotFoundError),
]:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    library = get_library(db, library_id)
    if (
        user is None
        or library is None
        or not bool(library.get("enabled"))
        or not can_access_library(db, user, library_id)
    ):
        _raise_import_error("书库不存在或无权访问", status_code=404)
    try:
        result = continue_library_import(db, library_id)
    except LookupError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.imports.presentation.writes.continue_library.failed",
            error,
        )
        _raise_import_error("书库不存在", status_code=404, code="LIBRARY_NOT_FOUND")
    return ContinueImportResponse(
        data=ContinueImportPayload.model_validate(_continue_payload(result))
    )


@router.post(
    "/library-import-tasks/{task_id}/continue",
    status_code=202,
    response_model=ContinueImportResponse,
    include_in_schema=False,
)
@router.post(
    "/library-import-tasks/{task_id}/reimport",
    status_code=202,
    response_model=ContinueImportResponse,
)
def continue_library_import_task(
    task_id: str,
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Annotated[
    ContinueImportResponse | Response,
    ErrorResponses(ImportForbiddenError, ImportNotFoundError),
]:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    if user is None:
        _raise_import_error("任务不存在", status_code=404, code="IMPORT_TASK_NOT_FOUND")
    task = get_import_task(db, task_id, authorization_context(db, user))
    library_id = None if task is None else task.get("libraryId")
    library = get_library(db, library_id) if isinstance(library_id, str) else None
    if library is None or not bool(library.get("enabled")):
        _raise_import_error("任务不存在", status_code=404, code="IMPORT_TASK_NOT_FOUND")
    try:
        result = continue_import_task(db, task_id)
    except LookupError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.imports.presentation.writes.continue_library_import_task.failed",
            error,
        )
        _raise_import_error("任务不存在", status_code=404, code="IMPORT_TASK_NOT_FOUND")
    return ContinueImportResponse(
        data=ContinueImportPayload.model_validate(_continue_payload(result))
    )


@router.post(
    "/source-nodes/{source_node_id}/continue",
    status_code=202,
    response_model=ContinueImportResponse,
)
def continue_source_node(
    source_node_id: str,
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> Annotated[
    ContinueImportResponse | Response,
    ErrorResponses(ImportForbiddenError, ImportNotFoundError),
]:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    if user is None:
        _raise_import_error("目录不存在或无权访问", status_code=404)
    library_id = source_node_library_id(db, source_node_id)
    library = get_library(db, library_id) if library_id is not None else None
    if (
        library_id is None
        or library is None
        or not bool(library.get("enabled"))
        or not can_access_library(db, user, library_id)
    ):
        _raise_import_error("目录不存在或无权访问", status_code=404)
    try:
        result = continue_source_import(
            db,
            source_node_id,
            missing_entry_policy=MissingEntryPolicy.PRUNE_MISSING,
        )
    except LookupError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.imports.presentation.writes.continue_source_node.failed",
            error,
        )
        _raise_import_error("目录不存在", status_code=404, code="SOURCE_NODE_NOT_FOUND")
    return ContinueImportResponse(
        data=ContinueImportPayload.model_validate(_continue_payload(result))
    )


__all__ = ["router"]


class WifiReceipt(HttpContractModel):
    transferId: str


@router.post(
    "/wifi/upload", response_model=SuccessEnvelope[WifiReceipt], status_code=202
)
async def wifi_upload(
    request: Request, db: Session = Depends(get_db)
) -> Annotated[
    SuccessEnvelope[WifiReceipt] | Response,
    ErrorResponses(
        ImportBadRequestError,
        ImportForbiddenError,
        ImportNotFoundError,
        ImportPayloadTooLargeError,
        ImportInternalError,
    ),
]:
    grants = WifiGrants(db)
    length = request.headers.get("content-length", "")
    try:
        received = await run_in_threadpool(
            grants.receive,
            request.headers.get("X-Wifi-Token", ""),
            request.headers.get("X-Wifi-Client", ""),
            int(length) if length.isdecimal() else None,
            safe_upload_filename(unquote(request.headers.get("X-Upload-Name", "WiFi"))),
        )
    except (LookupError, ValueError) as exc:
        capture_exception(exc)
        _raise_import_error(
            "传书链接已失效 / Transfer link unavailable",
            404,
            code="WIFI_SESSION_NOT_FOUND",
            cause=exc,
        )

    async def chunks():
        count = 0
        updated = time.monotonic()
        async for chunk in request.stream():
            count += len(chunk)
            if time.monotonic() - updated >= 0.4:
                await run_in_threadpool(grants.progress, received.id, count)
                updated = time.monotonic()
            yield chunk

    def publish(uploads: list[IncomingFile], paths: list[str]):
        try:
            user = grants.actor(received)
        except LookupError as exc:
            capture_exception(exc)
            _raise_import_error(
                "传书链接已失效", 404, code="WIFI_SESSION_NOT_FOUND", cause=exc
            )
        publish_selection(db, user, uploads, str(received.directory), paths, received)

    try:
        parser = MultiPartParser(
            request.headers, chunks(), max_files=float("inf"), max_fields=float("inf")
        )
        form = await parser.parse()
        try:
            uploads = [v for v in form.getlist("files") if isinstance(v, IncomingFile)]
            paths = [v for v in form.getlist("relativePaths") if isinstance(v, str)]
            await run_in_threadpool(publish, uploads, paths)
        finally:
            await form.close()
    except MultiPartException as exc:
        capture_exception(exc)
        await run_in_threadpool(grants.failed, received.id)
        _raise_import_error("无法读取上传文件 / Invalid multipart upload", cause=exc)
    except BaseException as exc:
        capture_exception(exc, persist=False)
        await run_in_threadpool(grants.failed, received.id)
        raise
    return SuccessEnvelope(data=WifiReceipt(transferId=received.id))
