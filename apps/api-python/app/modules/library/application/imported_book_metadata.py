"""Identify a completed Book without re-running its asset imports."""

from collections.abc import Callable
from dataclasses import dataclass, replace
from datetime import datetime
from typing import Protocol

from app.contracts.library_layout import LibraryOrganizationMode
from app.contracts.local_metadata import LocalMetadataSource
from app.contracts.local_metadata_snapshot import LocalMetadataObservation
from app.contracts.publication_metadata import PublicationMetadata
from app.core.exception_diagnostics import capture_exception
from app.modules.library.application.resource_cover import ResourceCoverUnitOfWork
from app.modules.library.application.source_node_commands import (
    PreparedSourceNodeCover,
    SourceNodeCoverPublicationPort,
)


@dataclass(frozen=True, slots=True)
class ImportedBookSnapshot:
    book_id: str
    source_node_id: str
    revision: int
    protected_fields: str
    root_path: str
    relative_path: str
    is_directory: bool
    priority: tuple[LocalMetadataSource, ...]
    observations: tuple[LocalMetadataObservation, ...]
    resource_cover_path: str | None
    previous_cover_path: str | None
    cover_protected: bool
    metadata_updated_at: datetime | None = None
    organization_mode: LibraryOrganizationMode = LibraryOrganizationMode.VOLUMES
    filename_template: str | None = None
    filename_only: bool = False
    linked_cover_ready: bool = False


@dataclass(frozen=True, slots=True)
class IdentifiedBookMetadata:
    metadata: PublicationMetadata
    cover: bytes | None
    keep_existing_cover: bool = False


class ImportedBookMetadataPort(Protocol):
    def load(
        self, source_node_id: str, *, ignore_import_activity: bool = False
    ) -> ImportedBookSnapshot | None: ...
    def inspect(self, snapshot: ImportedBookSnapshot) -> IdentifiedBookMetadata: ...
    def still_current(
        self, snapshot: ImportedBookSnapshot, *, ignore_import_activity: bool = False
    ) -> bool: ...
    def apply(
        self,
        snapshot: ImportedBookSnapshot,
        result: IdentifiedBookMetadata,
        cover_path: str | None,
    ) -> None: ...


class _StaleIdentificationError(Exception):
    pass


class IdentifyImportedBook:
    def __init__(
        self,
        repository: ImportedBookMetadataPort,
        covers: SourceNodeCoverPublicationPort,
        unit_of_work: ResourceCoverUnitOfWork,
    ) -> None:
        self._repository = repository
        self._covers = covers
        self._uow = unit_of_work

    def execute(
        self,
        source_node_id: str,
        *,
        book_run_current: Callable[[], bool] | None = None,
        filename_only: bool = False,
    ) -> str:
        if book_run_current is not None and not book_run_current():
            return "stale"
        snapshot = self._claim_snapshot(
            source_node_id, ignore_import_activity=book_run_current is not None
        )
        if snapshot is None:
            return "stale"
        if filename_only:
            snapshot = replace(snapshot, filename_only=True, cover_protected=True)
        result = self._repository.inspect(snapshot)
        prepared = (
            self._covers.prepare(source_node_id=source_node_id, content=result.cover)
            if result.cover and not snapshot.cover_protected
            else None
        )
        return self._persist_identification(
            snapshot, result, prepared, book_run_current
        )

    def _claim_snapshot(
        self, source_node_id: str, *, ignore_import_activity: bool
    ) -> ImportedBookSnapshot | None:
        snapshot = self._repository.load(
            source_node_id, ignore_import_activity=ignore_import_activity
        )
        # Commit the RUNNING transition and release the writer before file inspection.
        self._uow.commit()
        return snapshot

    def _current(
        self,
        snapshot: ImportedBookSnapshot,
        book_run_current: Callable[[], bool] | None,
    ) -> bool:
        if book_run_current is not None and not book_run_current():
            return False
        return self._repository.still_current(
            snapshot, ignore_import_activity=book_run_current is not None
        )

    def _persist_identification(
        self,
        snapshot: ImportedBookSnapshot,
        result: IdentifiedBookMetadata,
        prepared: PreparedSourceNodeCover | None,
        book_run_current: Callable[[], bool] | None,
    ) -> str:
        published = None
        try:
            if prepared is not None:
                # Release the writer for file I/O, then recheck the task and
                # metadata in the transaction that saves the result.
                if not self._current(snapshot, book_run_current):
                    raise _StaleIdentificationError
                self._uow.rollback()
                published = self._covers.publish(
                    prepared, previous_stored_path=snapshot.previous_cover_path
                )
            if not self._current(snapshot, book_run_current):
                raise _StaleIdentificationError
            self._repository.apply(
                snapshot, result, prepared.stored_path if prepared else None
            )
            self._uow.commit()
        except Exception as error:
            capture_exception(error)
            self._uow.rollback()
            if published is not None:
                self._covers.revert(published)
            if isinstance(error, _StaleIdentificationError):
                return "stale"
            raise
        finally:
            if prepared is not None and published is None:
                self._covers.discard(prepared)
        if published is not None:
            self._covers.complete(
                published, previous_stored_path=snapshot.previous_cover_path
            )
        return "identified"
