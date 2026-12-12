"""Library-owned ports and DTOs for SourceNode / Book / ReadableResource persistence."""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Protocol

from app.contracts.local_metadata import (
    DEFAULT_LOCAL_METADATA_PRIORITY,
    LocalMetadataSource,
)
from app.contracts.local_metadata_snapshot import LocalMetadataObservation
from app.contracts.publication_metadata import PublicationMetadata
from app.modules.library.domain.organization_modes import TargetLibraryOrganizationMode
from app.modules.library.domain.readable_resource_states import (
    AssetImportState,
    AssetRole,
    ResourceEnablementState,
    ResourceImportState,
)
from app.modules.library.domain.source_nodes import (
    SourceNodePhysicalKind,
    SourceNodeRelativePath,
)


@dataclass(frozen=True, slots=True)
class AdapterIdentity:
    """Neutral adapter identity for library persistence (no imports.domain coupling)."""

    adapter_id: str
    adapter_version: str
    format_label: str


@dataclass(frozen=True, slots=True)
class ResourceNavigationUnitInput:
    """Parser-owned navigation data materialized for one Resource asset."""

    unit_type: str
    title: str
    href: str
    media_type: str | None
    sort_order: int
    size: int | None = None
    width: int | None = None
    height: int | None = None
    start_ms: int | None = None
    end_ms: int | None = None
    duration_ms: int | None = None


@dataclass(frozen=True, slots=True)
class ResourceAssetMetadataInput:
    """Validated metadata persisted beside one imported source asset."""

    title: str | None = None
    mime_type: str | None = None
    duration_ms: int | None = None
    codec: str | None = None
    bitrate: int | None = None
    sample_rate: int | None = None
    channels: int | None = None
    disc_number: int | None = None
    track_number: int | None = None


@dataclass(frozen=True, slots=True)
class LibrarySourceTreeConfig:
    library_id: str
    root_path: Path
    organization_mode: TargetLibraryOrganizationMode
    ignore_hidden: bool
    ignore_patterns: str | None
    global_ignore_patterns: str
    probe_sample_limit: int
    probe_max_entries: int
    probe_max_depth: int
    probe_time_budget_ms: int
    allow_empty_library_cleanup: bool = False
    metadata_priority: tuple[LocalMetadataSource, ...] = DEFAULT_LOCAL_METADATA_PRIORITY
    filename_template: str | None = None


@dataclass(frozen=True, slots=True)
class ObservedSourceEntry:
    relative_path: SourceNodeRelativePath
    physical_kind: SourceNodePhysicalKind
    observed_size_bytes: int | None
    observed_mtime_ns: int
    observed_at: datetime


@dataclass(frozen=True, slots=True)
class SourceNodeRecord:
    id: str
    library_id: str
    parent_id: str | None
    relative_path: str
    path_key: str
    name: str
    physical_kind: SourceNodePhysicalKind
    observed_size_bytes: int | None
    observed_mtime_ns: int
    observed_at: datetime


@dataclass(frozen=True, slots=True)
class InterpretationRecord:
    source_node_id: str
    result: str
    source: str
    adapter_id: str | None
    adapter_version: str | None
    reason_code: str | None


@dataclass(frozen=True, slots=True)
class ReadableResourceRecord:
    id: str
    library_id: str
    book_id: str
    source_node_id: str
    adapter_id: str
    adapter_version: str
    format: str
    enablement_state: ResourceEnablementState
    import_state: ResourceImportState
    scan_context_version: str | None = None


@dataclass(frozen=True, slots=True)
class ResourceImportVersion:
    adapter_version: str
    observed_size_bytes: int | None
    observed_mtime_ns: int
    filename_template: str | None


@dataclass(frozen=True, slots=True)
class ResourceImportInputs:
    id: str
    library_id: str
    book_id: str
    source_node_id: str
    adapter_id: str
    format: str
    node_id: str
    physical_kind: SourceNodePhysicalKind
    relative_path: str
    resource_relative_path: str
    root_path: Path
    version: ResourceImportVersion
    metadata_priority: tuple[LocalMetadataSource, ...] = DEFAULT_LOCAL_METADATA_PRIORITY


@dataclass(frozen=True, slots=True)
class DirectoryImportMember:
    node: SourceNodeRecord
    processed_version: str | None
    ready: bool


@dataclass(frozen=True, slots=True)
class DirectoryMemberPage:
    members: tuple[DirectoryImportMember, ...]
    last_visited_id: str | None
    full: bool


