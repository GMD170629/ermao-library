"""Composition root for Library application ports."""

from __future__ import annotations

import logging
from typing import Any
from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.bootstrap.media import (
    build_cover_url_resolver,
    resource_page_index_query,
    resource_preview_render_coordinator,
)
from app.bootstrap.reader import reader_v5_library_queries
from app.core.authorization import AuthorizationContext
from app.core.config import Settings
from app.core.failure_diagnostics import RuntimeFailureDiagnostics
from app.core.time import now_timestamp_ms
from app.db.session import release_read_transaction
from app.models import MetadataLookupTask
from app.models.auth import User
from app.models.common import db_timestamp
from app.modules.library.application.admin_analytics import AdminAnalytics
from app.modules.library.application.admin_catalog import AdminCatalog
from app.modules.library.application.admin_folders import AdminFolders
from app.modules.library.application.admin_health import AdminHealth
from app.modules.library.application.admin_maintenance import AdminMaintenance
from app.modules.library.application.admin_metadata import AdminFields, AdminPublishers
from app.modules.library.application.admin_overview import AdminOverview
from app.modules.library.application.asset_commands import DeleteResourceAsset
from app.modules.library.application.book_commands import UpdateBook
from app.modules.library.application.book_contents import BrowseBookContents
from app.modules.library.application.book_list import BookListQuery, BookListResult
from app.modules.library.application.bookshelf import ListBookshelfItems
from app.modules.library.application.bulk_operations import (
    ExecuteBulkFindReplace,
    ExecuteBulkMetadata,
    ExecuteBulkReadingStatus,
    ExecuteBulkShelfMembership,
    PreviewBulkFindReplace,
)
from app.modules.library.application.dashboard import DashboardQueries
from app.modules.library.application.facet_sync import (
    prepare_book_facet,
)
from app.modules.library.application.file_move_plans import PrepareFileMovePlan
from app.modules.library.application.filter_options import (
    GetLibraryFilterSchema,
    ListLibraryNavigationSources,
    SearchLibraryFilterOptions,
)
from app.modules.library.application.groupings import ListLibraryGroupings
from app.modules.library.application.management_commands import (
    DeleteLibraryFacet,
    MergeLibraryFacets,
    RenameLibraryFacet,
    UndoLibraryOperation,
)
from app.modules.library.application.queries import (
    GetSmartShelfBookIds,
    GetSmartShelfBookPage,
    ListShelfBooks,
    SmartShelfCriteria,
)
from app.modules.library.application.recognized_metadata import (
    ApplyRecognizedCover,
    ApplyRecognizedMetadata,
)
from app.modules.library.application.resource_details import (
    ListResourceDetails,
    ResourceNavigationEnsurer,
)
from app.modules.library.application.source_node_commands import (
    UpdateSourceNodeMetadata,
    UpdateSourceNodePresentation,
)
from app.modules.library.application.source_node_metadata_recognition import (
    RecognizeSourceNodeMetadata,
)
from app.modules.library.infrastructure import book_list as library_book_list
from app.modules.library.infrastructure import books as library_books
from app.modules.library.infrastructure import dashboard as library_dashboard
from app.modules.library.infrastructure import facet_queries as library_facet_queries
from app.modules.library.infrastructure import legacy_views as library_legacy_views
from app.modules.library.infrastructure import operations as library_operation_store
from app.modules.library.infrastructure import projections as library_projections
from app.modules.library.infrastructure import (
    request_mutations as library_request_mutations,
)
from app.modules.library.infrastructure import storage as library_storage
from app.modules.library.infrastructure.admin_analytics import SqlAlchemyAdminAnalytics
from app.modules.library.infrastructure.admin_catalog import SqlAlchemyAdminCatalog
from app.modules.library.infrastructure.admin_folders import SqlAlchemyAdminFolders
from app.modules.library.infrastructure.admin_health import SqlAlchemyAdminHealth
from app.modules.library.infrastructure.admin_maintenance import SqlAlchemyMaintenance
from app.modules.library.infrastructure.admin_overview import (
    SqlAlchemyAdminOverview,
    disk_space,
)
from app.modules.library.infrastructure.admin_publishers import (
    SqlAlchemyAdminPublishers,
)
from app.modules.library.infrastructure.asset_commands import (
    SqlAlchemyResourceAssetMutation,
)
from app.modules.library.infrastructure.book_commands import SqlAlchemyBookMutation
from app.modules.library.infrastructure.book_contents import (
    SqlAlchemyBookContentsQueries,
)
from app.modules.library.infrastructure.book_covers import SqlAlchemyBookCoverQueries
from app.modules.library.infrastructure.bookshelf import SqlAlchemyBookshelfItemQueries
from app.modules.library.infrastructure.bulk_operations import (
    SqlAlchemyBulkBookOperations,
)
from app.modules.library.infrastructure.catalog import SqlAlchemyCatalogQueries
from app.modules.library.infrastructure.cover_publication import RemoteCoverPublication
from app.modules.library.infrastructure.custom_fields import SqlAlchemyCustomFields
from app.modules.library.infrastructure.facet_management import (
    SqlAlchemyLibraryFacetManagement,
)
from app.modules.library.infrastructure.facet_sync import (
    PreparedBookFacetWrite,
    execute_book_facet_write,
    load_book_facet_projections,
    prepare_book_facet_write,
)
from app.modules.library.infrastructure.file_health import inspect_file
from app.modules.library.infrastructure.file_move_operations import (
    SqlAlchemyFileMoveOperations,
)
from app.modules.library.infrastructure.filter_options import (
    SqlAlchemyLibraryFilterQueries,
)
from app.modules.library.infrastructure.groupings import (
    SqlAlchemyLibraryGroupingQueries,
)
from app.modules.library.infrastructure.legacy_views import (
    bookshelf_book_list_view,
    bookshelf_item_view,
    bookshelf_item_views,
    management_book_list_view,
    preferred_book_cover_path,
)
from app.modules.library.infrastructure.mobile_catalog import (
    MobileCatalogQuery,
)
from app.modules.library.infrastructure.mobile_catalog import (
    shelf_revision as mobile_shelf_revision,
)
from app.modules.library.infrastructure.move_inventory import AnchoredMoveInspection
from app.modules.library.infrastructure.move_topology import SqlAlchemyMoveTopology
from app.modules.library.infrastructure.operation_management import (
    SqlAlchemyLibraryOperationManagement,
)
from app.modules.library.infrastructure.queries import SqlAlchemyLibraryQueries
from app.modules.library.infrastructure.recognized_metadata import (
    FilesystemRecognizedCoverPublication,
    SafeRemoteCoverDownloader,
    SqlAlchemyRecognizedMetadata,
)
from app.modules.library.infrastructure.resource_commands import (
    SqlAlchemyResourceMetadata,
)
from app.modules.library.infrastructure.resource_details import (
    SqlAlchemyResourceDetailQueries,
)
from app.modules.library.infrastructure.source_node_commands import (
    SqlAlchemySourceNodeMetadata,
)
from app.modules.library.infrastructure.source_node_cover import (
    FilesystemSourceNodeCoverPublication,
)
from app.modules.metadata.infrastructure.source_node_recognition import (
    ProviderSourceNodeMetadataRecognition,
)
from app.modules.shelf.infrastructure.memberships import SqlAlchemyShelfBookMembership


