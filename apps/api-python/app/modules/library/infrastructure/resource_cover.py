"""Persistence and publication adapters for Resource covers."""

from __future__ import annotations

import logging
import os
from datetime import datetime
from pathlib import Path
from uuid import uuid4

from PIL import Image, UnidentifiedImageError
from sqlalchemy.orm import Session

from app.core.exception_diagnostics import capture_exception, record_exception
from app.models import LibraryReadableResourceMetadata
from app.modules.library.application.metadata_ownership import protect_fields
from app.modules.library.application.resource_cover import (
    MAX_RESOURCE_COVER_BYTES,
    InvalidResourceCover,
    PreparedResourceCover,
    PublishedResourceCover,
    ResourceCoverPort,
    ResourceCoverPublicationPort,
)

_IMAGE_SUFFIXES = {"JPEG": ".jpg", "PNG": ".png", "WEBP": ".webp"}


class SqlAlchemyResourceCover(ResourceCoverPort):
    """Persist Resource cover state without committing the caller transaction."""

    def __init__(self, db: Session) -> None:
        self._db = db

    def current_cover_path(self, *, resource_id: str) -> str | None:
        metadata = self._db.get(LibraryReadableResourceMetadata, resource_id)
        return metadata.cover_path if metadata is not None else None

    def mark_ready(self, *, resource_id: str, cover_path: str, now: datetime) -> None:
        metadata = self._db.get(LibraryReadableResourceMetadata, resource_id)
        if metadata is None:
            raise LookupError(resource_id)
        metadata.protected_fields = protect_fields(
            metadata.protected_fields, ("cover_path",)
        )
        metadata.cover_path = cover_path
        metadata.cover_status = "READY"
        metadata.updated_at = now


class FilesystemResourceCoverPublication(ResourceCoverPublicationPort):
    """Validated and recoverable publication under the Resource cover root."""

    def __init__(self, storage_root: Path) -> None:
        self._storage_root = storage_root.resolve()
        self._cover_root = self._storage_root / "covers" / "resources"

    def prepare(self, *, resource_id: str, content: bytes) -> PreparedResourceCover:
        if not resource_id or Path(resource_id).name != resource_id:
            raise InvalidResourceCover("invalid resource identifier")
        if not content or len(content) > MAX_RESOURCE_COVER_BYTES:
            raise InvalidResourceCover("resource cover exceeds the supported size")
        self._cover_root.mkdir(parents=True, exist_ok=True)
        temporary_path = self._cover_root / f".{resource_id}.{uuid4().hex}.part"
        try:
            temporary_path.write_bytes(content)
        except OSError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "library.resource_cover.stage_failed",
                error,
            )
            try:
                temporary_path.unlink(missing_ok=True)
            except OSError as cleanup_error:
                capture_exception(cleanup_error, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "library.resource_cover.cleanup_failed",
                    cleanup_error,
                )
            raise
        try:
            with Image.open(temporary_path) as image:
                image_format = str(image.format or "").upper()
                image.verify()
            suffix = _IMAGE_SUFFIXES.get(image_format)
            if suffix is None:
                raise InvalidResourceCover("resource cover is not a supported image")
        except Exception as exc:
            capture_exception(exc, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "library.resource_cover.validation_failed",
                exc,
            )
            try:
                temporary_path.unlink(missing_ok=True)
            except OSError as cleanup_error:
                capture_exception(cleanup_error, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "library.resource_cover.cleanup_failed",
                    cleanup_error,
                )
            if isinstance(
                exc,
                (
                    UnidentifiedImageError,
                    Image.DecompressionBombError,
                    InvalidResourceCover,
                ),
            ):
                raise InvalidResourceCover(
                    "resource cover could not be validated"
                ) from exc
            raise
        final_path = self._cover_root / f"{resource_id}{suffix}"
        return PreparedResourceCover(
            temporary_path=temporary_path,
            final_path=final_path,
            stored_path=final_path.relative_to(self._storage_root).as_posix(),
        )

    def publish(
        self,
        prepared: PreparedResourceCover,
        *,
        previous_stored_path: str | None,
    ) -> PublishedResourceCover:
        del previous_stored_path
        backup_path = None
        if prepared.final_path.exists():
            backup_path = prepared.final_path.with_name(
                f".{prepared.final_path.name}.{uuid4().hex}.backup"
            )
            os.replace(prepared.final_path, backup_path)
        try:
            os.replace(prepared.temporary_path, prepared.final_path)
        except OSError as _caught_error:
            capture_exception(_caught_error)
            if backup_path is not None and backup_path.exists():
                os.replace(backup_path, prepared.final_path)
            prepared.temporary_path.unlink(missing_ok=True)
            raise
        return PublishedResourceCover(prepared=prepared, backup_path=backup_path)

    def revert(self, published: PublishedResourceCover) -> None:
        published.prepared.final_path.unlink(missing_ok=True)
        if published.backup_path is not None and published.backup_path.exists():
            os.replace(published.backup_path, published.prepared.final_path)

    def complete(
        self,
        published: PublishedResourceCover,
        *,
        previous_stored_path: str | None,
    ) -> None:
        if published.backup_path is not None:
            published.backup_path.unlink(missing_ok=True)
        if (
            previous_stored_path
            and previous_stored_path != published.prepared.stored_path
        ):
            self._remove(previous_stored_path)

    def _remove(self, stored_path: str) -> None:
        candidate = (self._storage_root / stored_path).resolve()
        try:
            candidate.relative_to(self._cover_root.resolve())
        except ValueError as _caught_error:
            # diagnostics-control-flow: Relative-path containment probe rejects an out-of-root optional cover.
            capture_exception(_caught_error)
            return
        candidate.unlink(missing_ok=True)


__all__ = ["FilesystemResourceCoverPublication", "SqlAlchemyResourceCover"]
