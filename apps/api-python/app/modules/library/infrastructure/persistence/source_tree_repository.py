"""SQLAlchemy persistence for ADR 0018 overlay aggregates."""

from __future__ import annotations

from collections.abc import Callable, Sequence
from dataclasses import asdict, replace
from datetime import datetime
from pathlib import Path
from typing import Any

from sqlalchemy import (
    Row,
    Select,
    and_,
    collate,
    delete,
    func,
    insert,
    or_,
    select,
    update,
)
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.orm import InstrumentedAttribute, Session, load_only

from app.contracts.bibliographic_identity import has_bibliographic_value
from app.contracts.local_metadata import LocalMetadataSource
from app.contracts.local_metadata_snapshot import (
    LocalMetadataObservation,
    decode_observations,
    encode_observations,
    merge_observations,
)
from app.contracts.publication_metadata import PublicationMetadata
from app.contracts.reader_safety_policy_generated import (
    READER_SAFETY_AUDIO_PROFILE,
    READER_SAFETY_COMIC_PROFILE,
)
from app.core.library_lifecycle import library_is_active
from app.core.natural_sort import natural_sort_key
from app.core.publication_date import parse_publication_date
from app.infrastructure.local_metadata_policy import SqlAlchemyLocalMetadataPriority
from app.models.common import import_row_id
from app.models.library import Library, ReadableResourceNavigationUnit
from app.modules.library.application.commands.manage_ports import (
    ManagedBookSourceTarget,
)
from app.modules.library.application.metadata_ownership import protected_fields
from app.modules.library.application.source_browser import (
    SourceLocation,
    SourceNodePage,
)
from app.modules.library.application.source_tree_ports import (
    AdapterIdentity,
    BookResourceRepositoryPort,
    DirectoryAssetResult,
    DirectoryCoverCandidate,
    DirectoryImportMember,
    DirectoryMemberPage,
    InterpretationRecord,
    LibraryConfigPort,
    LibrarySourceTreeConfig,
    ObservedSourceEntry,
    ReadableResourceRecord,
    ResourceAssetMetadataInput,
    ResourceCoverState,
    ResourceImportInputs,
    ResourceImportVersion,
    ResourceNavigationUnitInput,
    SourceNodeRecord,
    SourceNodeRepositoryPort,
)
from app.modules.library.domain.organization_modes import (
    TargetLibraryOrganizationMode,
    parse_target_organization_mode,
)
from app.modules.library.domain.readable_resource_anchors import (
    ReadableResourceAnchorViolationCode,
    ReadableResourceTopologyError,
    audiobook_resource_owns_path,
    is_asset_path_within_resource_scope,
    is_resource_anchor_within_book_scope,
    resource_relative_asset_sort_key,
)
from app.modules.library.domain.readable_resource_states import (
    AssetImportState,
    AssetRole,
    ResourceEnablementState,
    ResourceImportState,
)
from app.modules.library.domain.source_nodes import (
    SourceNodePhysicalKind,
    SourceNodeRelativePath,
    SourceNodeTopologyError,
    SourceNodeTreeNode,
    SourceNodeViolationCode,
    evaluate_path_key_occupancy,
    validate_source_node_direct_parent,
)
from app.modules.library.infrastructure.publication_navigation import (
    SqlAlchemyLibraryNavigationProjection,
)
from app.modules.library.infrastructure.readable_resource_schema import (
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibraryResourceAssetMetadata,
    LibrarySourceNode,
    LibrarySourceNodeInterpretation,
)
from app.modules.metadata.public import LocalMetadataCandidate, resolve_local_metadata


def _organization_mode(value: str) -> TargetLibraryOrganizationMode:
    mode = parse_target_organization_mode(value)
    if not isinstance(mode, TargetLibraryOrganizationMode):
        raise TypeError(f"unsupported library organization mode: {value}")
    return mode


class SqlAlchemyLibraryConfigAdapter(LibraryConfigPort):
    def __init__(
        self,
        session: Session,
        *,
        global_ignore_patterns_loader: Callable[[], str] | None = None,
    ) -> None:
        self._session = session
        self._global_ignore_patterns_loader = global_ignore_patterns_loader

    def get_library(self, library_id: str) -> LibrarySourceTreeConfig:
        library = self._session.get(Library, library_id)
        if library is None or not library_is_active(self._session, library_id):
            raise LookupError(library_id)
        return LibrarySourceTreeConfig(
            library_id=library.id,
            root_path=Path(library.root_path),
            organization_mode=_organization_mode(library.organization_mode),
            ignore_hidden=bool(library.ignore_hidden),
            allow_empty_library_cleanup=bool(library.allow_empty_library_cleanup),
            ignore_patterns=library.ignore_patterns,
            filename_template=library.filename_template,
            global_ignore_patterns=(
                self._global_ignore_patterns_loader()
                if self._global_ignore_patterns_loader is not None
                else ""
            ),
            metadata_priority=SqlAlchemyLocalMetadataPriority(self._session).load(),
            probe_sample_limit=100,
            probe_max_entries=5000,
            probe_max_depth=32,
            probe_time_budget_ms=30_000,
        )

    def source_node_count(self, library_id: str) -> int:
        return int(
            self._session.scalar(
                select(func.count())
                .select_from(LibrarySourceNode)
                .where(LibrarySourceNode.library_id == library_id)
            )
            or 0
        )

    def update_organization_mode(
        self,
        library_id: str,
        mode: TargetLibraryOrganizationMode,
    ) -> None:
        library = self._session.get(Library, library_id)
        if library is None or not library_is_active(self._session, library_id):
            raise LookupError(library_id)
        library.organization_mode = mode.value
        self._session.flush()

    def update_root_path(self, library_id: str, root_path: Path) -> None:
        library = self._session.get(Library, library_id)
        if library is None or not library_is_active(self._session, library_id):
            raise LookupError(library_id)
        library.root_path = str(root_path)
        self._session.flush()

    def root_path_conflicts(self, root_path: Path, *, exclude_library_id: str) -> bool:
        normalized = str(root_path.resolve())
        existing = self._session.scalar(
            select(Library.id).where(
                Library.root_path == normalized,
                Library.id != exclude_library_id,
            )
        )
        return existing is not None