def bookshelf_items(db: Session) -> ListBookshelfItems:
    return ListBookshelfItems(
        SqlAlchemyBookshelfItemQueries(db, reader_queries=reader_v5_library_queries(db))
    )


def library_catalog(db: Session) -> SqlAlchemyCatalogQueries:
    return SqlAlchemyCatalogQueries(db)


def effective_book_cover_paths(
    db: Session, book_ids: tuple[str, ...]
) -> dict[str, str]:
    return dict(SqlAlchemyBookCoverQueries(db).preferred_paths(book_ids))


def bulk_metadata(db: Session) -> ExecuteBulkMetadata:
    return ExecuteBulkMetadata(
        SqlAlchemyBulkBookOperations(db, reader_queries=reader_v5_library_queries(db)),
        db,
    )


def bulk_find_replace_preview(db: Session) -> PreviewBulkFindReplace:
    return PreviewBulkFindReplace(
        SqlAlchemyBulkBookOperations(db, reader_queries=reader_v5_library_queries(db))
    )


def bulk_find_replace(db: Session) -> ExecuteBulkFindReplace:
    return ExecuteBulkFindReplace(
        SqlAlchemyBulkBookOperations(db, reader_queries=reader_v5_library_queries(db)),
        db,
    )


def bulk_shelf_membership(db: Session) -> ExecuteBulkShelfMembership:
    return ExecuteBulkShelfMembership(
        SqlAlchemyBulkBookOperations(db, reader_queries=reader_v5_library_queries(db)),
        db,
        SqlAlchemyShelfBookMembership(db),
    )


