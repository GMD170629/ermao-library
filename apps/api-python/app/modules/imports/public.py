"""Stable public surface of the readable-resource import capability."""

from app.modules.imports.application.audio_types import SUPPORTED_AUDIO_EXTS
from app.modules.imports.application.errors import ImportFileTooLargeError
from app.modules.imports.application.file_types import is_supported_import_filename
from app.modules.imports.application.identity_policy import (
    UNKNOWN_AUTHOR,
    normalize_identity_part,
)
from app.modules.imports.application.import_file_size import validate_import_file_size
from app.modules.imports.application.library_paths import (
    InvalidTargetDirectory,
    LibraryPathError,
    is_inside_path,
    library_directory_tree_node,
    target_directory_from_path,
)
from app.modules.imports.application.readable_resource.continue_import import (
    ContinueImport,
    ContinueImportResult,
    ContinueLibraryImport,
    ContinueSourceImport,
)
from app.modules.imports.application.readable_resource.process_import_task import (
    ProcessReadableResourceImportTask,
)
from app.modules.imports.application.readable_resource.request_library_scan import (
    LibraryScanTrigger,
    RequestLibraryScan,
    RequestLibraryScanCommand,
    RequestLibraryScanResult,
)
from app.modules.imports.application.readable_resource.scan_source_tree import (
    ScanLibrarySourceTree,
)
from app.modules.imports.application.release_titles import (
    ParsedReleaseTitle,
    parse_release_title,
)
from app.modules.imports.application.save_uploaded_files import (
    SavedUploadFile,
    SaveUploadedFiles,
    SaveUploadedFilesCommand,
    UploadFileTooLargeError,
    UploadPublicationError,
    UploadSource,
    safe_upload_filename,
)
from app.modules.imports.domain.library_scan_schedule import LibraryScanSettings
from app.modules.imports.domain.scan_policy import (
    MissingEntryPolicy,
    ScanScope,
    merge_scan_scopes,
)

__all__ = [
    "SUPPORTED_AUDIO_EXTS",
    "UNKNOWN_AUTHOR",
    "ContinueImport",
    "ContinueImportResult",
    "ContinueLibraryImport",
    "ContinueSourceImport",
    "ImportFileTooLargeError",
    "InvalidTargetDirectory",
    "LibraryPathError",
    "LibraryScanSettings",
    "LibraryScanTrigger",
    "MissingEntryPolicy",
    "ParsedReleaseTitle",
    "ProcessReadableResourceImportTask",
    "RequestLibraryScan",
    "RequestLibraryScanCommand",
    "RequestLibraryScanResult",
    "SaveUploadedFiles",
    "SaveUploadedFilesCommand",
    "SavedUploadFile",
    "ScanLibrarySourceTree",
    "ScanScope",
    "UploadFileTooLargeError",
    "UploadPublicationError",
    "UploadSource",
    "is_inside_path",
    "is_supported_import_filename",
    "library_directory_tree_node",
    "merge_scan_scopes",
    "normalize_identity_part",
    "parse_release_title",
    "safe_upload_filename",
    "target_directory_from_path",
    "validate_import_file_size",
]