class SqlAlchemySourceNodeRepository(SourceNodeRepositoryPort):
    def __init__(self, session: Session) -> None:
        self._session = session

    def get_by_path_key(
        self, library_id: str, path_key: str
    ) -> SourceNodeRecord | None:
        row = self._session.scalar(
            select(LibrarySourceNode).where(
                LibrarySourceNode.library_id == library_id,
                LibrarySourceNode.path_key == path_key,
            )
        )
        return None if row is None else self._to_record(row)

    def get(self, source_node_id: str) -> SourceNodeRecord | None:
        row = self._session.get(LibrarySourceNode, source_node_id)
        return None if row is None else self._to_record(row)

    @staticmethod
    def _children_query(library_id: str, parent_id: str | None):
        return (
            select(LibrarySourceNode)
            .where(
                LibrarySourceNode.library_id == library_id,
                LibrarySourceNode.parent_id.is_(None)
                if parent_id is None
                else LibrarySourceNode.parent_id == parent_id,
            )
            .order_by(LibrarySourceNode.path_key.asc(), LibrarySourceNode.id.asc())
        )

    def list_direct_children(
        self, *, library_id: str, parent_id: str | None
    ) -> tuple[SourceNodeRecord, ...]:
        rows = self._session.scalars(self._children_query(library_id, parent_id)).all()
        return tuple(self._to_record(row) for row in rows)

    def page_unseen_direct_children(
        self,
        *,
        library_id: str,
        parent_id: str | None,
        scan_seen_generation: str,
        after_path_key: str | None,
        limit: int,
    ) -> tuple[SourceNodeRecord, ...]:
        if not 1 <= limit <= 200:
            raise ValueError("INVALID_NODE_BATCH_SIZE")
        query = self._children_query(library_id, parent_id).where(
            LibrarySourceNode.scan_seen_generation.is_distinct_from(
                scan_seen_generation
            )
        )
        if after_path_key is not None:
            query = query.where(LibrarySourceNode.path_key > after_path_key)
        rows = self._session.scalars(query.limit(limit)).all()
        return tuple(self._to_record(row) for row in rows)

    def page_children(
        self, library_id: str, parent_id: str | None, page: int, page_size: int
    ) -> SourceNodePage:
        query = self._children_query(library_id, parent_id)
        total = int(
            self._session.scalar(
                select(func.count()).select_from(query.order_by(None).subquery())
            )
            or 0
        )
        # Sort the whole folder before paging. Scans keep their path-key cursor.
        ordered = query.order_by(None).order_by(
            (
                LibrarySourceNode.physical_kind
                == SourceNodePhysicalKind.DIRECTORY.value
            ).desc(),
            collate(LibrarySourceNode.name, "ERMAO_NATURAL"),
            LibrarySourceNode.id,
        )
        rows = self._session.scalars(
            ordered.offset((page - 1) * page_size).limit(page_size)
        )
        return SourceNodePage(
            tuple(self._to_record(row) for row in rows), total, page, page_size
        )

    def location(
        self, node_id: str, library_ids: frozenset[str]
    ) -> SourceLocation | None:
        row = self._session.execute(
            select(LibrarySourceNode, Library.root_path)
            .execution_options(populate_existing=True)
            .join(Library, Library.id == LibrarySourceNode.library_id)
            .where(
                LibrarySourceNode.id == node_id,
                LibrarySourceNode.library_id.in_(library_ids),
            )
        ).first()
        return SourceLocation(self._to_record(row[0]), Path(row[1])) if row else None

    def reconcile_batch(
        self,
        *,
        library_id: str,
        parent_id: str | None,
        entries: tuple[ObservedSourceEntry, ...],
        scan_seen_generation: str | None = None,
    ) -> tuple[tuple[SourceNodeRecord, bool, bool], ...]:
        if not entries or len(entries) > 200:
            raise ValueError("INVALID_NODE_BATCH_SIZE")
        parent = self.get(parent_id) if parent_id is not None else None
        parent_tree = (
            None
            if parent is None
            else SourceNodeTreeNode(
                library_id=parent.library_id,
                relative_path=SourceNodeRelativePath(parent.relative_path),
                physical_kind=parent.physical_kind,
            )
        )
        if parent_id is not None and parent is None:
            raise LookupError(parent_id)
        existing = {
            row.path_key: row
            for row in self._session.scalars(
                select(LibrarySourceNode).where(
                    LibrarySourceNode.library_id == library_id,
                    LibrarySourceNode.path_key.in_(
                        [e.relative_path.path_key for e in entries]
                    ),
                )
            )
        }
        additions = []
        changes: list[dict[str, str | int | datetime | None]] = []
        result = []
        for entry in entries:
            violations = validate_source_node_direct_parent(
                node=SourceNodeTreeNode(
                    library_id=library_id,
                    relative_path=entry.relative_path,
                    physical_kind=entry.physical_kind,
                ),
                parent=parent_tree,
            )
            if violations:
                raise SourceNodeTopologyError(
                    violations[0].code, relative_path=violations[0].relative_path
                )
            row = existing.get(entry.relative_path.path_key)
            if row is not None and row.relative_path != entry.relative_path.value:
                if scan_seen_generation is not None:
                    changes.append(
                        {"id": row.id, "scan_seen_generation": scan_seen_generation}
                    )
                result.append((self._to_record(row), False, False))
                continue
            if row is not None and row.physical_kind != entry.physical_kind.value:
                raise SourceNodeTopologyError(
                    SourceNodeViolationCode.PHYSICAL_KIND_CHANGED,
                    relative_path=entry.relative_path.value,
                )
            created = row is None
            changed = (
                row is None
                or row.observed_size_bytes != entry.observed_size_bytes
                or row.observed_mtime_ns != entry.observed_mtime_ns
            )
            if row is None:
                row = LibrarySourceNode(
                    id=import_row_id(),
                    library_id=library_id,
                    parent_id=parent_id,
                    parent_physical_kind="DIRECTORY" if parent_id else None,
                    relative_path=entry.relative_path.value,
                    path_key=entry.relative_path.path_key,
                    name=entry.relative_path.name,
                    physical_kind=entry.physical_kind.value,
                    observed_size_bytes=entry.observed_size_bytes,
                    observed_mtime_ns=entry.observed_mtime_ns,
                    observed_at=entry.observed_at,
                    scan_seen_generation=scan_seen_generation,
                )
                additions.append(
                    {
                        key: getattr(row, key)
                        for key in (
                            "id",
                            "library_id",
                            "parent_id",
                            "parent_physical_kind",
                            "relative_path",
                            "path_key",
                            "name",
                            "physical_kind",
                            "observed_size_bytes",
                            "observed_mtime_ns",
                            "observed_at",
                            "scan_seen_generation",
                        )
                    }
                )
                existing[row.path_key] = row
            elif changed:
                values = {
                    "id": row.id,
                    "observed_size_bytes": entry.observed_size_bytes,
                    "observed_mtime_ns": entry.observed_mtime_ns,
                    "observed_at": entry.observed_at,
                }
                if scan_seen_generation is not None:
                    values["scan_seen_generation"] = scan_seen_generation
                changes.append(values)
            elif scan_seen_generation is not None:
                changes.append(
                    {"id": row.id, "scan_seen_generation": scan_seen_generation}
                )
            record = self._to_record(row)
            if changed and not created:
                record = replace(
                    record,
                    observed_size_bytes=entry.observed_size_bytes,
                    observed_mtime_ns=entry.observed_mtime_ns,
                    observed_at=entry.observed_at,
                )
            result.append((record, created, changed))
        for offset in range(0, len(additions), 50):
            self._session.execute(
                sqlite_insert(LibrarySourceNode).values(additions[offset : offset + 50])
            )
        if changes:
            self._session.execute(update(LibrarySourceNode), changes)
        return tuple(result)

    def mark_covered_batch(
        self, node_ids: tuple[str, ...], *, recognized_at: datetime
    ) -> None:
        if not node_ids:
            return
        self._session.execute(
            delete(LibraryReadableResource).where(
                LibraryReadableResource.source_node_id.in_(node_ids)
            )
        )
        for offset in range(0, len(node_ids), 100):
            statement = sqlite_insert(LibrarySourceNodeInterpretation).values(
                [
                    {
                        "source_node_id": node_id,
                        "result": "NODE_ONLY",
                        "source": "AUTO",
                        "reason_code": "COVERED_BY_OUTER_DIRECTORY_RESOURCE",
                        "recognized_at": recognized_at,
                    }
                    for node_id in node_ids[offset : offset + 100]
                ]
            )
            self._session.execute(
                statement.on_conflict_do_update(
                    index_elements=[LibrarySourceNodeInterpretation.source_node_id],
                    set_={
                        "result": "NODE_ONLY",
                        "adapterId": None,
                        "adapterVersion": None,
                        "reasonCode": "COVERED_BY_OUTER_DIRECTORY_RESOURCE",
                    },
                    where=LibrarySourceNodeInterpretation.result != "NODE_ONLY",
                )
            )

    def insert_if_absent(
        self,
        *,
        library_id: str,
        parent_id: str | None,
        entry: ObservedSourceEntry,
    ) -> tuple[SourceNodeRecord, bool]:
        existing = self.get_by_path_key(library_id, entry.relative_path.path_key)
        if existing is not None:
            collision = evaluate_path_key_occupancy(
                occupied_relative_path=SourceNodeRelativePath(existing.relative_path),
                candidate_relative_path=entry.relative_path,
            )
            if collision is not None:
                raise SourceNodeTopologyError(
                    collision.code,
                    relative_path=collision.relative_path,
                )
            return existing, False

        parent_tree: SourceNodeTreeNode | None = None
        if parent_id is not None:
            parent_record = self.get(parent_id)
            if parent_record is None:
                raise SourceNodeTopologyError(
                    SourceNodeViolationCode.PARENT_NOT_FOUND,
                    relative_path=entry.relative_path.value,
                )
            parent_tree = SourceNodeTreeNode(
                library_id=parent_record.library_id,
                relative_path=SourceNodeRelativePath(parent_record.relative_path),
                physical_kind=parent_record.physical_kind,
            )

        child = SourceNodeTreeNode(
            library_id=library_id,
            relative_path=entry.relative_path,
            physical_kind=entry.physical_kind,
        )
        violations = validate_source_node_direct_parent(node=child, parent=parent_tree)
        if violations:
            raise SourceNodeTopologyError(
                violations[0].code,
                relative_path=violations[0].relative_path,
            )

        row = LibrarySourceNode(
            id=import_row_id(),
            library_id=library_id,
            parent_id=parent_id,
            parent_physical_kind="DIRECTORY" if parent_id is not None else None,
            relative_path=entry.relative_path.value,
            path_key=entry.relative_path.path_key,
            name=entry.relative_path.name,
            physical_kind=entry.physical_kind.value,
            observed_size_bytes=entry.observed_size_bytes,
            observed_mtime_ns=entry.observed_mtime_ns,
            observed_at=entry.observed_at,
        )
        self._session.add(row)
        self._session.flush()
        return self._to_record(row), True

    def refresh_observation(
        self,
        *,
        source_node_id: str,
        entry: ObservedSourceEntry,
    ) -> tuple[SourceNodeRecord, bool]:
        row = self._session.get(LibrarySourceNode, source_node_id)
        if row is None:
            raise LookupError(source_node_id)
        if row.path_key != entry.relative_path.path_key:
            raise SourceNodeTopologyError(
                SourceNodeViolationCode.PATH_KEY_COLLISION,
                relative_path=entry.relative_path.value,
            )
        if row.physical_kind != entry.physical_kind.value:
            raise SourceNodeTopologyError(
                SourceNodeViolationCode.PHYSICAL_KIND_CHANGED,
                relative_path=entry.relative_path.value,
            )

        version_changed = (
            row.observed_size_bytes != entry.observed_size_bytes
            or row.observed_mtime_ns != entry.observed_mtime_ns
        )
        row.observed_size_bytes = entry.observed_size_bytes
        row.observed_mtime_ns = entry.observed_mtime_ns
        if version_changed:
            row.observed_at = entry.observed_at
        self._session.flush()
        return self._to_record(row), version_changed

    def list_subtree_ids(self, source_node_id: str) -> tuple[str, ...]:
        root = self._session.get(LibrarySourceNode, source_node_id)
        if root is None:
            return ()
        pending = [root.id]
        collected: list[str] = []
        while pending:
            current = pending.pop()
            collected.append(current)
            children = self._session.scalars(
                select(LibrarySourceNode.id).where(
                    LibrarySourceNode.parent_id == current
                )
            ).all()
            pending.extend(children)
        return tuple(collected)

    def delete_subtree(self, source_node_id: str) -> None:
        ids = self.list_subtree_ids(source_node_id)
        self.delete_nodes(ids)

    def delete_nodes(self, source_node_ids: Sequence[str]) -> None:
        if not source_node_ids:
            return
        self._session.execute(
            delete(LibrarySourceNode).where(
                LibrarySourceNode.id.in_(tuple(source_node_ids))
            )
        )
        self._session.flush()

    def get_interpretation(self, source_node_id: str) -> InterpretationRecord | None:
        row = self._session.get(LibrarySourceNodeInterpretation, source_node_id)
        if row is None:
            return None
        return InterpretationRecord(
            source_node_id=row.source_node_id,
            result=row.result,
            source=row.source,
            adapter_id=row.adapter_id,
            adapter_version=row.adapter_version,
            reason_code=row.reason_code,
        )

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
    ) -> None:
        row = self._session.get(LibrarySourceNodeInterpretation, source_node_id)
        if row is not None and (
            row.result,
            row.source,
            row.adapter_id,
            row.adapter_version,
            row.reason_code,
            row.sample_relative_paths,
            row.sample_count,
            row.max_entries_visited,
            row.max_depth,
            row.time_budget_ms,
            row.termination_reason,
        ) == (
            result,
            source,
            adapter_id,
            adapter_version,
            reason_code,
            sample_relative_paths,
            sample_count,
            max_entries_visited,
            max_depth,
            time_budget_ms,
            termination_reason,
        ):
            return
        if row is None:
            row = LibrarySourceNodeInterpretation(source_node_id=source_node_id)
            self._session.add(row)
        row.result = result
        row.source = source
        row.adapter_id = adapter_id
        row.adapter_version = adapter_version
        row.reason_code = reason_code
        row.sample_relative_paths = sample_relative_paths
        row.sample_count = sample_count
        row.max_entries_visited = max_entries_visited
        row.max_depth = max_depth
        row.time_budget_ms = time_budget_ms
        row.termination_reason = termination_reason
        row.recognized_at = recognized_at
        self._session.flush()

    def _to_record(self, row: LibrarySourceNode) -> SourceNodeRecord:
        return SourceNodeRecord(
            id=row.id,
            library_id=row.library_id,
            parent_id=row.parent_id,
            relative_path=row.relative_path,
            path_key=row.path_key,
            name=row.name,
            physical_kind=SourceNodePhysicalKind(row.physical_kind),
            observed_size_bytes=row.observed_size_bytes,
            observed_mtime_ns=row.observed_mtime_ns,
            observed_at=row.observed_at,
        )