def bulk_reading_status(db: Session) -> ExecuteBulkReadingStatus:
    return ExecuteBulkReadingStatus(
        SqlAlchemyBulkBookOperations(db, reader_queries=reader_v5_library_queries(db)),
        db,
    )


def merge_library_facets(db: Session) -> MergeLibraryFacets:
    return MergeLibraryFacets(SqlAlchemyLibraryFacetManagement(db), db)


def rename_library_facet(db: Session) -> RenameLibraryFacet:
    return RenameLibraryFacet(SqlAlchemyLibraryFacetManagement(db), db)


def delete_library_facet(db: Session) -> DeleteLibraryFacet:
    return DeleteLibraryFacet(SqlAlchemyLibraryFacetManagement(db), db)


def undo_library_operation(db: Session) -> UndoLibraryOperation:
    return UndoLibraryOperation(SqlAlchemyLibraryOperationManagement(db), db)


def mobile_catalog_query(
    db: Session, context: AuthorizationContext, settings: Settings, identity: str
) -> MobileCatalogQuery:
    return MobileCatalogQuery(
        db=db,
        context=context,
        reader=reader_v5_library_queries(db),
        cover_url=build_cover_url_resolver(settings),
        server_identity=identity,
    )


def mobile_shelf_queries(db: Session) -> SqlAlchemyLibraryQueries:
    return SqlAlchemyLibraryQueries(db, reader_queries=reader_v5_library_queries(db))


def shelf_books(db: Session) -> ListShelfBooks:
    return ListShelfBooks(mobile_shelf_queries(db))


def smart_shelf_book_ids(
    db: Session,
    rules: object,
    *,
    user_id: str | None = None,
) -> list[str]:
    return GetSmartShelfBookIds(
        SqlAlchemyLibraryQueries(db, reader_queries=reader_v5_library_queries(db))
    ).execute(SmartShelfCriteria.from_external(rules), user_id=user_id)


def smart_shelf_book_page(
    db: Session,
    rules: object,
    *,
    user_id: str | None = None,
    page: int,
    page_size: int,
) -> tuple[list[str], int]:
    return GetSmartShelfBookPage(
        SqlAlchemyLibraryQueries(db, reader_queries=reader_v5_library_queries(db))
    ).execute(
        SmartShelfCriteria.from_external(rules),
        user_id=user_id,
        page=page,
        page_size=page_size,
    )


def library_filter_schema(db: Session) -> GetLibraryFilterSchema:
    return GetLibraryFilterSchema(SqlAlchemyLibraryFilterQueries(db))


def library_navigation_sources(db: Session) -> ListLibraryNavigationSources:
    return ListLibraryNavigationSources(SqlAlchemyLibraryFilterQueries(db))


def library_filter_options(db: Session) -> SearchLibraryFilterOptions:
    return SearchLibraryFilterOptions(SqlAlchemyLibraryFilterQueries(db))


def library_groupings(db: Session) -> ListLibraryGroupings:
    return ListLibraryGroupings(SqlAlchemyLibraryGroupingQueries(db))


def admin_maintenance(db: Session, context: AuthorizationContext) -> AdminMaintenance:
    return AdminMaintenance(SqlAlchemyMaintenance(db, context), db, db_timestamp)


