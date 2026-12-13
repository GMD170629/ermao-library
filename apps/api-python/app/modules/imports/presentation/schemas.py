"""Validated HTTP contracts for library management and ContinueImport."""

from __future__ import annotations

from datetime import datetime
from typing import Literal

from pydantic import Field, field_validator

from app.contracts.http import HttpContractModel, SuccessEnvelope
from app.contracts.http_errors import HttpContractError
from app.modules.library.public import LibraryOrganizationMode
from app.modules.metadata.public import validate_filename_template


class Library(HttpContractModel):
    allow_empty_library_cleanup: bool = Field(
        default=False, alias="allowEmptyLibraryCleanup"
    )
    id: str
    name: str
    root_path: str = Field(alias="rootPath")
    organization_mode: LibraryOrganizationMode = Field(alias="organizationMode")
    enabled: bool
    filename_template: str | None = Field(default=None, alias="filenameTemplate")
    ignore_patterns: str | None = Field(default=None, alias="ignorePatterns")
    ignore_hidden: bool = Field(alias="ignoreHidden")
    min_file_size_bytes: int = Field(alias="minFileSizeBytes")
    description: str | None
    created_at: datetime = Field(alias="createdAt")
    updated_at: datetime = Field(alias="updatedAt")


class FilenameTemplateRequest(HttpContractModel):
    filename_template: str | None = Field(default=None, alias="filenameTemplate")

    @field_validator("filename_template")
    @classmethod
    def validate_template(cls, value: str | None) -> str | None:
        return validate_filename_template(value) if value and value.strip() else None


class FilenamePreviewRequest(HttpContractModel):
    template: str
    name: str
    directory: bool = False


class FilenamePreviewPayload(HttpContractModel):
    status: Literal["invalid", "unmatched", "matched"]
    title: str | None = None
    subtitle: str | None = None
    publisher: str | None = None
    year: str | None = None


FilenamePreviewResponse = SuccessEnvelope[FilenamePreviewPayload]


class CreateLibraryRequest(FilenameTemplateRequest):
    allow_empty_library_cleanup: bool = Field(
        default=False, alias="allowEmptyLibraryCleanup"
    )
    root_path: str = Field(alias="rootPath", min_length=1)
    name: str | None = None
    organization_mode: LibraryOrganizationMode = Field(alias="organizationMode")
    enabled: bool = True
    ignore_patterns: str | None = Field(default=None, alias="ignorePatterns")
    ignore_hidden: bool = Field(default=True, alias="ignoreHidden")
    min_file_size_bytes: int = Field(default=10240, ge=0, alias="minFileSizeBytes")
    description: str | None = None


class UpdateLibraryRequest(FilenameTemplateRequest):
    allow_empty_library_cleanup: bool | None = Field(
        default=None, alias="allowEmptyLibraryCleanup"
    )
    root_path: str | None = Field(default=None, alias="rootPath")
    name: str | None = None
    organization_mode: LibraryOrganizationMode | None = Field(
        default=None, alias="organizationMode"
    )
    enabled: bool | None = None
    ignore_patterns: str | None = Field(default=None, alias="ignorePatterns")
    ignore_hidden: bool | None = Field(default=None, alias="ignoreHidden")
    min_file_size_bytes: int | None = Field(
        default=None, ge=0, alias="minFileSizeBytes"
    )
    description: str | None = None


class UpdateLibraryOrderRequest(HttpContractModel):
    library_ids: list[str] = Field(alias="libraryIds", min_length=1)


class ParseReleaseTitleRequest(HttpContractModel):
    title: str = ""


class LibrariesPayload(HttpContractModel):
    libraries: list[Library]
    last_upload_target_path: str | None = Field(alias="lastUploadTargetPath")
    last_download_target_path: str | None = Field(alias="lastDownloadTargetPath")


class LibraryPayload(HttpContractModel):
    library: Library


class LibraryDirectoryChild(HttpContractModel):
    name: str
    path: str
    readable: bool
    mount_root: str | None = Field(default=None, alias="mountRoot")


class LibraryDirectoryNode(LibraryDirectoryChild):
    mounted_only: bool = Field(default=False, alias="mountedOnly")
    error: str | None
    children: list[LibraryDirectoryChild]


class LibraryDirectoryPayload(HttpContractModel):
    node: LibraryDirectoryNode


class DeletedLibraryPayload(HttpContractModel):
    deleted: bool
    id: str


class ParsedReleaseTitle(HttpContractModel):
    title: str
    volume: float | None
    chapter: float | None


class ParsedReleaseTitlePayload(HttpContractModel):
    parsed: ParsedReleaseTitle