@dataclass(frozen=True, slots=True)
class DirectoryCoverCandidate:
    node: SourceNodeRecord
    asset_id: str


@dataclass(frozen=True, slots=True)
class DirectoryAssetResult:
    node: SourceNodeRecord
    processed_version: str | None
    title: str | None
    mime_type: str | None
    error: str | None
    metadata: ResourceAssetMetadataInput | None = None
    units: tuple[ResourceNavigationUnitInput, ...] = ()
    observations: tuple[LocalMetadataObservation, ...] = ()


@dataclass(frozen=True, slots=True)
class ResourceCoverState:
    path: str | None
    protected: bool


class LibraryConfigPort(Protocol):
    def get_library(self, library_id: str) -> LibrarySourceTreeConfig: ...

    def source_node_count(self, library_id: str) -> int: ...

    def update_organization_mode(
        self,
        library_id: str,
        mode: TargetLibraryOrganizationMode,
    ) -> None: ...

    def update_root_path(self, library_id: str, root_path: Path) -> None: ...

    def root_path_conflicts(
        self, root_path: Path, *, exclude_library_id: str
    ) -> bool: ...


class SourceNodeRepositoryPort(Protocol):
    def reconcile_batch(
        self,
        *,
        library_id: str,
        parent_id: str | None,
        entries: tuple[ObservedSourceEntry, ...],
        scan_seen_generation: str | None = None,
    ) -> tuple[tuple[SourceNodeRecord, bool, bool], ...]: ...

    def mark_covered_batch(
        self, node_ids: tuple[str, ...], *, recognized_at: datetime
    ) -> None: ...

    def get_by_path_key(
        self, library_id: str, path_key: str
    ) -> SourceNodeRecord | None: ...

    def get(self, source_node_id: str) -> SourceNodeRecord | None: ...

    def list_direct_children(
        self, *, library_id: str, parent_id: str | None
    ) -> tuple[SourceNodeRecord, ...]: ...

    def page_unseen_direct_children(
        self,
        *,
        library_id: str,
        parent_id: str | None,
        scan_seen_generation: str,
        after_path_key: str | None,
        limit: int,
    ) -> tuple[SourceNodeRecord, ...]: ...

    def insert_if_absent(
        self,
        *,
        library_id: str,
        parent_id: str | None,
        entry: ObservedSourceEntry,
    ) -> tuple[SourceNodeRecord, bool]: ...

    def refresh_observation(
        self,
        *,
        source_node_id: str,
        entry: ObservedSourceEntry,
    ) -> tuple[SourceNodeRecord, bool]:
        """Refresh observed facts and report a size/mtime version change."""

    def list_subtree_ids(self, source_node_id: str) -> tuple[str, ...]: ...

    def delete_subtree(self, source_node_id: str) -> None: ...

    def get_interpretation(
        self, source_node_id: str
    ) -> InterpretationRecord | None: ...

    def upsert_interpretation(
        self,
        *,
        source_node_id: str,
        result: str,
        source: str,
        adapter_id: str | None,
        adapter_version: str | None,
        reason_code: str | None,
        sample_relative_paths: str | None,
        sample_count: int | None,
        max_entries_visited: int | None,
        max_depth: int | None,
        time_budget_ms: int | None,
        termination_reason: str | None,
        recognized_at: datetime | None,
    ) -> None: ...