def admin_analytics(db: Session, context: AuthorizationContext) -> AdminAnalytics:
    return AdminAnalytics(
        SqlAlchemyAdminAnalytics(db, context, reader_v5_library_queries(db)),
        db_timestamp,
    )


def admin_catalog(db: Session, context: AuthorizationContext) -> AdminCatalog:
    return AdminCatalog(SqlAlchemyAdminCatalog(db, context))


def file_move_planner(db: Session) -> PrepareFileMovePlan:
    return PrepareFileMovePlan(
        SqlAlchemyMoveTopology(db),
        AnchoredMoveInspection(),
        now_timestamp_ms,
        lambda: uuid4().hex,
        db.rollback,
    )


def admin_folders(db: Session, context: AuthorizationContext) -> AdminFolders:
    return AdminFolders(
        SqlAlchemyAdminFolders(db, context),
        SqlAlchemyFileMoveOperations(db),
        db,
        now_timestamp_ms,
    )


def admin_health(db: Session, context: AuthorizationContext) -> AdminHealth:
    return AdminHealth(
        SqlAlchemyAdminHealth(db, context),
        inspect_file,
        lambda: release_read_transaction(db),
    )


def admin_fields(db: Session, context: AuthorizationContext) -> AdminFields:
    return AdminFields(SqlAlchemyCustomFields(db, context), db)


def admin_publishers(db: Session, context: AuthorizationContext) -> AdminPublishers:
    return AdminPublishers(SqlAlchemyAdminPublishers(db, context), db)


def admin_overview(db: Session, context: AuthorizationContext) -> AdminOverview:
    return AdminOverview(
        SqlAlchemyAdminOverview(db, context),
        disk_space,
        db_timestamp,
        lambda: release_read_transaction(db),
    )


def dashboard_queries(db: Session) -> DashboardQueries:
    reader_queries = reader_v5_library_queries(db)
    return DashboardQueries(
        activity=library_dashboard.SqlAlchemyDashboardActivityQueries(
            db, reader_queries=reader_queries
        ),
        bookshelf=SqlAlchemyBookshelfItemQueries(db, reader_queries=reader_queries),
    )


def library_cover_publication(settings: Settings) -> RemoteCoverPublication:
    return RemoteCoverPublication(settings.resolved_storage_root)


def get_book(db: Session, book_id: str) -> dict[str, object] | None:
    return library_books.get_book(db, book_id)


def book_view(
    db: Session, book: dict[str, Any], user_id: str | None = None, *, settings: Settings
) -> dict[str, Any]:
    return library_legacy_views.book_view(
        db,
        book,
        user_id,
        reader_queries=reader_v5_library_queries(db),
        cover_url_resolver=build_cover_url_resolver(settings),
    )


def resource_view(
    db: Session, resource_id: str, user_id: str | None = None, *, settings: Settings
) -> dict[str, Any] | None:
    return library_legacy_views.resource_view(
        db,
        resource_id,
        user_id,
        reader_queries=reader_v5_library_queries(db),
        cover_url_resolver=build_cover_url_resolver(settings),
    )


def list_resource_views(
    db: Session,
    book_id: str,
    user_id: str | None,
    *,
    page: int,
    page_size: int,
    settings: Settings,
) -> tuple[list[dict[str, Any]], int, int, int]:
    return library_legacy_views.list_resource_views(
        db,
        book_id,
        user_id,
        page=page,
        page_size=page_size,
        reader_queries=reader_v5_library_queries(db),
        cover_url_resolver=build_cover_url_resolver(settings),
    )


def update_book(db: Session) -> UpdateBook:
    return UpdateBook(SqlAlchemyBookMutation(db), db)


def browse_book_contents(db: Session) -> BrowseBookContents:
    return BrowseBookContents(SqlAlchemyBookContentsQueries(db))


def resource_details(
    db: Session,
    *,
    user_id: str,
    navigation: ResourceNavigationEnsurer,
) -> ListResourceDetails:
    return ListResourceDetails(
        SqlAlchemyResourceDetailQueries(
            db,
            user_id,
            reader_queries=reader_v5_library_queries(db),
            page_index=resource_page_index_query(db),
            pdf_render_slot=resource_preview_render_coordinator.pdf_render_slot,
        ),
        navigation,
    )


