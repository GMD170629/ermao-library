"""Typed Book metadata snapshots, bounded source reads and guarded writes."""

import json
import logging
from collections.abc import Callable
from dataclasses import replace
from datetime import UTC, datetime
from pathlib import Path
from typing import Protocol

from sqlalchemy import case, func, literal, select, update
from sqlalchemy.orm import Session

from app.contracts.bibliographic_identity import has_bibliographic_value
from app.contracts.library_layout import LibraryOrganizationMode
from app.contracts.local_metadata import filename_source_order
from app.contracts.local_metadata_snapshot import (
    LocalMetadataObservation,
    decode_observations,
    merge_observations,
)
from app.core.exception_diagnostics import capture_exception, record_exception
from app.core.time import TimestampMilliseconds
from app.infrastructure.local_metadata_policy import SqlAlchemyLocalMetadataPriority
from app.models import (
    Library,
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibrarySourceNode,
    LibrarySourceNodeMetadata,
)
from app.modules.library.application.facet_sync import (
    BookFacetProjection,
    prepare_book_facet,
)
from app.modules.library.application.imported_book_metadata import (
    IdentifiedBookMetadata,
    ImportedBookSnapshot,
)
from app.modules.library.application.metadata_ownership import protected_fields
from app.modules.library.domain.facets import normalize_facet_name, parse_tag_names
from app.modules.library.infrastructure.book_covers import (
    effective_book_cover_exists,
    first_readable_resource_query,
)
from app.modules.library.infrastructure.facet_sync import (
    execute_book_facet_write,
    load_book_facet_projections,
    prepare_book_facet_write,
)
from app.modules.library.infrastructure.local_cover_validation import valid_local_cover
from app.modules.media.public import CoverUrlResolver
from app.modules.metadata.public import (
    LocalMetadataCandidate,
    metadata_from_source_name,
    resolve_local_metadata,
)


class BookSidecarReader(Protocol):
    def __call__(
        self, source: Path, /, *, directory: bool
    ) -> LocalMetadataCandidate | None: ...