class BookResourceRepositoryPort(Protocol):
    def current_resource_template(
        self, resource_id: str, template: str | None
    ) -> bool: ...

    def refresh_scan_context(self, resource_id: str, version: str) -> bool: ...

    def page_directory_members(
        self, resource_id: str, *, after_id: str | None, limit: int
    ) -> DirectoryMemberPage: ...

    def directory_failure_summary(self, resource_id: str) -> str | None: ...

    def page_ready_directory_cover_candidates(
        self, resource_id: str, *, after_asset_id: str | None, limit: int,
    ) -> tuple[DirectoryCoverCandidate, ...]: ...

    def save_directory_assets(
        self,
        *,
        library_id: str,
        resource_id: str,
        results: tuple[DirectoryAssetResult, ...],
    ) -> None: ...

    def resource_cover_state(self, resource_id: str) -> ResourceCoverState: ...

    def single_file_fallback_cover(self, resource_id: str) -> str | None: ...

    def resource_local_observations(
        self, resource_id: str
    ) -> tuple[LocalMetadataObservation, ...]: ...

    def ensure_book(
        self,
        *,
        library_id: str,
        source_node_id: str,
        title: str,
    ) -> str: ...

    def get_book_id_for_source_node(self, source_node_id: str) -> str | None: ...

    def get_resource_by_source_node(
        self, source_node_id: str
    ) -> ReadableResourceRecord | None: ...

    def get_resource(self, resource_id: str) -> ReadableResourceRecord | None: ...

    def resource_import_inputs(
        self, *, resource_id: str, source_node_id: str
    ) -> ResourceImportInputs | None: ...

    def regular_file_import_version(
        self, inputs: ResourceImportInputs
    ) -> ResourceImportVersion | None: ...

    def page_book_resources(
        self, *, book_id: str, after_id: str | None, limit: int
    ) -> tuple[ReadableResourceRecord, ...]: ...

    def resource_matches_owner(
        self,
        *,
        resource_id: str,
        book_id: str,
        library_id: str,
        source_node_id: str,
    ) -> bool: ...

    def create_pending_resource(
        self,
        *,
        library_id: str,
        book_id: str,
        source_node_id: str,
        adapter: AdapterIdentity,
    ) -> ReadableResourceRecord: ...

    def refresh_resource_adapter(
        self,
        *,
        resource_id: str,
        adapter: AdapterIdentity,
    ) -> ReadableResourceRecord: ...

    def delete_resource(self, resource_id: str) -> None:
        """Delete one obsolete Resource while preserving its SourceNode and Book."""

    def invalidate_asset_for_reimport(
        self,
        *,
        resource_id: str,
        source_node_id: str,
    ) -> bool:
        """Invalidate one existing asset and remove its stale navigation units."""

    def set_enablement(
        self,
        resource_id: str,
        state: ResourceEnablementState,
    ) -> None: ...

    def mark_resource_ready(
        self,
        *,
        resource_id: str,
        title: str | None = None,
    ) -> None: ...

    def set_resource_page_count(
        self, resource_id: str, page_count: int | None
    ) -> None: ...

    def should_extract_first_page_cover(
        self, *, resource_id: str, source_node_id: str
    ) -> bool:
        """Whether this source is the first registered page and cover is unprotected."""

    def save_asset_local_metadata(
        self,
        *,
        resource_id: str,
        asset_id: str,
        observations: tuple[LocalMetadataObservation, ...],
        cover_path: str | None,
    ) -> None:
        """Persist one asset's observations; do not merge resource metadata."""

    def refresh_resource_local_metadata(self, resource_id: str, priority: tuple[LocalMetadataSource, ...]) -> None: ...

    def apply_local_metadata(
        self,
        *,
        resource_id: str,
        metadata: PublicationMetadata,
        cover_path: str | None = None,
        filename_only: bool = False,
    ) -> None: ...

    def clear_local_cover(self, *, resource_id: str, expected_path: str) -> None: ...

    def mark_resource_failed(self, resource_id: str) -> None: ...

    def upsert_asset(
        self,
        *,
        library_id: str,
        resource_id: str,
        source_node_id: str,
        role: AssetRole,
        import_state: AssetImportState,
        sequence_index: int | None,
        sort_key: str | None,
        failure_reason: str | None,
        metadata: ResourceAssetMetadataInput | None = None,
        processed_source_version: str | None = None,
    ) -> str: ...

    def asset_has_processed_version(
        self,
        *,
        resource_id: str,
        source_node_id: str,
        version: str,
    ) -> bool: ...

    def asset_was_imported(self, *, resource_id: str, source_node_id: str) -> bool:
        """Whether this source has a successful import, including invalidated assets."""
        ...

    def count_ready_assets(self, resource_id: str) -> int: ...

    def refresh_audio_resource_aggregates(self, resource_id: str) -> None: ...

    def replace_navigation_units(
        self,
        *,
        resource_id: str,
        asset_id: str,
        units: Sequence[ResourceNavigationUnitInput],
    ) -> None: ...

    def find_outermost_directory_resource(
        self,
        library_id: str,
        relative_path: str,
    ) -> ReadableResourceRecord | None: ...

    def delete_library_overlay_rows(self, library_id: str) -> None: ...

    def delete_assets_for_source_nodes(
        self, source_node_ids: Sequence[str]
    ) -> tuple[str, ...]: ...

    def reevaluate_ready_after_asset_loss(
        self, resource_ids: Sequence[str]
    ) -> None: ...
