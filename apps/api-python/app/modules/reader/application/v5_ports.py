"""Application ports for Reader v5 progress persistence."""

from __future__ import annotations

from collections.abc import Sequence
from datetime import datetime
from typing import Literal, Protocol

from app.core.authorization import AuthorizationContext
from app.modules.reader.application.annotations import AnnotationRepository
from app.modules.reader.application.dto import (
    ReaderAccessScope,
    ReaderAssetDto,
    ReaderNavigationUnitDto,
    ReaderResourceContextDto,
    ReaderResourceDto,
)
from app.modules.reader.application.v5_dto import (
    ReaderV5BookmarkCollectionDto,
    ReaderV5MutationDto,
    ReaderV5ProgressDto,
    ReaderV5ReadingStatusDto,
    ReaderV5StoredBookmarkDto,
)
from app.modules.reader.application.v5_position import ReaderV5StoredPosition


class ReaderV5Repository(AnnotationRepository, Protocol):
    def visible_reader_book(
        self, actor: AuthorizationContext, resource_id: str
    ) -> str | None: ...

    def preference_devices(self, user_id: str) -> list[tuple[str, str, datetime]]: ...

    def device_settings(self, user_id: str, device_id: str) -> str | None: ...

    def save_device_settings(
        self,
        user_id: str,
        device_id: str,
        payload: str,
        assets: set[str],
        now: datetime,
    ) -> list[str]: ...

    def reader_preferences(
        self, user_id: str, book_id: str
    ) -> tuple[str | None, str | None]: ...

    def patch_reader_preferences(
        self,
        user_id: str,
        book_id: str,
        defaults: str | None,
        book: str | None,
        updated_at: datetime,
    ) -> None: ...

    def reader_preference_file(self, user_id: str, asset_id: str) -> bytes | None: ...

    def store_reader_preference_file(
        self, user_id: str, asset_id: str, payload: bytes
    ) -> None: ...

    def is_mutation_conflict(self, error: Exception) -> bool: ...

    def get_visible_context(
        self, resource_id: str, access_scope: ReaderAccessScope
    ) -> ReaderResourceContextDto | None: ...

    def list_visible_resources_for_book(
        self, book_id: str, access_scope: ReaderAccessScope
    ) -> list[ReaderResourceDto]: ...

    def list_assets(self, resource_id: str) -> list[ReaderAssetDto]: ...

    def list_navigation_units(
        self, resource_id: str
    ) -> list[ReaderNavigationUnitDto]: ...

    def get_v5_progress(
        self, user_id: str, resource_id: str
    ) -> ReaderV5ProgressDto | None: ...

    def list_v5_progresses(
        self, user_id: str, resource_ids: list[str]
    ) -> list[ReaderV5ProgressDto]: ...

    def get_v5_mutation(
        self, user_id: str, resource_id: str, mutation_id: str
    ) -> ReaderV5MutationDto | None: ...

    def save_v5_progress(
        self,
        *,
        user_id: str,
        resource_id: str,
        client_id: str,
        mutation_id: str,
        payload_hash: str,
        stored_position: ReaderV5StoredPosition,
        captured_at: datetime,
        received_at: datetime,
        expected_revision: int | None = None,
        expected_mutation_id: str | None = None,
    ) -> ReaderV5ProgressDto | None: ...

    def get_v5_reading_status(
        self, user_id: str, resource_id: str
    ) -> ReaderV5ReadingStatusDto | None: ...

    def set_v5_reading_status(
        self,
        *,
        user_id: str,
        resource_id: str,
        status: Literal["UNREAD", "FINISHED"],
        updated_at: datetime,
    ) -> ReaderV5ReadingStatusDto: ...

    def set_v5_reading_statuses(
        self,
        *,
        user_id: str,
        resource_ids: Sequence[str],
        status: Literal["UNREAD", "FINISHED"],
        updated_at: datetime,
    ) -> list[ReaderV5ReadingStatusDto]: ...

    def clear_v5_reading_status(self, *, user_id: str, resource_id: str) -> None: ...

    def list_v5_bookmarks(
        self, user_id: str, resource_id: str
    ) -> ReaderV5BookmarkCollectionDto: ...

    def replace_v5_bookmarks(
        self,
        *,
        user_id: str,
        resource_id: str,
        bookmarks: tuple[ReaderV5StoredBookmarkDto, ...],
        updated_at: datetime,
        expected_revisions: frozenset[str] | None,
    ) -> ReaderV5BookmarkCollectionDto | None:
        """Return None for a stale collection. The caller must roll back."""
        ...