LibrariesResponse = SuccessEnvelope[LibrariesPayload]
LibraryResponse = SuccessEnvelope[LibraryPayload]
LibraryDirectoryResponse = SuccessEnvelope[LibraryDirectoryPayload]
DeletedLibraryResponse = SuccessEnvelope[DeletedLibraryPayload]
ParsedReleaseTitleResponse = SuccessEnvelope[ParsedReleaseTitlePayload]


class ContinueImportPayload(HttpContractModel):
    task_id: str | None = Field(default=None, alias="taskId")
    library_id: str = Field(alias="libraryId")
    source_node_id: str | None = Field(default=None, alias="sourceNodeId")
    enqueued: bool


ContinueImportResponse = SuccessEnvelope[ContinueImportPayload]


class LibraryImportWaitingView(HttpContractModel):
    """Read-only explanation of why a queued task is not yet executable."""

    reason: Literal["SCAN_ACTIVE", "SCAN_INCOMPLETE", "IMPORT_ACTIVE"]
    scope: str | None = None
    recovery: Literal["RETRY_SCAN"] | None = None


class LibraryImportTaskView(HttpContractModel):
    """The public, read-only projection of one canonical import task."""

    id: str
    kind: Literal[
        "SCAN_LIBRARY",
        "CONTINUE_SOURCE",
        "IMPORT_ASSET",
        "IMPORT_RESOURCE",
        "IDENTIFY_BOOK",
        "IMPORT_BOOK",
    ]
    library_id: str = Field(alias="libraryId")
    library_name: str | None = Field(default=None, alias="libraryName")
    resource_id: str | None = Field(default=None, alias="resourceId")
    resource_title: str | None = Field(default=None, alias="resourceTitle")
    source_node_id: str | None = Field(default=None, alias="sourceNodeId")
    source_name: str | None = Field(default=None, alias="sourceName")
    source_relative_path: str | None = Field(default=None, alias="sourceRelativePath")
    book_title: str | None = Field(default=None, alias="bookTitle")
    role: Literal["PRIMARY", "TRACK", "PAGE", "SIDECAR", "SUPPLEMENT"] | None = None
    state: Literal["QUEUED", "RUNNING", "SUCCEEDED", "FAILED"]
    error_summary: str | None = Field(default=None, alias="errorSummary")
    waiting_for: LibraryImportWaitingView | None = Field(
        default=None, alias="waitingFor"
    )
    created_at: datetime = Field(alias="createdAt")
    started_at: datetime | None = Field(default=None, alias="startedAt")
    finished_at: datetime | None = Field(default=None, alias="finishedAt")


class LibraryImportTaskListPayload(HttpContractModel):
    tasks: list[LibraryImportTaskView]
    page: int
    page_size: int = Field(alias="pageSize")
    total: int
    total_pages: int = Field(alias="totalPages")
    queued: int
    running: int
    completed: int
    failed: int


class LibraryImportTaskDetailPayload(HttpContractModel):
    task: LibraryImportTaskView


LibraryImportTaskListResponse = SuccessEnvelope[LibraryImportTaskListPayload]
LibraryImportTaskDetailResponse = SuccessEnvelope[LibraryImportTaskDetailPayload]


class SavedUploadResult(HttpContractModel):
    source_path: str = Field(alias="sourcePath")
    file: str
    size_bytes: int = Field(alias="sizeBytes")


class ImportUploadPayload(HttpContractModel):
    transfer_id: str | None = Field(default=None, alias="transferId")
    results: list[SavedUploadResult]
    saved: int
    task_id: str | None = Field(default=None, alias="taskId")


ImportUploadResponse = SuccessEnvelope[ImportUploadPayload]


class ImportFileListDetails(HttpContractModel):
    transfer_id: str | None = Field(default=None, alias="transferId")
    files: list[str]


class ImportLibraryConflictDetails(HttpContractModel):
    root_path: str = Field(alias="rootPath")


class ImportErrorBody(HttpContractModel):
    message: str
    code: str | None = None
    details: ImportFileListDetails | ImportLibraryConflictDetails | None = None


class ImportBadRequestError(HttpContractError[ImportErrorBody]):
    status_code = 400
    body_model = ImportErrorBody


class ImportPayloadTooLargeError(HttpContractError[ImportErrorBody]):
    status_code = 413
    body_model = ImportErrorBody


class ImportForbiddenError(HttpContractError[ImportErrorBody]):
    status_code = 403
    body_model = ImportErrorBody


class ImportNotFoundError(HttpContractError[ImportErrorBody]):
    status_code = 404
    body_model = ImportErrorBody


class ImportConflictError(HttpContractError[ImportErrorBody]):
    status_code = 409
    body_model = ImportErrorBody


class ImportInternalError(HttpContractError[ImportErrorBody]):
    status_code = 500
    body_model = ImportErrorBody


__all__ = [name for name in globals() if not name.startswith("_")]