class SqlAlchemyImportedBookMetadata:
    def __init__(
        self,
        db: Session,
        source_reader: BookSidecarReader,
        idle_check: Callable[[str], bool],
        resolve_cover_path: Callable[[str | None], Path | None],
        cover_url_resolver: CoverUrlResolver,
    ) -> None:
        self._db = db
        self._cover_url_resolver = cover_url_resolver
        self._read_sidecar = source_reader
        self._idle_check = idle_check
        self._resolve_cover_path = resolve_cover_path
        self._priority = SqlAlchemyLocalMetadataPriority(db)

    def _sole_resource_observations(
        self, book_id: str
    ) -> tuple[LocalMetadataObservation, ...]:
        # Even failed enabled volumes count when deciding whether the book
        # may inherit its sole resource's observations.
        resources = self._db.scalars(
            select(LibraryReadableResource.id)
            .where(
                LibraryReadableResource.book_id == book_id,
                LibraryReadableResource.enablement_state == "ENABLED",
            )
            .limit(2)
        ).all()
        if len(resources) != 1:
            return ()
        asset = LibraryResourceAsset
        candidates = self._db.scalars(
            select(asset.local_metadata_candidates)
            .where(asset.resource_id == resources[0], asset.import_state == "READY")
            .order_by(
                asset.sequence_index.asc().nulls_last(),
                func.lower(asset.sort_key),
                asset.id,
            )
        )
        return tuple(item for raw in candidates for item in decode_observations(raw))

    def load(
        self, source_node_id: str, *, ignore_import_activity: bool = False
    ) -> ImportedBookSnapshot | None:
        row = self._db.execute(
            select(
                LibraryBook.id.label("book_id"),
                LibrarySourceNode.relative_path,
                LibrarySourceNode.physical_kind,
                Library.root_path,
                Library.organization_mode,
                Library.filename_template,
            )
            .select_from(LibraryBook)
            .join(LibraryBookMetadata)
            .join(LibrarySourceNode, LibrarySourceNode.id == LibraryBook.source_node_id)
            .join(Library, Library.id == LibraryBook.library_id)
            .where(
                Library.deletion_requested_at.is_(None),
                LibraryBook.source_node_id == source_node_id,
                LibraryBookMetadata.metadata_pending.is_(True),
            )
        ).one_or_none()
        if row is None or (
            not ignore_import_activity and not self._idle_check(row.book_id)
        ):
            return None
        observations = self._sole_resource_observations(row.book_id)
        cover = self._db.scalar(
            select(LibraryReadableResourceMetadata.cover_path).where(
                LibraryReadableResourceMetadata.resource_id
                == first_readable_resource_query(row.book_id).scalar_subquery(),
                LibraryReadableResourceMetadata.cover_status == "READY",
            )
        )
        model = LibraryBookMetadata
        metadata = self._db.execute(
            update(model)
            .where(model.book_id == row.book_id, model.metadata_pending.is_(True))
            .values(
                metadata_state="RUNNING",
                updated_at=case(
                    (model.metadata_state == "RUNNING", model.updated_at),
                    else_=literal(datetime.now(UTC), type_=TimestampMilliseconds()),
                ),
            )
            .returning(
                model.import_revision,
                model.protected_fields,
                model.cover_path,
                model.updated_at,
                (
                    effective_book_cover_exists(model.book_id)
                    & (func.json_array_length(model.external_entries) > 0)
                ).label("linked_cover_ready"),
            )
        ).one_or_none()
        if metadata is None:
            return None
        return ImportedBookSnapshot(
            row.book_id,
            source_node_id,
            metadata.import_revision,
            metadata.protected_fields,
            row.root_path,
            row.relative_path,
            row.physical_kind == "DIRECTORY",
            self._priority.load(),
            observations,
            cover,
            metadata.cover_path,
            "cover_path" in protected_fields(metadata.protected_fields),
            metadata.updated_at,
            LibraryOrganizationMode(row.organization_mode),
            row.filename_template,
            linked_cover_ready=metadata.linked_cover_ready,
        )

    def inspect(self, snapshot: ImportedBookSnapshot) -> IdentifiedBookMetadata:
        keep_cover = bool(
            snapshot.linked_cover_ready
            and not snapshot.cover_protected
            and self._cover_url_resolver("/cover", snapshot.previous_cover_path)
        )
        if keep_cover:
            snapshot = replace(snapshot, cover_protected=True)
        root = Path(snapshot.root_path).resolve()
        source = (root / snapshot.relative_path).resolve()
        source.relative_to(root)
        sidecar = self._read_sidecar(source, directory=snapshot.is_directory)
        # The Book owns its anchor. Only inherit non-path observations from
        # the sole resource, with the anchor's own OPF taking precedence.
        observations = tuple(
            item for item in snapshot.observations if item.source != "PATH"
        )
        if sidecar is not None:
            observations = (
                LocalMetadataObservation("SIDECAR_OPF", sidecar.metadata),
                *observations,
            )
        grouped = merge_observations(observations)
        grouped["PATH"] = metadata_from_source_name(
            Path(snapshot.relative_path).name,
            is_directory=snapshot.is_directory,
            template=snapshot.filename_template,
        )
        if snapshot.organization_mode is LibraryOrganizationMode.FLAT:
            # Local parsers retain the full publication title as volume_title
            # when they promote a series name or strip a volume suffix.
            grouped = {
                kind: replace(metadata, title=metadata.volume_title or metadata.title)
                if kind != "PATH"
                else metadata
                for kind, metadata in grouped.items()
            }
        candidates = tuple(
            LocalMetadataCandidate(
                source=kind,
                metadata=grouped[kind],
                cover=self._candidate_cover(snapshot, kind, sidecar),
            )
            for kind in snapshot.priority
            if kind in grouped
        )
        result = resolve_local_metadata(
            candidates,
            filename_source_order(snapshot.priority, snapshot.filename_template),
        )
        cover = valid_local_cover(result.cover)
        if cover is None and not snapshot.cover_protected:
            cover = self._read_cover(snapshot.resource_cover_path)
        return IdentifiedBookMetadata(
            result.metadata, cover, keep_existing_cover=keep_cover
        )

    def _candidate_cover(
        self,
        snapshot: ImportedBookSnapshot,
        kind: str,
        sidecar: LocalMetadataCandidate | None,
    ) -> bytes | None:
        if snapshot.cover_protected:
            return None
        if kind == "SIDECAR_OPF" and sidecar is not None:
            cover = valid_local_cover(sidecar.cover)
            if cover is not None:
                return cover
        for observation in snapshot.observations:
            if observation.source == kind and observation.cover_path:
                cover = self._read_cover(observation.cover_path)
                if cover is not None:
                    return cover
        return None

    def _read_cover(self, stored_path: str | None) -> bytes | None:
        if not self._cover_url_resolver("/cover", stored_path):
            return None
        path = self._resolve_cover_path(stored_path)
        if path is None:
            return None
        try:
            with path.open("rb") as stream:
                content = stream.read(10 * 1024 * 1024 + 1)
            return valid_local_cover(content)
        except OSError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "modules.library.infrastructure.imported_book_metadata._read_cover.failed",
                error,
            )
            return None

    def still_current(
        self, snapshot: ImportedBookSnapshot, *, ignore_import_activity: bool = False
    ) -> bool:
        self._db.expire_all()
        current = self._db.scalar(
            select(LibraryBookMetadata.book_id)
            .join(LibraryBook, LibraryBook.id == LibraryBookMetadata.book_id)
            .join(Library, Library.id == LibraryBook.library_id)
            .where(
                LibraryBookMetadata.book_id == snapshot.book_id,
                LibraryBookMetadata.metadata_pending.is_(True),
                LibraryBookMetadata.import_revision == snapshot.revision,
                LibraryBookMetadata.protected_fields == snapshot.protected_fields,
                LibraryBookMetadata.updated_at == snapshot.metadata_updated_at,
                Library.filename_template == snapshot.filename_template,
            )
        )
        return bool(
            current is not None
            and self._priority.load() == snapshot.priority
            and (ignore_import_activity or self._idle_check(snapshot.book_id))
        )

    def apply(
        self,
        snapshot: ImportedBookSnapshot,
        result: IdentifiedBookMetadata,
        cover_path: str | None,
    ) -> None:
        metadata = self._db.get(LibraryBookMetadata, snapshot.book_id)
        if metadata is None:
            raise LookupError(snapshot.book_id)
        protected = protected_fields(metadata.protected_fields)
        if snapshot.filename_only:
            # This refresh owns only the name-based fields. Keep enrichment
            # even when an earlier automatic lookup did not mark it manual.
            protected = protected.union(
                {"description", "series_name", "series_index", "cover_path", "tags"}
            )
            if (
                metadata.author
                and metadata.author
                != metadata_from_source_name(
                    Path(snapshot.relative_path).name,
                    is_directory=snapshot.is_directory,
                ).author
            ):
                protected = protected.union({"author"})
        title = result.metadata.title or (
            Path(snapshot.relative_path).name
            if snapshot.is_directory
            else Path(snapshot.relative_path).stem
        )
        values = {
            "title": title,
            "author": result.metadata.author,
            "description": result.metadata.description,
            "series_name": result.metadata.series_name,
            "series_index": result.metadata.series_index,
        }
        # Local identification also runs on manual queueing. Preserve populated
        # fields for this pass without turning automatic matches into manual locks.
        tags_source = json.dumps(result.metadata.subjects, ensure_ascii=False)
        if metadata.external_entries or "tags" in protected:
            existing_tags = load_book_facet_projections(self._db, (snapshot.book_id,))[
                0
            ].tags_source
            if "tags" in protected or parse_tag_names(existing_tags):
                protected = protected.union({"tags"})
                tags_source = existing_tags
        if metadata.external_entries:
            protected = protected.union(
                field
                for field in values
                if has_bibliographic_value(field, getattr(metadata, field))
            )
            if result.keep_existing_cover:
                protected = protected.union({"cover_path"})
        replaced = (values.keys() | {"tags"}) - protected
        if replaced:
            generated = set(json.loads(metadata.generated_fields or "[]"))
            metadata.generated_fields = json.dumps(sorted(generated - replaced))
        for field, value in values.items():
            if field in replaced:
                setattr(metadata, field, value)
        metadata.normalized_title = normalize_facet_name(metadata.title)
        metadata.normalized_author = (
            normalize_facet_name(metadata.author) if metadata.author else None
        )
        if "cover_path" not in protected:
            metadata.cover_path = cover_path
            metadata.cover_status = "READY" if cover_path else "PENDING"
            node = self._db.get(LibrarySourceNodeMetadata, snapshot.source_node_id)
            if node is None:
                node = LibrarySourceNodeMetadata(source_node_id=snapshot.source_node_id)
                self._db.add(node)
            if "cover_path" not in protected_fields(node.protected_fields):
                node.cover_path = cover_path
                node.cover_status = metadata.cover_status
        metadata.processed_revision = snapshot.revision
        metadata.metadata_pending = False
        metadata.metadata_state = "COMPLETED"
        self._db.flush()
        projection = BookFacetProjection(
            book_id=snapshot.book_id,
            author=metadata.author,
            tags_source=tags_source,
            series_name=metadata.series_name,
        )
        execute_book_facet_write(
            self._db,
            prepare_book_facet_write(
                (prepare_book_facet(projection),), now=datetime.now(UTC)
            ),
        )