class SqlAlchemyBookResourceRepository(BookResourceRepositoryPort):
    _NAVIGATION_INSERT_BATCH_SIZE = 50

    def source_targets_for_books(
        self, book_ids: Sequence[str]
    ) -> tuple[ManagedBookSourceTarget, ...]:
        rows = self._session.execute(
            select(LibraryBook, LibrarySourceNode, Library)
            .join(LibrarySourceNode, LibrarySourceNode.id == LibraryBook.source_node_id)
            .join(Library, Library.id == LibraryBook.library_id)
            .where(LibraryBook.id.in_(book_ids))
        ).all()
        by_book_id = {
            book.id: ManagedBookSourceTarget(
                book_id=book.id,
                source_node_id=node.id,
                library_id=book.library_id,
                library_root=Path(library.root_path),
                relative_path=node.relative_path,
                physical_kind=SourceNodePhysicalKind(node.physical_kind),
            )
            for book, node, library in rows
        }
        return tuple(
            by_book_id[book_id] for book_id in book_ids if book_id in by_book_id
        )

    def __init__(self, session: Session) -> None:
        self._session = session

    def ensure_book(
        self,
        *,
        library_id: str,
        source_node_id: str,
        title: str,
    ) -> str:
        source_node = self._session.get(LibrarySourceNode, source_node_id)
        if source_node is None:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.SOURCE_NODE_NOT_FOUND,
                detail=source_node_id,
            )
        if source_node.library_id != library_id:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.CROSS_LIBRARY,
                detail=source_node_id,
            )
        existing = self._session.scalar(
            select(LibraryBook).where(LibraryBook.source_node_id == source_node_id)
        )
        if existing is not None:
            if existing.library_id != library_id:
                raise ReadableResourceTopologyError(
                    ReadableResourceAnchorViolationCode.CROSS_LIBRARY,
                    detail=existing.id,
                )
            return existing.id
        book_id = import_row_id()
        self._session.add(
            LibraryBook(
                id=book_id,
                library_id=library_id,
                source_node_id=source_node_id,
            )
        )
        self._session.add(
            LibraryBookMetadata(
                book_id=book_id,
                title=title,
                normalized_title=title.casefold(),
            )
        )
        self._session.flush()
        return book_id

    def get_book_id_for_source_node(self, source_node_id: str) -> str | None:
        return self._session.scalar(
            select(LibraryBook.id).where(LibraryBook.source_node_id == source_node_id)
        )

    def get_resource_by_source_node(
        self, source_node_id: str
    ) -> ReadableResourceRecord | None:
        row = self._session.scalar(
            select(LibraryReadableResource).where(
                LibraryReadableResource.source_node_id == source_node_id
            )
        )
        return None if row is None else self._to_resource(row)

    def current_resource_template(self, resource_id: str, template: str | None) -> bool:
        return (
            self._session.scalar(
                select(LibraryReadableResource.id)
                .join(Library, Library.id == LibraryReadableResource.library_id)
                .where(
                    LibraryReadableResource.id == resource_id,
                    Library.filename_template == template,
                )
            )
            is not None
        )

    def get_resource(self, resource_id: str) -> ReadableResourceRecord | None:
        row = self._session.get(LibraryReadableResource, resource_id)
        return None if row is None else self._to_resource(row)

    @staticmethod
    def _import_version_query(
        resource_id: str, source_node_id: str
    ) -> Select[tuple[str, int | None, int, str | None, str, str]]:
        # Select scalars so a worker retaining ORM objects across file I/O
        # always compares against the current persisted version.
        resource = LibraryReadableResource
        node = LibrarySourceNode
        return (
            select(
                resource.adapter_version,
                node.observed_size_bytes,
                node.observed_mtime_ns,
                Library.filename_template,
                Library.organization_mode,
                resource.library_id,
            )
            .select_from(resource)
            .join(node, node.id == source_node_id)
            .outerjoin(
                Library,
                and_(
                    Library.id == resource.library_id,
                    Library.deletion_requested_at.is_(None),
                ),
            )
            .where(resource.id == resource_id)
        )

    @staticmethod
    def _import_version(row: Row[Any]) -> ResourceImportVersion:
        # Missing resources/nodes are handled by the caller. A removed
        # library retains get_library's explicit lookup failure.
        if row.organization_mode is None:
            raise LookupError(row.library_id)
        _organization_mode(row.organization_mode)
        return ResourceImportVersion(
            adapter_version=row.adapter_version,
            observed_size_bytes=row.observed_size_bytes,
            observed_mtime_ns=row.observed_mtime_ns,
            filename_template=row.filename_template,
        )

    def resource_import_inputs(
        self, *, resource_id: str, source_node_id: str
    ) -> ResourceImportInputs | None:
        resource = LibraryReadableResource
        node = LibrarySourceNode
        asset = LibraryResourceAsset
        row = self._session.execute(
            self._import_version_query(resource_id, source_node_id)
            .add_columns(
                resource.book_id,
                resource.source_node_id,
                resource.adapter_id,
                resource.format,
                node.relative_path,
                node.physical_kind,
                Library.root_path,
                asset.import_state.label("asset_state"),
                asset.processed_source_version,
            )
            .outerjoin(
                asset,
                and_(asset.resource_id == resource.id, asset.source_node_id == node.id),
            )
        ).one_or_none()
        if row is None:
            return None
        # Directory asset callers may supply a member rather than its anchor.
        anchor_path = row.relative_path
        if row.source_node_id != source_node_id:
            anchor_path = self._session.scalar(
                select(node.relative_path).where(node.id == row.source_node_id)
            )
            if anchor_path is None:
                return None
        version = self._import_version(row)
        return ResourceImportInputs(
            id=resource_id,
            library_id=row.library_id,
            book_id=row.book_id,
            source_node_id=row.source_node_id,
            adapter_id=row.adapter_id,
            format=row.format,
            node_id=source_node_id,
            physical_kind=SourceNodePhysicalKind(row.physical_kind),
            relative_path=row.relative_path,
            resource_relative_path=anchor_path,
            root_path=Path(row.root_path),
            version=version,
            metadata_priority=SqlAlchemyLocalMetadataPriority(self._session).load(),
            asset_ready=row.asset_state == AssetImportState.READY.value,
            processed_source_version=row.processed_source_version,
        )

    def regular_file_import_version(
        self, inputs: ResourceImportInputs
    ) -> ResourceImportVersion | None:
        resource = LibraryReadableResource
        row = self._session.execute(
            self._import_version_query(inputs.id, inputs.node_id).where(
                resource.source_node_id == inputs.node_id,
                resource.library_id == inputs.library_id,
                resource.book_id == inputs.book_id,
            )
        ).one_or_none()
        return None if row is None else self._import_version(row)

    def page_book_resources(
        self, *, book_id: str, after_id: str | None, limit: int
    ) -> tuple[ReadableResourceRecord, ...]:
        if not 1 <= limit <= 128:
            raise ValueError("INVALID_RESOURCE_BATCH_SIZE")
        query = select(LibraryReadableResource).where(
            LibraryReadableResource.book_id == book_id
        )
        if after_id is not None:
            query = query.where(LibraryReadableResource.id > after_id)
        rows = self._session.scalars(
            query.order_by(LibraryReadableResource.id).limit(limit)
        ).all()
        return tuple(self._to_resource(row) for row in rows)

    def resource_matches_owner(
        self,
        *,
        resource_id: str,
        book_id: str,
        library_id: str,
        source_node_id: str,
    ) -> bool:
        return (
            self._session.scalar(
                select(LibraryReadableResource.id).where(
                    LibraryReadableResource.id == resource_id,
                    LibraryReadableResource.book_id == book_id,
                    LibraryReadableResource.library_id == library_id,
                    LibraryReadableResource.source_node_id == source_node_id,
                )
            )
            is not None
        )

    def create_pending_resource(
        self,
        *,
        library_id: str,
        book_id: str,
        source_node_id: str,
        adapter: AdapterIdentity,
    ) -> ReadableResourceRecord:
        existing = self.get_resource_by_source_node(source_node_id)
        if existing is not None:
            if existing.library_id != library_id or existing.book_id != book_id:
                raise ReadableResourceTopologyError(
                    ReadableResourceAnchorViolationCode.RESOURCE_ALREADY_ANCHORED,
                    detail=source_node_id,
                )
            return existing

        book = self._session.get(LibraryBook, book_id)
        if book is None:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.BOOK_NOT_FOUND,
                detail=book_id,
            )
        if book.library_id != library_id:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.CROSS_LIBRARY,
                detail=book_id,
            )
        book_anchor = self._session.get(LibrarySourceNode, book.source_node_id)
        resource_anchor = self._session.get(LibrarySourceNode, source_node_id)
        if book_anchor is None or resource_anchor is None:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.SOURCE_NODE_NOT_FOUND,
                detail=source_node_id
                if resource_anchor is None
                else book.source_node_id,
            )
        if (
            book_anchor.library_id != library_id
            or resource_anchor.library_id != library_id
        ):
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.CROSS_LIBRARY,
                detail=source_node_id,
            )
        if not is_resource_anchor_within_book_scope(
            book_anchor=SourceNodeRelativePath(book_anchor.relative_path),
            book_anchor_kind=SourceNodePhysicalKind(book_anchor.physical_kind),
            resource_anchor=SourceNodeRelativePath(resource_anchor.relative_path),
        ):
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.RESOURCE_OUT_OF_BOOK_SCOPE,
                detail=source_node_id,
            )

        row = LibraryReadableResource(
            id=import_row_id(),
            library_id=library_id,
            book_id=book_id,
            source_node_id=source_node_id,
            adapter_id=adapter.adapter_id,
            adapter_version=adapter.adapter_version,
            format=adapter.format_label,
            enablement_state=ResourceEnablementState.ENABLED.value,
            import_state=ResourceImportState.PENDING.value,
        )
        self._session.add(row)
        self._session.flush()
        return self._to_resource(row)

    def refresh_resource_adapter(
        self,
        *,
        resource_id: str,
        adapter: AdapterIdentity,
    ) -> ReadableResourceRecord:
        row = self._session.get(LibraryReadableResource, resource_id)
        if row is None:
            raise LookupError(resource_id)
        row.adapter_id = adapter.adapter_id
        row.adapter_version = adapter.adapter_version
        row.format = adapter.format_label
        row.import_state = ResourceImportState.PENDING.value
        self._session.flush()
        return self._to_resource(row)

    def delete_resource(self, resource_id: str) -> None:
        row = self._session.get(LibraryReadableResource, resource_id)
        if row is None:
            return
        self._session.delete(row)
        self._session.flush()

    def invalidate_asset_for_reimport(
        self,
        *,
        resource_id: str,
        source_node_id: str,
    ) -> bool:
        asset = self._session.scalar(
            select(LibraryResourceAsset).where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.source_node_id == source_node_id,
            )
        )
        if asset is None:
            return False

        SqlAlchemyLibraryNavigationProjection(self._session).invalidate_asset(
            resource_id=resource_id,
            asset_id=asset.id,
        )
        asset.import_state = AssetImportState.PENDING.value
        asset.failure_reason = None
        resource = self._session.get(LibraryReadableResource, resource_id)
        if resource is None:
            raise LookupError(resource_id)
        resource.import_state = (
            ResourceImportState.READY.value
            if self.count_ready_assets(resource_id) >= 1
            else ResourceImportState.PENDING.value
        )
        if asset.role == AssetRole.TRACK.value:
            self.refresh_audio_resource_aggregates(resource_id)
        self._session.flush()
        return True

    def set_enablement(
        self,
        resource_id: str,
        state: ResourceEnablementState,
    ) -> None:
        row = self._session.get(LibraryReadableResource, resource_id)
        if row is None:
            raise LookupError(resource_id)
        row.enablement_state = state.value
        self._session.flush()

    def mark_resource_ready(
        self,
        *,
        resource_id: str,
        title: str | None = None,
    ) -> None:
        row = self._session.get(LibraryReadableResource, resource_id)
        if row is None:
            raise LookupError(resource_id)
        row.import_state = ResourceImportState.READY.value
        if title is not None:
            metadata = self._session.get(LibraryReadableResourceMetadata, resource_id)
            if metadata is None:
                self._session.add(
                    LibraryReadableResourceMetadata(
                        resource_id=resource_id, title=title
                    )
                )
            elif "title" not in protected_fields(metadata.protected_fields) and not (
                metadata.external_entries
                and has_bibliographic_value("title", metadata.title)
            ):
                metadata.title = title
        self._session.flush()

    def set_resource_page_count(self, resource_id: str, page_count: int | None) -> None:
        metadata = self._session.get(LibraryReadableResourceMetadata, resource_id)
        if metadata is None:
            raise LookupError(resource_id)
        metadata.page_count = max(0, page_count) if page_count is not None else None
        self._session.flush()

    def should_extract_first_page_cover(
        self, *, resource_id: str, source_node_id: str
    ) -> bool:
        resource = self._session.get(LibraryReadableResource, resource_id)
        metadata = self._session.get(LibraryReadableResourceMetadata, resource_id)
        if resource is None or (
            metadata is not None
            and "cover_path" in protected_fields(metadata.protected_fields)
        ):
            return False
        return resource.format == "PDF"

    def refresh_resource_local_metadata(
        self, resource_id: str, priority: tuple[LocalMetadataSource, ...]
    ) -> None:
        """Resolve persisted ready-asset observations in canonical resource order."""
        resource = LibraryReadableResource
        asset = LibraryResourceAsset
        assets = list(
            self._session.execute(
                select(
                    resource.format,
                    asset.id,
                    asset.sort_key,
                    asset.local_metadata_candidates,
                    asset.local_cover_path,
                )
                .select_from(resource)
                .outerjoin(
                    asset,
                    and_(
                        asset.resource_id == resource.id,
                        asset.import_state == "READY",
                    ),
                )
                .where(resource.id == resource_id)
                .order_by(
                    asset.sequence_index.asc().nulls_last(),
                    func.lower(asset.sort_key),
                    asset.id,
                )
            )
        )
        if not assets:
            raise LookupError(resource_id)
        # A resource without a ready asset still receives the empty observation set.
        if assets[0].id is None:
            assets.clear()
        elif assets[0].format == "IMAGE_DIR":
            assets.sort(
                key=lambda item: (natural_sort_key(item.sort_key or ""), item.id)
            )
        grouped = merge_observations(
            tuple(
                candidate
                for item in assets
                for candidate in decode_observations(item.local_metadata_candidates)
            )
        )
        metadata = resolve_local_metadata(
            tuple(
                LocalMetadataCandidate(source=source, metadata=grouped[source])
                for source in priority
                if source in grouped
            ),
            priority,
        ).metadata
        cover_path = assets[0].local_cover_path if assets else None
        self.apply_local_metadata(
            resource_id=resource_id, metadata=metadata, cover_path=cover_path
        )

    def apply_local_metadata(
        self,
        *,
        resource_id: str,
        metadata: PublicationMetadata,
        cover_path: str | None = None,
        filename_only: bool = False,
    ) -> None:
        resource = LibraryReadableResource
        local = LibraryReadableResourceMetadata
        columns: list[InstrumentedAttribute[Any]] = [
            local.title,
            local.subtitle,
            local.publisher,
            local.published_at,
            local.published_partial,
        ]
        if not filename_only:
            columns.extend(
                (
                    local.description,
                    local.language,
                    local.identifier,
                    local.isbn,
                    local.narrator,
                    local.abridged,
                    local.resource_index,
                )
            )
        row = self._session.execute(
            select(resource.book_id, LibraryBookMetadata.title, local)
            .select_from(resource)
            .outerjoin(LibraryBook, LibraryBook.id == resource.book_id)
            .outerjoin(
                LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id
            )
            .outerjoin(local, local.resource_id == resource.id)
            .options(
                load_only(
                    local.protected_fields,
                    local.external_entries,
                    *columns,
                    *(
                        (local.cover_path, local.cover_status)
                        if not filename_only
                        else ()
                    ),
                )
            )
            .where(resource.id == resource_id)
            .execution_options(populate_existing=True)
        ).one_or_none()
        if row is None:
            raise LookupError(resource_id)
        book_id, book_title, resource_metadata = row
        if book_title is None:
            raise LookupError(book_id)
        resource_title = metadata.volume_title or metadata.title or book_title
        if resource_metadata is None:
            resource_metadata = LibraryReadableResourceMetadata(
                resource_id=resource_id,
                title=resource_title,
            )
            self._session.add(resource_metadata)
        protected = protected_fields(resource_metadata.protected_fields)
        if resource_metadata.external_entries:
            # A resource can have an independent link, even when its book has none.
            protected = protected.union(
                column.key
                for column in columns
                if has_bibliographic_value(
                    column.key, getattr(resource_metadata, column.key)
                )
            )
            if resource_metadata.published_partial:
                protected = protected.union({"published_at"})
            if (
                not filename_only
                and resource_metadata.cover_status == "READY"
                and resource_metadata.cover_path
            ):
                protected = protected.union({"cover_path"})
        if "title" not in protected:
            resource_metadata.title = resource_title
        if "subtitle" not in protected:
            resource_metadata.subtitle = metadata.subtitle
        if "publisher" not in protected:
            resource_metadata.publisher = metadata.publisher
        if "published_at" not in protected:
            resource_metadata.set_publication_date(
                parse_publication_date(metadata.published_at)
            )
        if filename_only:
            self._session.flush()
            return
        if "description" not in protected:
            resource_metadata.description = metadata.description
        if "language" not in protected:
            resource_metadata.language = metadata.language
        if "identifier" not in protected:
            resource_metadata.identifier = metadata.identifier
        if "isbn" not in protected:
            resource_metadata.isbn = metadata.isbn
        if "narrator" not in protected:
            resource_metadata.narrator = " / ".join(metadata.narrators) or None
        if "abridged" not in protected:
            resource_metadata.abridged = metadata.abridged
        if "resource_index" not in protected:
            resource_metadata.resource_index = metadata.volume_index
        if "cover_path" not in protected:
            resource_metadata.cover_path = cover_path
            resource_metadata.cover_status = "READY" if cover_path else "PENDING"
        self._session.flush()

    def clear_local_cover(self, *, resource_id: str, expected_path: str) -> None:
        resource = self._session.get(LibraryReadableResource, resource_id)
        if resource is None:
            return
        resource_metadata = self._session.get(
            LibraryReadableResourceMetadata, resource_id
        )
        if (
            resource_metadata is not None
            and resource_metadata.cover_path == expected_path
        ):
            resource_metadata.cover_path = None
            resource_metadata.cover_status = "FAILED"
        self._session.flush()

    def mark_resource_failed(self, resource_id: str) -> None:
        row = self._session.get(LibraryReadableResource, resource_id)
        if row is None:
            return
        row.import_state = ResourceImportState.FAILED.value
        self._session.flush()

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
        observations: tuple[LocalMetadataObservation, ...] | None = None,
        cover_path: str | None = None,
    ) -> str:
        # Keep the existing port field for compatibility, but persist the canonical
        # SourceNode path computed below instead of adapter-provided ordering hints.
        del sort_key
        resource = self._session.get(LibraryReadableResource, resource_id)
        if resource is None:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.RESOURCE_NOT_FOUND,
                detail=resource_id,
            )
        if resource.library_id != library_id:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.CROSS_LIBRARY,
                detail=resource_id,
            )
        asset_node = self._session.get(LibrarySourceNode, source_node_id)
        resource_anchor = self._session.get(LibrarySourceNode, resource.source_node_id)
        if asset_node is None or resource_anchor is None:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.SOURCE_NODE_NOT_FOUND,
                detail=source_node_id
                if asset_node is None
                else resource.source_node_id,
            )
        if asset_node.library_id != library_id:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.CROSS_LIBRARY,
                detail=source_node_id,
            )
        if asset_node.physical_kind != SourceNodePhysicalKind.REGULAR_FILE.value:
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.ASSET_SOURCE_NOT_REGULAR_FILE,
                detail=source_node_id,
            )
        if not is_asset_path_within_resource_scope(
            resource_anchor=SourceNodeRelativePath(resource_anchor.relative_path),
            resource_anchor_kind=SourceNodePhysicalKind(resource_anchor.physical_kind),
            asset_path=SourceNodeRelativePath(asset_node.relative_path),
            adapter_id=resource.adapter_id,
        ):
            raise ReadableResourceTopologyError(
                ReadableResourceAnchorViolationCode.ASSET_OUT_OF_RESOURCE_SCOPE,
                detail=source_node_id,
            )

        row = self._session.scalar(
            select(LibraryResourceAsset).where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.source_node_id == source_node_id,
            )
        )
        new_asset = row is None
        if row is None:
            row = LibraryResourceAsset(
                id=import_row_id(),
                library_id=library_id,
                resource_id=resource_id,
                source_node_id=source_node_id,
                source_node_physical_kind="REGULAR_FILE",
            )
            self._session.add(row)
        row.role = role.value
        row.import_state = import_state.value
        row.sequence_index = sequence_index
        row.sort_key = resource_relative_asset_sort_key(
            resource_anchor=SourceNodeRelativePath(resource_anchor.relative_path),
            asset_path=SourceNodeRelativePath(asset_node.relative_path),
        )
        if (
            import_state is AssetImportState.READY
            and processed_source_version is not None
        ):
            row.processed_source_version = processed_source_version
        row.failure_reason = failure_reason
        if observations is not None:
            row.local_metadata_candidates = encode_observations(observations)
            row.local_cover_path = cover_path
        self._session.flush()
        if metadata is not None:
            metadata_row = (
                None
                if new_asset
                else self._session.get(LibraryResourceAssetMetadata, row.id)
            )
            if metadata_row is None:
                metadata_row = LibraryResourceAssetMetadata(asset_id=row.id)
                self._session.add(metadata_row)
            metadata_row.title = metadata.title
            metadata_row.mime_type = metadata.mime_type
            metadata_row.duration_ms = metadata.duration_ms
            metadata_row.codec = metadata.codec
            metadata_row.bitrate = metadata.bitrate
            metadata_row.sample_rate = metadata.sample_rate
            metadata_row.channels = metadata.channels
            metadata_row.disc_number = metadata.disc_number
            metadata_row.track_number = metadata.track_number
            self._session.flush()
        return row.id

    def refresh_scan_context(self, resource_id: str, version: str) -> bool:
        row = self._session.get(LibraryReadableResource, resource_id)
        if row is None:
            raise LookupError(resource_id)
        if row.scan_context_version == version:
            return False
        row.scan_context_version = version
        self._session.flush()
        return True

    def page_directory_members(
        self, resource_id: str, *, after_id: str | None, limit: int
    ) -> DirectoryMemberPage:
        if limit < 1 or limit > 128:
            raise ValueError("INVALID_DIRECTORY_PAGE_SIZE")
        resource = self._session.get(LibraryReadableResource, resource_id)
        if resource is None or resource.format not in {"IMAGE_DIR", "AUDIOBOOK_DIR"}:
            raise LookupError(resource_id)
        anchor = self._session.get(LibrarySourceNode, resource.source_node_id)
        if anchor is None:
            raise LookupError(resource.source_node_id)
        # A binary path range uses the existing (libraryId, relativePath)
        # index. LIKE plus ID ordering otherwise walks unrelated library nodes.
        # Select the bounded member identities before fetching node/asset data.
        prefix = anchor.relative_path + "/"
        member_ids = (
            select(LibrarySourceNode.id)
            .where(
                LibrarySourceNode.library_id == resource.library_id,
                LibrarySourceNode.relative_path >= prefix,
                LibrarySourceNode.relative_path < anchor.relative_path + "0",
                LibrarySourceNode.physical_kind == "REGULAR_FILE",
                LibrarySourceNode.id > (after_id or ""),
            )
            .order_by(LibrarySourceNode.id)
            .limit(limit)
            .subquery()
        )
        rows = self._session.execute(
            select(
                LibrarySourceNode,
                LibraryResourceAsset.processed_source_version,
                LibraryResourceAsset.import_state,
            )
            .join(member_ids, member_ids.c.id == LibrarySourceNode.id)
            .outerjoin(
                LibraryResourceAsset,
                (LibraryResourceAsset.source_node_id == LibrarySourceNode.id)
                & (LibraryResourceAsset.resource_id == resource_id),
            )
            .options(
                load_only(
                    LibrarySourceNode.id,
                    LibrarySourceNode.library_id,
                    LibrarySourceNode.parent_id,
                    LibrarySourceNode.relative_path,
                    LibrarySourceNode.path_key,
                    LibrarySourceNode.name,
                    LibrarySourceNode.physical_kind,
                    LibrarySourceNode.observed_size_bytes,
                    LibrarySourceNode.observed_mtime_ns,
                    LibrarySourceNode.observed_at,
                    raiseload=True,
                )
            )
            .order_by(LibrarySourceNode.id)
        ).all()
        members = tuple(
            DirectoryImportMember(
                node=SourceNodeRecord(
                    id=n.id,
                    library_id=n.library_id,
                    parent_id=n.parent_id,
                    relative_path=n.relative_path,
                    path_key=n.path_key,
                    name=n.name,
                    physical_kind=SourceNodePhysicalKind(n.physical_kind),
                    observed_size_bytes=n.observed_size_bytes,
                    observed_mtime_ns=n.observed_mtime_ns,
                    observed_at=n.observed_at,
                ),
                processed_version=version,
                ready=state == "READY",
            )
            for n, version, state in rows
            if is_asset_path_within_resource_scope(
                resource_anchor=SourceNodeRelativePath(anchor.relative_path),
                resource_anchor_kind=SourceNodePhysicalKind(anchor.physical_kind),
                asset_path=SourceNodeRelativePath(n.relative_path),
                adapter_id=resource.adapter_id,
            )
        )
        return DirectoryMemberPage(
            members, rows[-1][0].id if rows else None, len(rows) == limit
        )

    def directory_failure_summary(self, resource_id: str) -> str | None:
        failures = self._session.execute(
            select(LibraryResourceAsset.id, LibraryResourceAsset.failure_reason)
            .where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.import_state == AssetImportState.FAILED.value,
            )
            .order_by(LibraryResourceAsset.id)
        )
        summaries: list[str] = []
        for asset_id, reason in failures:
            if reason is None:
                raise ValueError(
                    f"Failed directory asset {asset_id} has no recorded failure reason"
                )
            if reason not in summaries:
                summaries.append(reason)
        return "\n".join(summaries) if summaries else None

    def page_ready_directory_cover_candidates(
        self,
        resource_id: str,
        *,
        after_asset_id: str | None,
        limit: int,
    ) -> tuple[DirectoryCoverCandidate, ...]:
        if limit < 1 or limit > 16:
            raise ValueError("INVALID_DIRECTORY_COVER_PAGE_SIZE")
        resource = self._session.get(LibraryReadableResource, resource_id)
        if resource is None or resource.format != "IMAGE_DIR":
            raise LookupError(resource_id)
        anchor = self._session.get(LibrarySourceNode, resource.source_node_id)
        if anchor is None:
            raise LookupError(resource.source_node_id)
        order_key = collate(
            func.coalesce(LibraryResourceAsset.sort_key, ""), "ERMAO_NATURAL"
        )
        query = (
            select(LibraryResourceAsset.id, LibrarySourceNode)
            .join(
                LibrarySourceNode,
                LibrarySourceNode.id == LibraryResourceAsset.source_node_id,
            )
            .where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.import_state == AssetImportState.READY.value,
                LibraryResourceAsset.role == AssetRole.PAGE.value,
                LibrarySourceNode.library_id == resource.library_id,
                LibrarySourceNode.physical_kind == "REGULAR_FILE",
                LibrarySourceNode.relative_path.startswith(
                    anchor.relative_path + "/", autoescape=True
                ),
            )
        )
        cursor_sort_key: str | None = None
        if after_asset_id is not None:
            cursor = self._session.get(LibraryResourceAsset, after_asset_id)
            if cursor is None or cursor.resource_id != resource_id:
                after_asset_id = None
            else:
                cursor_sort_key = cursor.sort_key or ""
        if after_asset_id is not None and cursor_sort_key is not None:
            query = query.where(
                or_(
                    order_key > cursor_sort_key,
                    and_(
                        order_key == cursor_sort_key,
                        LibraryResourceAsset.id > after_asset_id,
                    ),
                )
            )
        rows = self._session.execute(
            query.order_by(order_key, LibraryResourceAsset.id).limit(limit)
        ).all()
        return tuple(
            DirectoryCoverCandidate(
                node=SourceNodeRecord(
                    id=node.id,
                    library_id=node.library_id,
                    parent_id=node.parent_id,
                    relative_path=node.relative_path,
                    path_key=node.path_key,
                    name=node.name,
                    physical_kind=SourceNodePhysicalKind(node.physical_kind),
                    observed_size_bytes=node.observed_size_bytes,
                    observed_mtime_ns=node.observed_mtime_ns,
                    observed_at=node.observed_at,
                ),
                asset_id=asset_id,
            )
            for asset_id, node in rows
        )

    def single_file_fallback_cover(self, resource_id: str) -> str | None:
        asset = self._session.scalar(
            select(LibraryResourceAsset)
            .where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.import_state == "READY",
            )
            .limit(1)
        )
        if asset is None or asset.local_cover_path is None:
            return None
        candidate_paths = {
            o.cover_path for o in decode_observations(asset.local_metadata_candidates)
        }
        return (
            asset.local_cover_path
            if asset.local_cover_path not in candidate_paths
            else None
        )

    def resource_cover_state(self, resource_id: str) -> ResourceCoverState:
        row = self._session.get(LibraryReadableResourceMetadata, resource_id)
        if row is None:
            return ResourceCoverState(None, False)
        return ResourceCoverState(
            row.cover_path, "cover_path" in protected_fields(row.protected_fields)
        )

    def save_directory_assets(
        self,
        *,
        library_id: str,
        resource_id: str,
        results: tuple[DirectoryAssetResult, ...],
    ) -> None:
        if not results or len(results) > 200:
            raise ValueError("INVALID_DIRECTORY_BATCH_SIZE")
        resource = self._session.get(LibraryReadableResource, resource_id)
        if (
            resource is None
            or resource.library_id != library_id
            or resource.format not in {"IMAGE_DIR", "AUDIOBOOK_DIR"}
        ):
            raise ValueError("INVALID_DIRECTORY_RESOURCE")
        anchor = self._session.get(LibrarySourceNode, resource.source_node_id)
        if anchor is None:
            raise ValueError("MISSING_RESOURCE_ANCHOR")
        nodes = {
            n.id: n
            for n in self._session.scalars(
                select(LibrarySourceNode)
                .where(LibrarySourceNode.id.in_([r.node.id for r in results]))
                .execution_options(populate_existing=True)
            )
        }
        assets = []
        for result in results:
            node = nodes.get(result.node.id)
            if (
                node is None
                or node.library_id != library_id
                or node.physical_kind != "REGULAR_FILE"
                or Path(node.name).suffix.lower()
                not in (
                    READER_SAFETY_COMIC_PROFILE.page_mime_types_by_extension
                    if resource.format == "IMAGE_DIR"
                    else READER_SAFETY_AUDIO_PROFILE.container_mime_types
                )
                or not is_asset_path_within_resource_scope(
                    resource_anchor=SourceNodeRelativePath(anchor.relative_path),
                    resource_anchor_kind=SourceNodePhysicalKind(anchor.physical_kind),
                    asset_path=SourceNodeRelativePath(node.relative_path),
                    adapter_id=resource.adapter_id,
                )
            ):
                raise ValueError("INVALID_DIRECTORY_ASSET_TARGET")
            if (
                node.observed_size_bytes != result.node.observed_size_bytes
                or node.observed_mtime_ns != result.node.observed_mtime_ns
            ):
                raise ValueError("DIRECTORY_INPUT_CHANGED")
            assets.append(
                {
                    "id": import_row_id(),
                    "library_id": library_id,
                    "resource_id": resource_id,
                    "source_node_id": node.id,
                    "source_node_physical_kind": "REGULAR_FILE",
                    "role": "PAGE" if resource.format == "IMAGE_DIR" else "TRACK",
                    "import_state": "READY" if result.error is None else "FAILED",
                    "sort_key": resource_relative_asset_sort_key(
                        resource_anchor=SourceNodeRelativePath(anchor.relative_path),
                        asset_path=SourceNodeRelativePath(node.relative_path),
                    ),
                    "failure_reason": result.error,
                    "processed_source_version": result.processed_version,
                    "local_metadata_candidates": encode_observations(
                        result.observations
                    ),
                    "local_cover_path": None,
                }
            )
        table = LibraryResourceAsset.__table__
        # Bound statement parameters independently of the 200-file business commit.
        for offset in range(0, len(assets), 50):
            statement = sqlite_insert(LibraryResourceAsset).values(
                assets[offset : offset + 50]
            )
            self._session.execute(
                statement.on_conflict_do_update(
                    index_elements=[table.c.resourceId, table.c.sourceNodeId],
                    set_={
                        name: getattr(statement.excluded, name)
                        for name in (
                            "role",
                            "importState",
                            "sortKey",
                            "failureReason",
                            "localMetadataCandidates",
                            "localCoverPath",
                            "updatedAt",
                        )
                    }
                    | {
                        "processedSourceVersion": func.coalesce(
                            statement.excluded.processedSourceVersion,
                            table.c.processedSourceVersion,
                        )
                    },
                )
            )
        ids = dict(
            self._session.execute(
                select(
                    LibraryResourceAsset.source_node_id, LibraryResourceAsset.id
                ).where(
                    LibraryResourceAsset.resource_id == resource_id,
                    LibraryResourceAsset.source_node_id.in_(list(nodes)),
                )
            )
            .tuples()
            .all()
        )
        metadata = [
            {
                "asset_id": ids[r.node.id],
                **(
                    asdict(
                        r.metadata
                        or ResourceAssetMetadataInput(
                            title=r.title, mime_type=r.mime_type
                        )
                    )
                    if resource.format == "AUDIOBOOK_DIR"
                    else {"title": r.title, "mime_type": r.mime_type}
                ),
            }
            for r in results
            if r.error is None
        ]
        metadata_batch_size = 40 if resource.format == "AUDIOBOOK_DIR" else 100
        for offset in range(0, len(metadata), metadata_batch_size):
            statement = sqlite_insert(LibraryResourceAssetMetadata).values(
                metadata[offset : offset + metadata_batch_size]
            )
            self._session.execute(
                statement.on_conflict_do_update(
                    index_elements=[LibraryResourceAssetMetadata.asset_id],
                    set_={
                        "title": statement.excluded.title,
                        "mimeType": statement.excluded.mimeType,
                        "updatedAt": statement.excluded.updatedAt,
                        **(
                            {
                                key: getattr(statement.excluded, key)
                                for key in (
                                    "durationMs",
                                    "codec",
                                    "bitrate",
                                    "sampleRate",
                                    "channels",
                                    "discNumber",
                                    "trackNumber",
                                )
                            }
                            if resource.format == "AUDIOBOOK_DIR"
                            else {}
                        ),
                    },
                )
            )

        if resource.format == "AUDIOBOOK_DIR":
            # Replace only files in this batch; existing chapter IDs on other
            # tracks survive. Allocate disjoint temporary slots before final ordering.
            self._session.execute(
                delete(ReadableResourceNavigationUnit).where(
                    ReadableResourceNavigationUnit.resource_id == resource_id,
                    ReadableResourceNavigationUnit.asset_id.in_(list(ids.values())),
                )
            )
            maximum = self._session.scalar(
                select(func.max(ReadableResourceNavigationUnit.sort_order)).where(
                    ReadableResourceNavigationUnit.resource_id == resource_id
                )
            )
            next_order = 0 if maximum is None else maximum + 1
            chapters = []
            for result in results:
                if result.error is not None:
                    continue
                for unit in result.units:
                    chapters.append(
                        {
                            "id": import_row_id(),
                            "resource_id": resource_id,
                            "asset_id": ids[result.node.id],
                            "unit_type": unit.unit_type,
                            "title": unit.title,
                            "href": unit.href,
                            "media_type": unit.media_type,
                            "sort_order": next_order,
                            "start_ms": unit.start_ms,
                            "end_ms": unit.end_ms,
                            "duration_ms": unit.duration_ms,
                            "metadata_json": "{}",
                        }
                    )
                    next_order += 1
            for offset in range(0, len(chapters), 50):
                self._session.execute(
                    sqlite_insert(ReadableResourceNavigationUnit).values(
                        chapters[offset : offset + 50]
                    )
                )

    def resource_local_observations(
        self, resource_id: str
    ) -> tuple[LocalMetadataObservation, ...]:
        rows = self._session.execute(
            select(LibraryResourceAsset.local_metadata_candidates)
            .outerjoin(
                LibraryResourceAssetMetadata,
                LibraryResourceAssetMetadata.asset_id == LibraryResourceAsset.id,
            )
            .where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.import_state == "READY",
            )
            .order_by(
                func.coalesce(
                    func.nullif(LibraryResourceAssetMetadata.disc_number, 0), 1
                ),
                func.coalesce(LibraryResourceAssetMetadata.track_number, 10**9),
                collate(
                    func.coalesce(LibraryResourceAsset.sort_key, ""), "ERMAO_NATURAL"
                ),
                LibraryResourceAsset.id,
            )
            .execution_options(yield_per=128)
        )
        merged: dict[LocalMetadataSource, LocalMetadataObservation] = {}
        for (encoded,) in rows:
            for candidate in decode_observations(encoded):
                previous = merged.get(candidate.source)
                if previous is None:
                    merged[candidate.source] = candidate
                else:
                    metadata = merge_observations((previous, candidate))[
                        candidate.source
                    ]
                    merged[candidate.source] = LocalMetadataObservation(
                        candidate.source,
                        metadata,
                        previous.cover_path or candidate.cover_path,
                    )
        return tuple(merged.values())

    def count_ready_assets(self, resource_id: str) -> int:
        return int(
            self._session.scalar(
                select(func.count())
                .select_from(LibraryResourceAsset)
                .where(
                    LibraryResourceAsset.resource_id == resource_id,
                    LibraryResourceAsset.import_state == AssetImportState.READY.value,
                )
            )
            or 0
        )

    def refresh_audio_resource_aggregates(self, resource_id: str) -> None:
        order = (
            func.coalesce(func.nullif(LibraryResourceAssetMetadata.disc_number, 0), 1),
            func.coalesce(LibraryResourceAssetMetadata.track_number, 10**9),
            collate(LibrarySourceNode.relative_path, "ERMAO_NATURAL"),
            LibraryResourceAsset.id,
        )
        rows = self._session.execute(
            select(
                LibraryResourceAsset.id,
                LibraryResourceAsset.sequence_index,
                LibraryResourceAssetMetadata.duration_ms,
            )
            .join(
                LibrarySourceNode,
                LibrarySourceNode.id == LibraryResourceAsset.source_node_id,
            )
            .outerjoin(
                LibraryResourceAssetMetadata,
                LibraryResourceAssetMetadata.asset_id == LibraryResourceAsset.id,
            )
            .where(
                LibraryResourceAsset.resource_id == resource_id,
                LibraryResourceAsset.import_state == AssetImportState.READY.value,
                LibraryResourceAsset.role == AssetRole.TRACK.value,
            )
            .order_by(*order)
            .execution_options(yield_per=128)
        )
        track_count = 0
        total_duration = 0
        durations_complete = True
        for batch in rows.partitions(128):
            updates = []
            for asset_id, sequence_index, duration_ms in batch:
                if sequence_index != track_count:
                    updates.append({"id": asset_id, "sequence_index": track_count})
                track_count += 1
                if duration_ms is None:
                    durations_complete = False
                else:
                    total_duration += duration_ms
            if updates:
                self._session.execute(update(LibraryResourceAsset), updates)

        ready_units = (
            select(ReadableResourceNavigationUnit.id)
            .join(
                LibraryResourceAsset,
                LibraryResourceAsset.id == ReadableResourceNavigationUnit.asset_id,
            )
            .where(
                ReadableResourceNavigationUnit.resource_id == resource_id,
                LibraryResourceAsset.import_state == AssetImportState.READY.value,
                LibraryResourceAsset.role == AssetRole.TRACK.value,
            )
        )
        chapter_count = int(
            self._session.scalar(
                select(func.count())
                .select_from(ReadableResourceNavigationUnit)
                .where(ReadableResourceNavigationUnit.id.in_(ready_units))
            )
            or 0
        )
        if chapter_count:
            ranked = (
                select(
                    ReadableResourceNavigationUnit.id.label("unit_id"),
                    func.row_number()
                    .over(
                        order_by=(
                            LibraryResourceAsset.sequence_index,
                            func.coalesce(
                                ReadableResourceNavigationUnit.start_ms,
                                ReadableResourceNavigationUnit.sort_order,
                            ),
                            ReadableResourceNavigationUnit.id,
                        )
                    )
                    .label("position"),
                )
                .join(
                    LibraryResourceAsset,
                    LibraryResourceAsset.id == ReadableResourceNavigationUnit.asset_id,
                )
                .where(ReadableResourceNavigationUnit.id.in_(ready_units))
                .cte("ranked_audio_units")
            )
            self._session.execute(
                update(ReadableResourceNavigationUnit)
                .where(ReadableResourceNavigationUnit.id == ranked.c.unit_id)
                .values(sort_order=-ranked.c.position)
                .execution_options(synchronize_session=False)
            )
            self._session.execute(
                update(ReadableResourceNavigationUnit)
                .where(ReadableResourceNavigationUnit.id.in_(ready_units))
                .values(sort_order=-ReadableResourceNavigationUnit.sort_order - 1)
                .execution_options(synchronize_session=False)
            )

        resource_metadata = self._session.get(
            LibraryReadableResourceMetadata, resource_id
        )
        if resource_metadata is None:
            raise LookupError(resource_id)
        resource_metadata.track_count = track_count
        resource_metadata.duration_ms = (
            total_duration if track_count and durations_complete else None
        )
        resource_metadata.chapter_count = chapter_count
        self._session.flush()

    def replace_navigation_units(
        self,
        *,
        resource_id: str,
        asset_id: str,
        units: Sequence[ResourceNavigationUnitInput],
    ) -> None:
        self._session.execute(
            delete(ReadableResourceNavigationUnit).where(
                ReadableResourceNavigationUnit.resource_id == resource_id,
                ReadableResourceNavigationUnit.asset_id == asset_id,
            )
        )
        if not units:
            return
        current_max = self._session.scalar(
            select(func.max(ReadableResourceNavigationUnit.sort_order)).where(
                ReadableResourceNavigationUnit.resource_id == resource_id
            )
        )
        base_sort_order = 0 if current_max is None else int(current_max) + 1
        for offset in range(0, len(units), self._NAVIGATION_INSERT_BATCH_SIZE):
            batch = units[offset : offset + self._NAVIGATION_INSERT_BATCH_SIZE]
            self._session.execute(
                insert(ReadableResourceNavigationUnit).values(
                    [
                        {
                            "id": import_row_id(),
                            "resource_id": resource_id,
                            "asset_id": asset_id,
                            "unit_type": unit.unit_type,
                            "title": unit.title,
                            "href": unit.href,
                            "media_type": unit.media_type,
                            "sort_order": base_sort_order + unit.sort_order,
                            "width": unit.width,
                            "height": unit.height,
                            "size": unit.size,
                            "start_ms": unit.start_ms,
                            "end_ms": unit.end_ms,
                            "duration_ms": unit.duration_ms,
                            "metadata_json": "{}",
                        }
                        for unit in batch
                    ]
                )
            )
            # Fifteen values per row keep each statement below 900 parameters.

    def find_outermost_directory_resource(
        self,
        library_id: str,
        relative_path: str,
    ) -> ReadableResourceRecord | None:
        parts = relative_path.split("/")
        candidates: list[str] = []
        for index in range(1, len(parts)):
            candidates.append("/".join(parts[:index]))
        if not candidates:
            return None
        path_keys = [SourceNodeRelativePath(path).path_key for path in candidates]
        nodes = self._session.scalars(
            select(LibrarySourceNode).where(
                LibrarySourceNode.library_id == library_id,
                LibrarySourceNode.path_key.in_(path_keys),
                LibrarySourceNode.physical_kind == "DIRECTORY",
            )
        ).all()
        by_path = {node.relative_path: node for node in nodes}
        candidate_node = self._session.scalar(
            select(LibrarySourceNode).where(
                LibrarySourceNode.library_id == library_id,
                LibrarySourceNode.path_key
                == SourceNodeRelativePath(relative_path).path_key,
            )
        )
        for path in candidates:
            node = by_path.get(path)
            if node is None:
                continue
            resource = self.get_resource_by_source_node(node.id)
            if resource is None:
                continue
            if (
                resource.adapter_id == "audiobook-directory"
                and candidate_node is not None
                and not audiobook_resource_owns_path(
                    resource_anchor=SourceNodeRelativePath(node.relative_path),
                    candidate_path=SourceNodeRelativePath(relative_path),
                    candidate_kind=SourceNodePhysicalKind(candidate_node.physical_kind),
                )
            ):
                continue
            if resource is not None:
                return resource
        return None

    def delete_library_overlay_rows(self, library_id: str) -> None:
        self._session.execute(
            delete(LibrarySourceNode).where(LibrarySourceNode.library_id == library_id)
        )
        self._session.flush()

    def delete_assets_for_source_nodes(
        self, source_node_ids: Sequence[str]
    ) -> tuple[str, ...]:
        if not source_node_ids:
            return ()
        rows = self._session.scalars(
            select(LibraryResourceAsset).where(
                LibraryResourceAsset.source_node_id.in_(tuple(source_node_ids))
            )
        ).all()
        resource_ids = tuple({row.resource_id for row in rows})
        navigation = SqlAlchemyLibraryNavigationProjection(self._session)
        for row in rows:
            navigation.invalidate_asset(
                resource_id=row.resource_id,
                asset_id=row.id,
            )
        self._session.execute(
            delete(LibraryResourceAsset).where(
                LibraryResourceAsset.source_node_id.in_(tuple(source_node_ids))
            )
        )
        self._session.flush()
        return resource_ids

    def reevaluate_ready_after_asset_loss(self, resource_ids: Sequence[str]) -> None:
        for resource_id in resource_ids:
            resource = self.get_resource(resource_id)
            if resource is None:
                continue
            if self.count_ready_assets(resource_id) < 1:
                self.mark_resource_failed(resource_id)

    def _to_resource(self, row: LibraryReadableResource) -> ReadableResourceRecord:
        return ReadableResourceRecord(
            id=row.id,
            library_id=row.library_id,
            book_id=row.book_id,
            source_node_id=row.source_node_id,
            adapter_id=row.adapter_id,
            adapter_version=row.adapter_version,
            format=row.format,
            scan_context_version=row.scan_context_version,
            enablement_state=ResourceEnablementState(row.enablement_state),
            import_state=ResourceImportState(row.import_state),
        )
