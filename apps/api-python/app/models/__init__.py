"""SQLAlchemy model package; importing it registers the complete fresh schema."""

from __future__ import annotations

from app.models.auth import (
    PasswordResetToken,
    ReaderBookmark,
    Session,
    User,
    UserLibraryAccess,
    UserPreference,
)
from app.models.import_pipeline import (
    DownloadTask,
    KindleSendTask,
    Source,
    SourceSearchRecord,
    TransferFile,
    TransferImportLink,
    WifiSession,
)
from app.models.library import (
    BookDetailPreference,
    ExternalMetadataCache,
    Library,
    LibraryBookFacet,
    LibraryFacet,
    LibraryOperation,
    LibraryReadableResourceFacet,
    ReadableResourceNavigationUnit,
    ReaderProgressMutation,
    ReaderResourceProgress,
)
from app.models.mobile_login import (
    FnosBinding,
    FnosProofUse,
    LoginApplication,
    LoginInvitation,
)
from app.models.organize import (
    MetadataLookupTask,
    MetadataOpfQueueState,
    MetadataProviderExecution,
    MetadataSuggestion,
    MetadataWritebackOperation,
    MetadataWritebackPreparation,
    MetadataWritebackTarget,
    OrganizeJob,
    OrganizePolicy,
    OrganizeRun,
)
from app.models.settings import (
    QueueRuntimeState,
    ReaderBookPreference,
    ReaderPreference,
    ReaderProgressCursor,
    SystemHealthRun,
    SystemSetting,
)
from app.models.shelf import Shelf, ShelfBook
from app.modules.automation.infrastructure.models import (
    AutomationGrantRow,
    AutomationReceiptRow,
)
from app.modules.automation.infrastructure.upload_schema import AutomationUploadRow
from app.modules.imports.infrastructure.readable_resource_import_schema import (
    LibraryImportScanGap,
    LibraryImportTask,
)
from app.modules.library.infrastructure.book_search_schema import book_search_index
from app.modules.library.infrastructure.custom_field_schema import (
    LibraryBookFieldValue,
    LibraryCustomField,
)
from app.modules.library.infrastructure.file_delete_schema import FileDeletePlanRow
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveOperation,
    LibraryFileMovePlan,
    LibraryFileMoveTarget,
)
from app.modules.library.infrastructure.mobile_catalog_schema import MobileCatalogChange
from app.modules.library.infrastructure.readable_resource_schema import (
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibraryResourceAssetMetadata,
    LibraryResourceAssetNavigation,
    LibrarySourceNode,
    LibrarySourceNodeInterpretation,
    LibrarySourceNodeMetadata,
)
from app.modules.metadata.infrastructure.standard_writeback_schema import (
    MetadataStandardWriteOperation,
    MetadataStandardWritePlan,
    MetadataStandardWriteTarget,
)
from app.modules.reader.infrastructure.persistence.models import (
    ReaderAnnotationV5,
    ReaderBookmarkV5,
    ReaderPreferenceFileV6,
    ReaderProgressMutationV5,
    ReaderResourceProgressV5,
    ReaderResourceReadingStatusV5,
)
from app.modules.shelf.infrastructure.models import ShelfCollectionMembership

__all__ = [
    "AutomationGrantRow",
    "AutomationReceiptRow",
    "AutomationUploadRow",
    "BookDetailPreference",
    "DownloadTask",
    "ExternalMetadataCache",
    "FileDeletePlanRow",
    "FnosBinding",
    "FnosProofUse",
    "KindleSendTask",
    "Library",
    "LibraryBook",
    "LibraryBookFacet",
    "LibraryBookFieldValue",
    "LibraryBookMetadata",
    "LibraryCustomField",
    "LibraryFacet",
    "LibraryFileMoveOperation",
    "LibraryFileMovePlan",
    "LibraryFileMoveTarget",
    "LibraryImportScanGap",
    "LibraryImportTask",
    "LibraryOperation",
    "LibraryReadableResource",
    "LibraryReadableResourceFacet",
    "LibraryReadableResourceMetadata",
    "LibraryResourceAsset",
    "LibraryResourceAssetMetadata",
    "LibraryResourceAssetNavigation",
    "LibrarySourceNode",
    "LibrarySourceNodeInterpretation",
    "LibrarySourceNodeMetadata",
    "LoginApplication",
    "LoginInvitation",
    "MetadataLookupTask",
    "MetadataOpfQueueState",
    "MetadataProviderExecution",
    "MetadataStandardWriteOperation",
    "MetadataStandardWritePlan",
    "MetadataStandardWriteTarget",
    "MetadataSuggestion",
    "MetadataWritebackOperation",
    "MetadataWritebackPreparation",
    "MetadataWritebackTarget",
    "MobileCatalogChange",
    "OrganizeJob",
    "OrganizePolicy",
    "OrganizeRun",
    "PasswordResetToken",
    "QueueRuntimeState",
    "ReadableResourceNavigationUnit",
    "ReaderAnnotationV5",
    "ReaderBookPreference",
    "ReaderBookmark",
    "ReaderBookmarkV5",
    "ReaderPreference",
    "ReaderPreferenceFileV6",
    "ReaderProgressCursor",
    "ReaderProgressMutation",
    "ReaderProgressMutationV5",
    "ReaderResourceProgress",
    "ReaderResourceProgressV5",
    "ReaderResourceReadingStatusV5",
    "Session",
    "Shelf",
    "ShelfBook",
    "ShelfCollectionMembership",
    "Source",
    "SourceSearchRecord",
    "SystemHealthRun",
    "SystemSetting",
    "TransferFile",
    "TransferImportLink",
    "User",
    "UserLibraryAccess",
    "UserPreference",
    "WifiSession",
    "book_search_index",
]