def update_source_node_metadata(db: Session) -> UpdateSourceNodeMetadata:
    return UpdateSourceNodeMetadata(SqlAlchemySourceNodeMetadata(db), db)


def update_source_node_presentation(
    db: Session, settings: Settings
) -> UpdateSourceNodePresentation:
    return UpdateSourceNodePresentation(
        SqlAlchemySourceNodeMetadata(db),
        FilesystemSourceNodeCoverPublication(settings.resolved_storage_root),
        db,
    )


def recognize_source_node_metadata(db: Session) -> RecognizeSourceNodeMetadata:
    return RecognizeSourceNodeMetadata(ProviderSourceNodeMetadataRecognition(db))


def apply_recognized_metadata(
    db: Session,
    settings: Settings,
) -> ApplyRecognizedMetadata:
    adapter = SqlAlchemyRecognizedMetadata(db)
    covers = ApplyRecognizedCover(
        adapter,
        SafeRemoteCoverDownloader(),
        FilesystemRecognizedCoverPublication(settings.resolved_storage_root),
        db,
    )
    return ApplyRecognizedMetadata(
        adapter,
        db,
        covers,
        RuntimeFailureDiagnostics(
            logging.getLogger(__name__), "library", lambda: Session(db.get_bind())
        ),
    )


def delete_resource_asset(db: Session) -> DeleteResourceAsset:
    return DeleteResourceAsset(SqlAlchemyResourceAssetMutation(db), db)


def resource_metadata(db: Session) -> SqlAlchemyResourceMetadata:
    return SqlAlchemyResourceMetadata(db)


def load_metadata_apply_job_ids(db: Session, book_id: str) -> tuple[str, ...]:
    return tuple(
        str(task.id)
        for task in db.scalars(
            select(MetadataLookupTask)
            .where(MetadataLookupTask.book_id == book_id)
            .order_by(MetadataLookupTask.created_at.desc())
        ).all()
    )


def list_books(db: Session, user: User, query: BookListQuery) -> BookListResult:
    return library_book_list.list_books(
        db,
        user,
        query,
        reader_queries=reader_v5_library_queries(db),
    )


__all__ = [
    "PreparedBookFacetWrite",
    "admin_analytics",
    "admin_catalog",
    "admin_fields",
    "admin_folders",
    "admin_health",
    "admin_maintenance",
    "admin_overview",
    "admin_publishers",
    "apply_recognized_metadata",
    "book_view",
    "bookshelf_book_list_view",
    "bookshelf_item_view",
    "bookshelf_item_views",
    "bookshelf_items",
    "browse_book_contents",
    "bulk_find_replace",
    "bulk_find_replace_preview",
    "bulk_metadata",
    "bulk_reading_status",
    "bulk_shelf_membership",
    "delete_library_facet",
    "delete_resource_asset",
    "effective_book_cover_paths",
    "execute_book_facet_write",
    "file_move_planner",
    "get_book",
    "library_books",
    "library_catalog",
    "library_cover_publication",
    "library_dashboard",
    "library_facet_queries",
    "library_filter_options",
    "library_filter_schema",
    "library_navigation_sources",
    "library_operation_store",
    "library_projections",
    "library_request_mutations",
    "library_storage",
    "list_books",
    "list_resource_views",
    "load_book_facet_projections",
    "load_metadata_apply_job_ids",
    "management_book_list_view",
    "merge_library_facets",
    "mobile_catalog_query",
    "mobile_shelf_queries",
    "mobile_shelf_revision",
    "preferred_book_cover_path",
    "prepare_book_facet",
    "prepare_book_facet_write",
    "recognize_source_node_metadata",
    "rename_library_facet",
    "resource_details",
    "resource_metadata",
    "resource_view",
    "shelf_books",
    "smart_shelf_book_ids",
    "smart_shelf_book_page",
    "update_book",
    "update_source_node_metadata",
    "update_source_node_presentation",
]
