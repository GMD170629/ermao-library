"""SQLAlchemy adapter for the isolated Reader v5 progress aggregate."""

from __future__ import annotations

import json
from collections.abc import Iterable, Sequence
from datetime import datetime
from hashlib import sha256
from typing import Literal, cast

from sqlalchemy import case, delete, func, select, update
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session
from sqlalchemy.sql.elements import ColumnElement

from app.core.authorization import AuthorizationContext, resource_visibility_predicate
from app.core.exception_diagnostics import capture_exception
from app.models import LibraryBookMetadata, LibraryReadableResource
from app.models.common import cuid
from app.models.settings import ReaderBookPreference, ReaderPreference
from app.modules.reader.application.annotations import (
    AnnotationContent,
    AnnotationRecord,
    LibraryAnnotation,
)
from app.modules.reader.application.dto import (
    ReaderAccessScope,
    ReaderAssetDto,
    ReaderNavigationUnitDto,
    ReaderResourceContextDto,
    ReaderResourceDto,
)
from app.modules.reader.application.v5_dto import (
    ReaderV5BookmarkCollectionDto,
    ReaderV5BookmarkDto,
    ReaderV5ChapterDto,
    ReaderV5MutationDto,
    ReaderV5PageDto,
    ReaderV5PlaybackDto,
    ReaderV5PositionDto,
    ReaderV5PresentationDto,
    ReaderV5ProgressDto,
    ReaderV5ReadingStatusDto,
    ReaderV5StoredBookmarkDto,
)
from app.modules.reader.application.v5_locator import OpaqueLocator
from app.modules.reader.application.v5_position import ReaderV5StoredPosition
from app.modules.reader.infrastructure.persistence.models import (
    ReaderAnnotationV5,
    ReaderBookmarkV5,
    ReaderPreferenceFileV6,
    ReaderProgressMutationV5,
    ReaderResourceProgressV5,
    ReaderResourceReadingStatusV5,
)
from app.modules.reader.infrastructure.resource_catalog_repository import (
    SqlAlchemyReaderResourceCatalogRepository,
)


def decode_stored_presentation(presentation_json: str) -> ReaderV5PresentationDto:
    """Decode only the known, separately stored presentation projection.

    Locator bytes are stored in a separate column and are never passed through
    this decoder.
    """

    presentation = json.loads(presentation_json)
    if not isinstance(presentation, dict):
        raise TypeError("Stored Reader v5 presentation is not an object")

    raw_chapter = presentation["chapter"]
    chapter = (
        None
        if raw_chapter is None
        else ReaderV5ChapterDto(
            navigation_key=raw_chapter["navigationKey"],
            href=raw_chapter["href"],
            title=raw_chapter["title"],
            index=raw_chapter["index"],
        )
    )
    raw_page = presentation["page"]
    page = (
        None
        if raw_page is None
        else ReaderV5PageDto(number=raw_page["number"], total=raw_page["total"])
    )
    raw_playback = presentation["playback"]
    playback = (
        None
        if raw_playback is None
        else ReaderV5PlaybackDto(
            position_millis=raw_playback["positionMillis"],
            duration_millis=raw_playback["durationMillis"],
        )
    )
    return ReaderV5PresentationDto(
        display_percent=presentation["displayPercent"],
        total_progression=presentation["totalProgression"],
        current_href=presentation["currentHref"],
        chapter=chapter,
        page=page,
        playback=playback,
    )


def _position_dto(*, presentation_json: str, locator_json: str) -> ReaderV5PositionDto:
    return ReaderV5PositionDto(
        locator=OpaqueLocator.from_serialized(locator_json),
        presentation=decode_stored_presentation(presentation_json),
    )


def _progress_dto(progress: ReaderResourceProgressV5) -> ReaderV5ProgressDto:
    return ReaderV5ProgressDto(
        id=progress.id,
        user_id=progress.user_id,
        resource_id=progress.resource_id,
        client_id=progress.client_id,
        mutation_id=progress.mutation_id,
        revision=progress.revision,
        position=_position_dto(
            presentation_json=progress.presentation_json,
            locator_json=progress.locator_json,
        ),
        captured_at=progress.captured_at,
        received_at=progress.received_at,
        updated_at=progress.updated_at,
    )


def _mutation_dto(mutation: ReaderProgressMutationV5) -> ReaderV5MutationDto:
    return ReaderV5MutationDto(
        mutation_id=mutation.mutation_id,
        client_id=mutation.client_id,
        accepted_revision=mutation.accepted_revision,
        payload_hash=mutation.payload_hash,
        captured_at=mutation.captured_at,
        received_at=mutation.received_at,
    )


def _reading_status_dto(
    status: ReaderResourceReadingStatusV5,
) -> ReaderV5ReadingStatusDto:
    return ReaderV5ReadingStatusDto(
        resource_id=status.resource_id,
        status=cast(Literal["UNREAD", "FINISHED"], status.status),
        updated_at=status.updated_at,
    )


def _annotation_record(
    key: str, revision: int, mutation: str, note: str | None, anchor: str | None
) -> AnnotationRecord:
    if note is None:
        return AnnotationRecord(key, revision, mutation, None)
    if anchor is None:
        raise ValueError("Missing annotation anchor")
    fields = json.loads(anchor)
    return AnnotationRecord(
        key,
        revision,
        mutation,
        AnnotationContent(
            edition=fields["edition"],
            spine=fields["spine"],
            offset=fields["offset"],
            locator=OpaqueLocator.from_serialized(fields["locator"]),
            summary_json=note,
        ),
    )


def _bookmark_revision(row_ids: Iterable[str]) -> str:
    # Whole-set replacement issues new row IDs. The empty set also has a stable version.
    return sha256("\n".join(sorted(row_ids)).encode()).hexdigest()


def _bookmark_collection(
    rows: Sequence[ReaderBookmarkV5],
) -> ReaderV5BookmarkCollectionDto:
    return ReaderV5BookmarkCollectionDto(
        bookmarks=tuple(_bookmark_dto(row) for row in rows),
        revision=_bookmark_revision(row.id for row in rows),
    )


def _bookmark_dto(bookmark: ReaderBookmarkV5) -> ReaderV5BookmarkDto:
    return ReaderV5BookmarkDto(
        bookmark_id=bookmark.bookmark_id,
        position=_position_dto(
            presentation_json=bookmark.presentation_json,
            locator_json=bookmark.locator_json,
        ),
        label=bookmark.label,
        created_at=bookmark.bookmark_created_at,
    )


class SqlAlchemyReaderV5Repository:
    """V5 persistence composed with the version-neutral resource catalog."""

    def __init__(self, session: Session) -> None:
        self._session = session
        self._resources = SqlAlchemyReaderResourceCatalogRepository(session)

    def is_mutation_conflict(self, error: Exception) -> bool:
        return isinstance(error, IntegrityError)

    def get_visible_context(
        self, resource_id: str, access_scope: ReaderAccessScope
    ) -> ReaderResourceContextDto | None:
        return self._resources.get_visible_context(resource_id, access_scope)

    def list_visible_resources_for_book(
        self, book_id: str, access_scope: ReaderAccessScope
    ) -> list[ReaderResourceDto]:
        return self._resources.list_visible_resources_for_book(book_id, access_scope)

    def list_assets(self, resource_id: str) -> list[ReaderAssetDto]:
        return self._resources.list_assets(resource_id)

    def list_navigation_units(self, resource_id: str) -> list[ReaderNavigationUnitDto]:
        return self._resources.list_navigation_units(resource_id)

    def get_v5_progress(
        self, user_id: str, resource_id: str
    ) -> ReaderV5ProgressDto | None:
        progress = self._session.scalar(
            select(ReaderResourceProgressV5).where(
                ReaderResourceProgressV5.user_id == user_id,
                ReaderResourceProgressV5.resource_id == resource_id,
            )
        )
        return _progress_dto(progress) if progress is not None else None

    def list_v5_progresses(
        self, user_id: str, resource_ids: list[str]
    ) -> list[ReaderV5ProgressDto]:
        if not resource_ids:
            return []
        progresses = self._session.scalars(
            select(ReaderResourceProgressV5).where(
                ReaderResourceProgressV5.user_id == user_id,
                ReaderResourceProgressV5.resource_id.in_(resource_ids),
            )
        ).all()
        return [_progress_dto(progress) for progress in progresses]

    def get_v5_mutation(
        self, user_id: str, resource_id: str, mutation_id: str
    ) -> ReaderV5MutationDto | None:
        mutation = self._session.scalar(
            select(ReaderProgressMutationV5).where(
                ReaderProgressMutationV5.user_id == user_id,
                ReaderProgressMutationV5.resource_id == resource_id,
                ReaderProgressMutationV5.mutation_id == mutation_id,
            )
        )
        return _mutation_dto(mutation) if mutation is not None else None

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
    ) -> ReaderV5ProgressDto:
        presentation = stored_position.presentation
        chapter = presentation.chapter
        page = presentation.page
        playback = presentation.playback
        statement = (
            sqlite_insert(ReaderResourceProgressV5)
            .values(
                user_id=user_id,
                resource_id=resource_id,
                client_id=client_id,
                mutation_id=mutation_id,
                locator_json=stored_position.locator.serialized,
                presentation_json=stored_position.presentation_json,
                display_percent=presentation.display_percent,
                total_progression=presentation.total_progression,
                current_href=presentation.current_href,
                chapter_href=chapter.href if chapter is not None else None,
                chapter_title=chapter.title if chapter is not None else None,
                chapter_index=chapter.index if chapter is not None else None,
                page_number=page.number if page is not None else None,
                page_total=page.total if page is not None else None,
                playback_position_millis=(
                    playback.position_millis if playback is not None else None
                ),
                playback_duration_millis=(
                    playback.duration_millis if playback is not None else None
                ),
                captured_at=captured_at,
                received_at=received_at,
                updated_at=received_at,
                revision=1,
            )
            .on_conflict_do_update(
                index_elements=[
                    ReaderResourceProgressV5.user_id,
                    ReaderResourceProgressV5.resource_id,
                ],
                set_={
                    ReaderResourceProgressV5.client_id: client_id,
                    ReaderResourceProgressV5.mutation_id: mutation_id,
                    ReaderResourceProgressV5.locator_json: stored_position.locator.serialized,
                    ReaderResourceProgressV5.presentation_json: stored_position.presentation_json,
                    ReaderResourceProgressV5.display_percent: presentation.display_percent,
                    ReaderResourceProgressV5.total_progression: presentation.total_progression,
                    ReaderResourceProgressV5.current_href: presentation.current_href,
                    ReaderResourceProgressV5.chapter_href: chapter.href
                    if chapter is not None
                    else None,
                    ReaderResourceProgressV5.chapter_title: chapter.title
                    if chapter is not None
                    else None,
                    ReaderResourceProgressV5.chapter_index: chapter.index
                    if chapter is not None
                    else None,
                    ReaderResourceProgressV5.page_number: page.number
                    if page is not None
                    else None,
                    ReaderResourceProgressV5.page_total: page.total
                    if page is not None
                    else None,
                    ReaderResourceProgressV5.playback_position_millis: playback.position_millis
                    if playback is not None
                    else None,
                    ReaderResourceProgressV5.playback_duration_millis: playback.duration_millis
                    if playback is not None
                    else None,
                    ReaderResourceProgressV5.captured_at: captured_at,
                    ReaderResourceProgressV5.received_at: received_at,
                    ReaderResourceProgressV5.updated_at: received_at,
                    ReaderResourceProgressV5.revision: ReaderResourceProgressV5.revision
                    + 1,
                },
            )
            .returning(ReaderResourceProgressV5)
        )
        progress = self._session.scalar(statement)
        if progress is None:
            raise RuntimeError("Reader v5 progress upsert returned no row")
        self._session.add(
            ReaderProgressMutationV5(
                user_id=user_id,
                resource_id=resource_id,
                mutation_id=mutation_id,
                client_id=client_id,
                accepted_revision=progress.revision,
                payload_hash=payload_hash,
                captured_at=captured_at,
                received_at=received_at,
            )
        )
        return _progress_dto(progress)

    def get_v5_reading_status(
        self, user_id: str, resource_id: str
    ) -> ReaderV5ReadingStatusDto | None:
        status = self._session.scalar(
            select(ReaderResourceReadingStatusV5).where(
                ReaderResourceReadingStatusV5.user_id == user_id,
                ReaderResourceReadingStatusV5.resource_id == resource_id,
            )
        )
        if status is None:
            return None
        return _reading_status_dto(status)

    def set_v5_reading_status(
        self,
        *,
        user_id: str,
        resource_id: str,
        status: Literal["UNREAD", "FINISHED"],
        updated_at: datetime,
    ) -> ReaderV5ReadingStatusDto:
        statuses = self.set_v5_reading_statuses(
            user_id=user_id,
            resource_ids=(resource_id,),
            status=status,
            updated_at=updated_at,
        )
        if not statuses:
            raise RuntimeError("Reader v5 status upsert returned no row")
        return statuses[0]

    def set_v5_reading_statuses(
        self,
        *,
        user_id: str,
        resource_ids: Sequence[str],
        status: Literal["UNREAD", "FINISHED"],
        updated_at: datetime,
    ) -> list[ReaderV5ReadingStatusDto]:
        """Reset progress and set status for one actor's resources.

        Progress mutation receipts belong to the deleted snapshots, so they
        are removed in this same transaction.  Bookmarks and other actors'
        rows stay outside both predicates.
        """

        if status not in {"UNREAD", "FINISHED"}:
            raise ValueError("invalid Reader v5 reading status")
        normalized_ids = tuple(
            dict.fromkeys(str(resource_id) for resource_id in resource_ids)
        )
        if not normalized_ids:
            return []
        self._session.execute(
            delete(ReaderResourceProgressV5).where(
                ReaderResourceProgressV5.user_id == user_id,
                ReaderResourceProgressV5.resource_id.in_(normalized_ids),
            )
        )
        self._session.execute(
            delete(ReaderProgressMutationV5).where(
                ReaderProgressMutationV5.user_id == user_id,
                ReaderProgressMutationV5.resource_id.in_(normalized_ids),
            )
        )
        values = [
            {
                "id": cuid(),
                "user_id": user_id,
                "resource_id": resource_id,
                "status": status,
                "updated_at": updated_at,
            }
            for resource_id in normalized_ids
        ]
        self._session.execute(
            sqlite_insert(ReaderResourceReadingStatusV5)
            .values(values)
            .on_conflict_do_update(
                index_elements=[
                    ReaderResourceReadingStatusV5.user_id,
                    ReaderResourceReadingStatusV5.resource_id,
                ],
                set_={
                    ReaderResourceReadingStatusV5.status: status,
                    ReaderResourceReadingStatusV5.updated_at: updated_at,
                },
            )
        )
        rows = self._session.scalars(
            select(ReaderResourceReadingStatusV5)
            .where(
                ReaderResourceReadingStatusV5.user_id == user_id,
                ReaderResourceReadingStatusV5.resource_id.in_(normalized_ids),
            )
            .order_by(ReaderResourceReadingStatusV5.resource_id)
        ).all()
        if len(rows) != len(normalized_ids):
            raise RuntimeError("Reader v5 status upsert returned incomplete rows")
        return [_reading_status_dto(row) for row in rows]

    def clear_v5_reading_status(self, *, user_id: str, resource_id: str) -> None:
        self._session.execute(
            delete(ReaderResourceReadingStatusV5).where(
                ReaderResourceReadingStatusV5.user_id == user_id,
                ReaderResourceReadingStatusV5.resource_id == resource_id,
            )
        )

    def visible_reader_book(
        self, actor: AuthorizationContext, resource_id: str
    ) -> str | None:
        return self._session.scalar(
            select(LibraryReadableResource.book_id).where(
                LibraryReadableResource.id == resource_id,
                resource_visibility_predicate(actor),
            )
        )

    _device_prefix = "device-v6:"

    def preference_devices(self, user_id: str) -> list[tuple[str, str, datetime]]:
        row = ReaderPreference
        devices = self._session.execute(
            select(
                row.reader_type,
                func.json_extract(row.settings, "$.name"),
                row.updated_at,
            )
            .where(
                row.user_id == user_id, row.reader_type.startswith(self._device_prefix)
            )
            .order_by(row.updated_at.desc())
        )
        return [
            (key.removeprefix(self._device_prefix), name, updated)
            for key, name, updated in devices
        ]

    def device_settings(self, user_id: str, device_id: str) -> str | None:
        return self._session.scalar(
            select(ReaderPreference.settings).where(
                ReaderPreference.user_id == user_id,
                ReaderPreference.reader_type == self._device_prefix + device_id,
            )
        )

    def save_device_settings(
        self,
        user_id: str,
        device_id: str,
        payload: str,
        assets: set[str],
        now: datetime,
    ) -> list[str]:
        row = ReaderPreference
        insert = sqlite_insert(row).values(
            user_id=user_id,
            reader_type=self._device_prefix + device_id,
            settings=payload,
            updated_at=now,
        )
        self._session.execute(
            insert.on_conflict_do_update(
                index_elements=[row.user_id, row.reader_type],
                set_={row.settings: payload, row.updated_at: now},
                where=row.settings != payload,
            )
        )
        if not assets:
            return []
        entry = ReaderPreferenceFileV6
        existing = self._session.scalars(
            select(entry.asset_id).where(
                entry.user_id == user_id, entry.asset_id.in_(assets)
            )
        )
        return sorted(assets.difference(existing))

    def reader_preferences(
        self, user_id: str, book_id: str
    ) -> tuple[str | None, str | None]:
        account, book = ReaderPreference, ReaderBookPreference
        defaults = (
            select(account.settings)
            .where(account.user_id == user_id, account.reader_type == "reflowable-v6")
            .scalar_subquery()
        )
        overrides = (
            select(book.preferences)
            .where(
                book.user_id == user_id,
                book.book_id == book_id,
                book.schema_version == 6,
            )
            .scalar_subquery()
        )
        row = self._session.execute(select(defaults, overrides)).one()
        return row[0], row[1]

    def patch_reader_preferences(
        self,
        user_id: str,
        book_id: str,
        defaults: str | None,
        book: str | None,
        updated_at: datetime,
    ) -> None:
        # Merge only edited paths, atomically. The shortcut map is a single field,
        # so a removed key must not survive SQLite's recursive JSON merge.
        def merged(previous: ColumnElement[str], patch: str) -> ColumnElement[str]:
            if "epub.comfort.keys" in json.loads(patch):
                previous = func.json_remove(previous, '$."epub.comfort.keys"')
            return func.json_patch(previous, patch)

        if defaults is not None:
            account = ReaderPreference
            insert = sqlite_insert(account).values(
                user_id=user_id,
                reader_type="reflowable-v6",
                settings=func.json_patch("{}", defaults),
                updated_at=updated_at,
            )
            self._session.execute(
                insert.on_conflict_do_update(
                    index_elements=[account.user_id, account.reader_type],
                    set_={
                        account.settings: merged(account.settings.expression, defaults),
                        account.updated_at: updated_at,
                    },
                )
            )
        if book is not None:
            entry = ReaderBookPreference
            previous = case((entry.schema_version == 6, entry.preferences), else_="{}")
            insert = sqlite_insert(entry).values(
                user_id=user_id,
                book_id=book_id,
                schema_version=6,
                preferences=func.json_patch("{}", book),
                updated_at=updated_at,
            )
            self._session.execute(
                insert.on_conflict_do_update(
                    index_elements=[entry.user_id, entry.book_id],
                    set_={
                        entry.preferences: merged(previous, book),
                        entry.schema_version: 6,
                        entry.updated_at: updated_at,
                    },
                )
            )

    def reader_preference_file(self, user_id: str, asset_id: str) -> bytes | None:
        entry = ReaderPreferenceFileV6
        return self._session.scalar(
            select(entry.payload).where(
                entry.user_id == user_id,
                entry.asset_id == asset_id,
            )
        )

    def store_reader_preference_file(
        self, user_id: str, asset_id: str, payload: bytes
    ) -> None:
        self._session.execute(
            sqlite_insert(ReaderPreferenceFileV6)
            .values(user_id=user_id, asset_id=asset_id, payload=payload)
            .on_conflict_do_nothing()
        )

    def annotation_changes(
        self, user_id: str, resource_id: str, after: int
    ) -> list[AnnotationRecord]:
        entry = ReaderAnnotationV5
        rows = self._session.execute(
            select(
                entry.annotation_id,
                entry.revision,
                entry.mutation_id,
                entry.note_json,
                entry.locator_json,
            )
            .where(
                entry.user_id == user_id,
                entry.resource_id == resource_id,
                entry.revision > after,
            )
            .order_by(entry.revision)
        )
        return [_annotation_record(*row) for row in rows]

    def write_annotation(
        self, user_id: str, resource_id: str, change: AnnotationRecord
    ) -> AnnotationRecord | None:
        entry = ReaderAnnotationV5
        scope = (entry.user_id == user_id, entry.resource_id == resource_id)
        key = (*scope, entry.annotation_id == change.id)
        # Allocate in the write itself. Tombstones retain their revision and
        # an obsolete mutation can neither recreate nor undelete this ID.
        next_revision = (
            select(func.coalesce(func.max(entry.revision), 0) + 1)
            .where(*scope)
            .correlate(None)
            .scalar_subquery()
        )
        value = change.value
        anchor = (
            json.dumps(
                {
                    "edition": value.edition,
                    "spine": value.spine,
                    "offset": value.offset,
                    "locator": value.locator.serialized,
                },
                ensure_ascii=False,
                separators=(",", ":"),
            )
            if value
            else None
        )
        columns = (
            entry.annotation_id,
            entry.revision,
            entry.mutation_id,
            entry.note_json,
            entry.locator_json,
        )
        if change.revision == 0:
            operation = (
                sqlite_insert(entry)
                .values(
                    user_id=user_id,
                    resource_id=resource_id,
                    annotation_id=change.id,
                    revision=next_revision,
                    mutation_id=change.mutation_id,
                    note_json=value.summary_json if value else None,
                    locator_json=anchor,
                )
                .on_conflict_do_nothing(
                    index_elements=[
                        entry.user_id,
                        entry.resource_id,
                        entry.annotation_id,
                    ]
                )
                .returning(*columns)
            )
            row = self._session.execute(operation).one_or_none()
        else:
            row = self._session.execute(
                update(entry)
                .where(
                    *key,
                    entry.revision == change.revision,
                    entry.note_json.is_not(None),
                    entry.mutation_id != change.mutation_id,
                )
                .values(
                    revision=next_revision,
                    mutation_id=change.mutation_id,
                    note_json=value.summary_json if value else None,
                    locator_json=anchor,
                )
                .returning(*columns)
                .execution_options(synchronize_session=False)
            ).one_or_none()
        if row is None:
            row = self._session.execute(select(*columns).where(*key)).one_or_none()
        return _annotation_record(*row) if row is not None else None

    def library_annotations(
        self, actor: AuthorizationContext
    ) -> list[LibraryAnnotation]:
        entry, resource = ReaderAnnotationV5, LibraryReadableResource
        rows = self._session.execute(
            select(
                entry.annotation_id,
                resource.book_id,
                entry.resource_id,
                func.coalesce(LibraryBookMetadata.title, resource.book_id),
                entry.note_json,
            )
            .join(resource, resource.id == entry.resource_id)
            .outerjoin(
                LibraryBookMetadata, LibraryBookMetadata.book_id == resource.book_id
            )
            .where(
                entry.user_id == actor.user_id,
                entry.note_json.is_not(None),
                resource_visibility_predicate(actor),
            )
        )
        return [
            LibraryAnnotation(key, book, resource_id, title, note)
            for key, book, resource_id, title, note in rows
            if note is not None
        ]

    def list_v5_bookmarks(
        self, user_id: str, resource_id: str
    ) -> ReaderV5BookmarkCollectionDto:
        rows = self._session.execute(
            select(
                ReaderBookmarkV5.id,
                ReaderBookmarkV5.bookmark_id,
                ReaderBookmarkV5.presentation_json,
                ReaderBookmarkV5.locator_json,
                ReaderBookmarkV5.label,
                ReaderBookmarkV5.bookmark_created_at,
            )
            .where(
                ReaderBookmarkV5.user_id == user_id,
                ReaderBookmarkV5.resource_id == resource_id,
            )
            .order_by(
                ReaderBookmarkV5.bookmark_created_at,
                ReaderBookmarkV5.bookmark_id,
            )
        ).tuples()
        bookmarks: list[ReaderV5BookmarkDto] = []
        ids: list[str] = []
        for row_id, key, presentation, locator, label, created in rows:
            ids.append(row_id)
            try:
                bookmark = ReaderV5BookmarkDto(
                    bookmark_id=key,
                    position=_position_dto(
                        presentation_json=presentation, locator_json=locator
                    ),
                    label=label,
                    created_at=created,
                )
            except (KeyError, TypeError, ValueError) as error:
                # Ignore a row with an incompatible stored projection. A read
                # never repairs, converts or writes back a bookmark.
                capture_exception(error, level="debug")
                continue
            bookmarks.append(bookmark)
        return ReaderV5BookmarkCollectionDto(
            bookmarks=tuple(bookmarks), revision=_bookmark_revision(ids)
        )

    def replace_v5_bookmarks(
        self,
        *,
        user_id: str,
        resource_id: str,
        bookmarks: tuple[ReaderV5StoredBookmarkDto, ...],
        updated_at: datetime,
        expected_revisions: frozenset[str] | None,
    ) -> ReaderV5BookmarkCollectionDto | None:
        remove = delete(ReaderBookmarkV5).where(
            ReaderBookmarkV5.user_id == user_id,
            ReaderBookmarkV5.resource_id == resource_id,
        )
        if expected_revisions is None:
            self._session.execute(remove)
        else:
            # Compare the actual rows replaced by this write, without a SELECT/write race.
            prior_ids = self._session.scalars(
                remove.returning(ReaderBookmarkV5.id)
            ).all()
            if _bookmark_revision(prior_ids) not in expected_revisions:
                return None
        rows = [
            ReaderBookmarkV5(
                user_id=user_id,
                resource_id=resource_id,
                bookmark_id=bookmark.bookmark_id,
                locator_json=bookmark.stored_position.locator.serialized,
                presentation_json=bookmark.stored_position.presentation_json,
                label=bookmark.label,
                bookmark_created_at=bookmark.created_at,
                created_at=updated_at,
                updated_at=updated_at,
            )
            for bookmark in bookmarks
        ]
        self._session.add_all(rows)
        self._session.flush()
        rows.sort(key=lambda row: (row.bookmark_created_at, row.bookmark_id))
        return _bookmark_collection(rows)
