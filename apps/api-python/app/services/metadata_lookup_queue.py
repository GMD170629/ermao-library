from __future__ import annotations

import json
import logging
import os
import threading
from collections.abc import Callable
from dataclasses import dataclass, replace
from datetime import datetime, timedelta
from pathlib import Path
from time import monotonic, time
from typing import Any, cast
from urllib.request import Request as UrlRequest
from uuid import uuid4

from sqlalchemy.exc import OperationalError
from sqlalchemy.orm import Session

from app.bootstrap.library import (
    PreparedBookFacetWrite,
    effective_book_cover_paths,
    execute_book_facet_write,
    load_book_facet_projections,
    prepare_book_facet_write,
)
from app.bootstrap.media import versioned_cover_url
from app.bootstrap.outbound_http import open_outbound as urlopen
from app.contracts.bibliographic_identity import has_bibliographic_value
from app.contracts.metadata_identity import ExternalEntry
from app.core.config import Settings
from app.core.database_errors import (
    is_database_busy_error,
    is_database_operation_timeout,
)
from app.core.exception_diagnostics import (
    capture_exception,
    exception_diagnostic_boundary,
    record_exception,
)
from app.core.i18n import configured_locale
from app.models.common import db_timestamp
from app.modules.imports.public import (
    UNKNOWN_AUTHOR,
    normalize_identity_part,
)
from app.modules.library.public import prepare_book_facet, protected_metadata_fields
from app.modules.metadata.application.commands import MetadataWriteTransaction
from app.modules.metadata.application.rate_limits import AutomaticMetadataRequestGate
from app.modules.metadata.application.writeback import (
    prepare_metadata_writeback_intents,
)
from app.modules.metadata.infrastructure import lookup_queue as lookup_persist
from app.modules.metadata.infrastructure import writeback_queue
from app.modules.metadata.infrastructure.generation import complete_missing_metadata
from app.modules.metadata.infrastructure.matching import (
    load_entry_details,
    match_metadata_candidates,
    prepare_matched_metadata,
)
from app.services.metadata_file_writeback import (
    maintain_metadata_writebacks,
    process_next_metadata_writeback,
    recover_interrupted_metadata_writebacks,
)
from app.services.metadata_provider_registry import (
    metadata_provider_registry,
    recognize_metadata_identity,
    search_with_metadata_provider,
)
from app.services.organize_service import (
    metadata_context_for_book,
)
from app.services.queue_runtime import QueueHeartbeatPump

LOGGER = logging.getLogger(__name__)
RETRY_DELAYS_SECONDS = (60, 300, 1800)
DATABASE_BUSY_RETRY_DELAYS_SECONDS = (0.25, 1.0)
STALE_RUNNING_MINUTES = lookup_persist.STALE_RUNNING_MINUTES
ORPHAN_COVER_PART_MAX_AGE_SECONDS = 24 * 60 * 60


class MetadataLookupRuleFailure(RuntimeError):
    """An observed lookup precondition failed without a lower exception."""


class MetadataLookupRetryLimitReached(RuntimeError):
    """The recorded lookup attempt count exhausted its configured retry budget."""


def _now() -> datetime:
    return db_timestamp()


def recover_stale_metadata_lookup_tasks(db: Session) -> int:
    now = _now()
    with MetadataWriteTransaction(db):
        recovered = lookup_persist.recover_stale_lookup_tasks(db, now=now)
    return recovered


def claim_next_metadata_lookup_task(
    db: Session, *, owner_id: str = "metadata-lookup-compat"
) -> dict[str, Any] | None:
    db.close()
    now = _now()
    lease_expires_at = now + timedelta(seconds=lookup_persist.LOOKUP_LEASE_SECONDS)
    with MetadataWriteTransaction(db):
        task = lookup_persist.claim_next_lookup_task(
            db,
            owner_id=owner_id,
            now=now,
            lease_expires_at=lease_expires_at,
            organize_job_ready=True,
        )
    return task


def _provider_order(task: dict[str, Any]) -> list[str]:
    try:
        parsed = json.loads(str(task.get("providerOrder") or "[]"))
    except json.JSONDecodeError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "services.metadata_lookup_queue._provider_order.failed",
            error,
        )
        parsed = []
    registered = metadata_provider_registry().ids()
    return [str(item) for item in parsed if str(item) in registered]


def _search_provider(
    db: Session,
    context: dict[str, Any],
    provider: str,
    query: str,
    automatic_request_gate: AutomaticMetadataRequestGate | None,
) -> dict[str, Any]:
    return search_with_metadata_provider(
        db,
        context,
        provider,
        query,
        force=False,
        use_cache=True,
        automatic_request_gate=automatic_request_gate,
    )


def _start_provider_execution(
    db: Session, task: dict[str, Any], provider: str
) -> str | None:
    execution_id = f"py_{uuid4().hex}"
    attempts = int(task.get("attempts") or 0) + 1
    now = _now()
    db.close()
    prepared = lookup_persist.prepare_provider_execution_start(
        task,
        provider,
        execution_id=execution_id,
        attempts=attempts,
        now=now,
    )
    task_id = str(task["id"])
    owner_id = task.get("leaseOwnerId")
    with MetadataWriteTransaction(db):
        if not lookup_persist.lock_active_lookup_task(db, task_id, owner_id=owner_id):
            return None
        persisted_id = lookup_persist.write_prepared_provider_execution(db, prepared)
    return persisted_id


def _finish_provider_execution(
    db: Session,
    execution_id: str | None,
    *,
    status: str,
    error: str | None = None,
) -> None:
    now = _now()
    db.close()
    prepared = lookup_persist.prepare_provider_execution_finish(
        execution_id,
        status=status,
        error=error,
        now=now,
    )
    with MetadataWriteTransaction(db):
        lookup_persist.write_prepared_provider_execution(db, prepared)


def _parse_tags(value: Any) -> list[str]:
    if isinstance(value, list):
        return [str(item).strip() for item in value if str(item).strip()]
    if isinstance(value, str):
        try:
            parsed = json.loads(value)
        except json.JSONDecodeError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "services.metadata_lookup_queue._parse_tags.failed",
                error,
            )
            return []
        return _parse_tags(parsed)
    return []


def _has_metadata_value(field: str, value: object) -> bool:
    if field == "tags":
        return bool(_parse_tags(value))
    return has_bibliographic_value(field, value)


def _local_cover_exists(
    db: Session, book: dict[str, Any], resource_id: str | None, settings: Settings
) -> bool:
    del resource_id
    book_id = str(book.get("id") or "").strip()
    return bool(
        versioned_cover_url(
            "/api/books/cover",
            effective_book_cover_paths(db, (book_id,)).get(book_id),
            settings,
        )
    )


@dataclass(frozen=True, slots=True)
class _PreparedRemoteCover:
    temporary_path: Path
    final_path: Path
    relative_final_path: str


def _cleanup_orphan_remote_cover_parts(
    target_dir: Path,
    *,
    book_id: str,
    current_time: float | None = None,
) -> int:
    cutoff = (time() if current_time is None else current_time) - (
        ORPHAN_COVER_PART_MAX_AGE_SECONDS
    )
    removed = 0
    for part_path in target_dir.glob(f".{book_id}-remote-*.part"):
        try:
            if part_path.stat().st_mtime > cutoff:
                continue
            part_path.unlink(missing_ok=True)
            removed += 1
        except OSError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "services.metadata_lookup_queue._cleanup_orphan_remote_cover_parts.failed",
                error,
            )
    return removed


def _validated_remote_cover_suffix(data: bytes) -> str:
    if data.startswith(b"\x89PNG\r\n\x1a\n"):
        return ".png"
    if data.startswith(b"\xff\xd8\xff"):
        return ".jpg"
    if data.startswith(b"RIFF") and data[8:12] == b"WEBP":
        return ".webp"
    raise ValueError("REMOTE_COVER_INVALID")


def _download_remote_cover(
    book_id: str, cover_url: str, settings: Settings
) -> _PreparedRemoteCover:
    if not cover_url.startswith(("http://", "https://")):
        raise ValueError("REMOTE_COVER_INVALID")
    request = UrlRequest(
        cover_url,
        headers={
            "Accept": "image/*",
            "User-Agent": "ShukuStarship/0.1 metadata-worker",
        },
    )
    with urlopen(request, timeout=20) as response:
        data = response.read(8 * 1024 * 1024 + 1)
    if len(data) > 8 * 1024 * 1024 or not data:
        raise ValueError("REMOTE_COVER_INVALID")
    suffix = _validated_remote_cover_suffix(data)
    target_dir = settings.resolved_storage_root / "covers"
    target_dir.mkdir(parents=True, exist_ok=True)
    _cleanup_orphan_remote_cover_parts(target_dir, book_id=book_id)
    final_path = target_dir / f"{book_id}-remote-{uuid4().hex}{suffix}"
    temporary_path = final_path.with_name(f".{final_path.name}.part")
    temporary_path.write_bytes(data)
    if temporary_path.stat().st_size != len(data):
        temporary_path.unlink(missing_ok=True)
        raise OSError("REMOTE_COVER_INVALID")
    return _PreparedRemoteCover(
        temporary_path=temporary_path,
        final_path=final_path,
        relative_final_path=str(final_path.relative_to(settings.resolved_storage_root)),
    )


def _publish_remote_cover(prepared: _PreparedRemoteCover) -> None:
    try:
        os.replace(prepared.temporary_path, prepared.final_path)
    except OSError as error:
        capture_exception(error, persist=False)
        record_exception(LOGGER, "metadata.cover_replace_failed", error)
        try:
            prepared.temporary_path.unlink(missing_ok=True)
        except OSError as cleanup_error:
            capture_exception(cleanup_error, persist=False)
            record_exception(LOGGER, "metadata.cover_cleanup_failed", cleanup_error)
        raise


def _discard_remote_cover(prepared: _PreparedRemoteCover | None) -> None:
    if prepared is not None:
        prepared.temporary_path.unlink(missing_ok=True)


@dataclass(frozen=True, slots=True)
class _PreparedCandidateApplication:
    book_id: str
    resource_id: str | None
    book_patch: dict[str, Any]
    organize_job_id: str | None
    organize_job_summary: str
    cover_error: str | None
    now: datetime
    facet_write: PreparedBookFacetWrite
    remote_cover: _PreparedRemoteCover | None
    applied: tuple[str, ...]

    @property
    def lookup_status(self) -> str:
        return "FAILED" if self.cover_error else "COMPLETED"

    @property
    def organize_job_status(self) -> str:
        return (
            "APPLIED" if self.applied and not self.cover_error else self.lookup_status
        )


def _prepare_candidate_application(
    db: Session,
    settings: Settings,
    task: dict[str, Any],
    provider: str,
    candidate: dict[str, Any],
    *,
    entries: tuple[ExternalEntry, ...] = (),
    fill_only: bool = False,
) -> _PreparedCandidateApplication:
    book = lookup_persist.get_book(db, str(task["bookId"]))
    if not book:
        raise ValueError("图书已不存在")
    facet_projections = load_book_facet_projections(db, (str(book["id"]),))
    if len(facet_projections) != 1:
        raise ValueError("WORK_FACET_PROJECTION_NOT_FOUND")
    resource_id = str(task.get("resourceId") or "") or None
    book["tags"] = facet_projections[0].tags_source
    prefer_local = fill_only or lookup_persist.prefer_local_metadata_enabled(db)
    english = configured_locale(db) == "en-US"
    local_cover_exists = _local_cover_exists(db, book, resource_id, settings)

    # End every projection read before parsing provider data, downloading a
    # cover or constructing the prepared SQL statements for the write phase.
    db.close()
    book_patch: dict[str, Any] = {}
    if entries:
        book_patch["externalEntries"] = [entry.payload() for entry in entries]
    applied: list[str] = []
    remote_cover: _PreparedRemoteCover | None = None
    cover_error: str | None = None

    candidate_title = str(candidate.get("title") or "").strip()
    candidate_author = str(candidate.get("author") or "").strip()
    current_title = str(book.get("title") or "").strip()
    current_author = str(book.get("author") or "").strip()
    if (
        candidate_title
        and candidate_title != current_title
        and (
            candidate.get("identity") is not None
            or not prefer_local
            or not current_title
        )
    ):
        book_patch["title"] = candidate_title
        applied.append("title")
    local_author_is_missing = not _has_metadata_value("author", current_author)
    if (
        candidate_author
        and candidate_author != current_author
        and (
            candidate.get("identity") is not None
            or not prefer_local
            or local_author_is_missing
        )
    ):
        book_patch["author"] = candidate_author
        applied.append("author")
    previous_generated = set(json.loads(str(book.get("generatedFields") or "[]")))
    generated = set(candidate.get("generatedFields") or [])

    def can_fill(field: str) -> bool:
        return (
            not prefer_local
            or (not fill_only and field in previous_generated)
            or not _has_metadata_value(field, book.get(field))
        )

    if can_fill("description") and _has_metadata_value(
        "description", candidate.get("description")
    ):
        book_patch["description"] = str(candidate["description"]).strip()
        applied.append("description")
    candidate_tags = _parse_tags(candidate.get("tags"))
    if candidate_tags and can_fill("tags"):
        book_patch["tags"] = json.dumps(
            list(dict.fromkeys(candidate_tags)), ensure_ascii=False
        )
        applied.append("tags")
    if (not prefer_local or not str(book.get("seriesName") or "").strip()) and str(
        candidate.get("seriesName") or ""
    ).strip():
        book_patch["seriesName"] = str(candidate["seriesName"]).strip()
        applied.append("seriesName")
    if (not prefer_local or book.get("seriesIndex") is None) and candidate.get(
        "seriesIndex"
    ) is not None:
        try:
            book_patch["seriesIndex"] = float(candidate["seriesIndex"])
            applied.append("seriesIndex")
        except (TypeError, ValueError) as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "services.metadata_lookup_queue._prepare_candidate_application.failed",
                error,
            )
    if (
        "cover_path"
        not in protected_metadata_fields(str(book.get("protectedFields") or "[]"))
        and (not prefer_local or not local_cover_exists)
        and str(candidate.get("coverUrl") or "").strip()
    ):
        try:
            remote_cover = _download_remote_cover(
                str(book["id"]), str(candidate["coverUrl"]).strip(), settings
            )
        except Exception as exc:  # noqa: BLE001 - keep other fields but report a failed lookup.
            capture_exception(exc, persist=False)
            record_exception(LOGGER, "metadata.remote_cover_failed", exc)
            cover_error = (
                "Cover download failed. Try recognizing the book again or upload a cover."
                if english
                else "封面下载失败，请重新识别或手动上传封面。"
            )
        else:
            book_patch.update(
                {
                    "coverPath": remote_cover.relative_final_path,
                    "coverStatus": "READY",
                }
            )
            applied.append("cover")

    protected = protected_metadata_fields(str(book.get("protectedFields") or "[]"))
    aliases = {
        "seriesName": "series_name",
        "seriesIndex": "series_index",
        "coverPath": "cover_path",
        "coverStatus": "cover_status",
    }
    book_patch = {
        key: value
        for key, value in book_patch.items()
        if aliases.get(key, key) not in protected
    }
    # Generated values only fill blanks, even when local-priority is disabled.
    for field in generated:
        if (
            _parse_tags(book.get(field))
            if field == "tags"
            else str(book.get(field) or "").strip()
        ):
            book_patch.pop(field, None)
    applied = [
        field
        for field in applied
        if aliases.get(field, field) not in protected
        and (field not in generated or field in book_patch)
    ]
    changed_generated = set(book_patch) & {"description", "tags"}
    book_patch["generatedFields"] = json.dumps(
        sorted(
            (previous_generated - changed_generated - protected)
            | (changed_generated & generated)
        )
    )

    if "title" in book_patch or "author" in book_patch:
        title = str(book_patch.get("title", book.get("title")) or "").strip()
        author = (
            str(book_patch.get("author", book.get("author")) or "").strip()
            or UNKNOWN_AUTHOR
        )
        book_patch.update(
            {
                "normalizedTitle": normalize_identity_part(title),
                "normalizedAuthor": normalize_identity_part(author),
            }
        )

    now = _now()
    if fill_only and not applied:
        book_patch = {}
    else:
        book_patch.update(
            {
                "metadataQuality": max(
                    int(book.get("metadataQuality") or 0), 85 if applied else 80
                ),
                "updatedAt": now,
            }
        )

    job_id = str(task.get("organizeJobId") or "") or None
    if english and fill_only:
        organize_job_summary = (
            f"Filled {len(applied)} missing metadata fields."
            if applied
            else "No missing fields could be filled."
        )
    elif fill_only:
        organize_job_summary = (
            f"已补全 {len(applied)} 项元数据"
            if applied
            else "关联条目没有可补全的元数据"
        )
    elif english:
        organize_job_summary = (
            f"Applied {len(applied)} metadata fields from {provider}."
            if applied
            else f"Matched the book on {provider}. No updates were needed."
        )
    else:
        organize_job_summary = (
            f"已从 {provider} 自动应用 {len(applied)} 项元数据"
            if applied
            else f"已从 {provider} 完成识别，现有元数据无需更新"
        )
    if cover_error:
        organize_job_summary = cover_error
    final_facet_projection = replace(
        facet_projections[0],
        author=(
            str(book_patch.get("author"))
            if book_patch.get("author") is not None
            else facet_projections[0].author
        ),
        tags_source=str(book_patch.get("tags", facet_projections[0].tags_source)),
        series_name=(
            str(book_patch.get("seriesName"))
            if book_patch.get("seriesName") is not None
            else facet_projections[0].series_name
        ),
    )
    facet_write = prepare_book_facet_write(
        (prepare_book_facet(final_facet_projection),),
        now=now,
    )
    return _PreparedCandidateApplication(
        book_id=str(book["id"]),
        resource_id=resource_id,
        book_patch=book_patch,
        organize_job_id=job_id,
        organize_job_summary=organize_job_summary,
        cover_error=cover_error,
        now=now,
        facet_write=facet_write,
        remote_cover=remote_cover,
        applied=tuple(applied),
    )


def _persist_candidate_application(
    db: Session,
    prepared: _PreparedCandidateApplication,
) -> None:
    lookup_persist.update_book(db, prepared.book_id, prepared.book_patch)
    if {"author", "tags", "seriesName"}.intersection(prepared.book_patch):
        execute_book_facet_write(db, prepared.facet_write)


def _compensate_remote_cover_publish_failure(
    db: Session,
    prepared: _PreparedCandidateApplication,
) -> None:
    remote_cover = prepared.remote_cover
    if remote_cover is None:
        return
    now = _now()
    with MetadataWriteTransaction(db):
        lookup_persist.clear_remote_cover_if_current(
            db,
            prepared.book_id,
            cover_path=remote_cover.relative_final_path,
            now=now,
        )


@dataclass(frozen=True, slots=True)
class _PreparedUnresolvedOrganizeUpdate:
    book_id: str | None
    organize_job_id: str | None
    message: str
    failed: bool
    now: datetime


def _prepare_unresolved_organize_update(
    db: Session, task: dict[str, Any], message: str, *, failed: bool, now: datetime
) -> _PreparedUnresolvedOrganizeUpdate:
    book = lookup_persist.get_book_organize_state(db, task.get("bookId"))
    db.close()
    already_organized = (
        bool((book or {}).get("organized"))
        or (book or {}).get("organizeStatus") == "APPLIED"
    )
    return _PreparedUnresolvedOrganizeUpdate(
        book_id=(
            str(task["bookId"])
            if book and not already_organized and task.get("bookId")
            else None
        ),
        organize_job_id=(
            str(task["organizeJobId"]) if task.get("organizeJobId") else None
        ),
        message=message,
        failed=failed,
        now=now,
    )


def _persist_unresolved_organize_update(
    db: Session, prepared: _PreparedUnresolvedOrganizeUpdate
) -> None:
    if prepared.book_id:
        lookup_persist.mark_book_reviewing(db, prepared.book_id, now=prepared.now)
    if prepared.organize_job_id:
        lookup_persist.finish_organize_job(
            db,
            prepared.organize_job_id,
            status="FAILED",
            summary=prepared.message,
            error_summary=prepared.message if prepared.failed else None,
            set_finished_at=True,
            only_if_not_cancelled=True,
            now=prepared.now,
        )


def _update_task(
    db: Session,
    task_id: str,
    *,
    updated_at: datetime,
    owner_id: str | None = None,
    **values: Any,
) -> bool:
    return lookup_persist.update_lookup_task(
        db,
        task_id,
        owner_id=owner_id,
        updated_at=updated_at,
        **values,
    )


def _finish_without_match(
    db: Session,
    task: dict[str, Any],
    status: str,
    message: str,
) -> None:
    if status in {"FAILED", "NO_PROVIDER"}:
        record_exception(
            LOGGER,
            "metadata.lookup_rule_failed",
            MetadataLookupRuleFailure(message),
        )
    finished_at = _now()
    unresolved = _prepare_unresolved_organize_update(
        db,
        task,
        message,
        failed=status == "FAILED",
        now=finished_at,
    )
    task_id = str(task["id"])
    owner_id = str(task.get("leaseOwnerId") or "") or None
    error_summary = message if status in {"FAILED", "NO_PROVIDER"} else None
    with MetadataWriteTransaction(db):
        _update_task(
            db,
            task_id,
            updated_at=finished_at,
            owner_id=owner_id,
            status=status,
            errorSummary=error_summary,
            nextAttemptAt=None,
            finishedAt=finished_at,
        )
        _persist_unresolved_organize_update(db, unresolved)


def _schedule_retry(
    db: Session,
    task: dict[str, Any],
    message: str,
    *,
    import_status: str | None = None,
) -> str:
    attempts = int(task.get("attempts") or 0) + 1
    now = _now()
    retry_exhausted = attempts > len(RETRY_DELAYS_SECONDS)
    if retry_exhausted:
        record_exception(
            LOGGER,
            "metadata.lookup_retry_limit_reached",
            MetadataLookupRetryLimitReached(
                f"Attempt {attempts} exhausted {len(RETRY_DELAYS_SECONDS)} scheduled retries; last observed result: {message}"
                + (
                    f"; upstream import state={import_status}"
                    if import_status is not None
                    else ""
                )
            ),
        )
    unresolved = (
        _prepare_unresolved_organize_update(
            db,
            task,
            message,
            failed=True,
            now=now,
        )
        if retry_exhausted
        else None
    )
    task_values: dict[str, Any] = (
        {
            "status": "FAILED",
            "attempts": attempts,
            "nextAttemptAt": None,
            "errorSummary": message,
            "finishedAt": now,
        }
        if retry_exhausted
        else {
            "status": "PENDING",
            "attempts": attempts,
            "nextAttemptAt": now
            + timedelta(seconds=RETRY_DELAYS_SECONDS[attempts - 1]),
            "errorSummary": message,
            "startedAt": None,
        }
    )
    task_id = str(task["id"])
    owner_id = str(task.get("leaseOwnerId") or "") or None
    organize_job_id = str(task.get("organizeJobId") or "") or None
    retry_summary = f"识别暂时失败，将进行第 {attempts + 1} 次尝试"
    db.close()
    with MetadataWriteTransaction(db):
        _update_task(
            db,
            task_id,
            updated_at=now,
            owner_id=owner_id,
            **task_values,
        )
        if unresolved is not None:
            _persist_unresolved_organize_update(db, unresolved)
        elif organize_job_id is not None:
            lookup_persist.mark_organize_job_retry_wait(
                db,
                organize_job_id,
                summary=retry_summary,
                error=message,
                now=now,
            )
    return "FAILED" if retry_exhausted else "PENDING"


@dataclass(frozen=True, slots=True)
class _LookupSelection:
    candidate: dict[str, Any]
    execution_id: str | None
    entries: tuple[ExternalEntry, ...] = ()
    missing: frozenset[str] | None = None


def _missing_book_fields(
    db: Session,
    settings: Settings,
    book: dict[str, Any],
) -> frozenset[str] | None:
    protected = protected_metadata_fields(str(book.get("protectedFields") or "[]"))
    projections = load_book_facet_projections(db, (str(book["id"]),))
    if not projections:
        return None
    values = {**book, "tags": projections[0].tags_source}
    missing = {
        key
        for key, column in (
            ("title", "title"),
            ("author", "author"),
            ("description", "description"),
            ("tags", "tags"),
            ("seriesName", "series_name"),
            ("seriesIndex", "series_index"),
        )
        if column not in protected and not _has_metadata_value(key, values.get(key))
    }
    if "cover_path" not in protected and not _local_cover_exists(
        db, book, None, settings
    ):
        missing.add("coverUrl")
    return frozenset(missing)


def _linked_selection(
    db: Session,
    settings: Settings,
    task: dict[str, Any],
    book: dict[str, Any],
    effective_request_gate: AutomaticMetadataRequestGate | None,
) -> _LookupSelection | str:
    """Read confirmed entries by ID, without invoking title search or identity inference."""
    missing = _missing_book_fields(db, settings, book)
    if missing is None:
        return "CANCELLED"
    entries = tuple(
        ExternalEntry(item["providerId"], item["externalId"])
        for item in book["externalEntries"]
    )
    order = _provider_order(task)
    pending = set(missing)
    selected: dict[str, Any] = {}
    selected_execution = None
    attempted = False
    failed = False
    task_id = str(task["id"])
    for source in dict.fromkeys(order):
        linked = [entry for entry in entries if entry.provider_id == source]
        if not linked:
            continue
        fields = metadata_provider_registry().require(source).manifest.fields
        for entry in linked:
            if not pending.intersection(fields):
                break
            if not lookup_persist.lookup_task_is_active(db, task_id):
                return "CANCELLED"
            execution = _start_provider_execution(db, task, source)
            if execution is None:
                return "CANCELLED"
            attempted = True
            try:
                details = load_entry_details(db, entry, effective_request_gate)
            except Exception as exc:  # noqa: BLE001 - another confirmed source may fill the gaps.
                capture_exception(exc, persist=False)
                record_exception(LOGGER, "metadata.entry_lookup_failed", exc)
                failed = True
                _finish_provider_execution(
                    db, execution, status="FAILED", error=str(exc)
                )
                continue
            if details is None:
                _finish_provider_execution(db, execution, status="SKIPPED")
                continue
            _finish_provider_execution(db, execution, status="COMPLETED")
            supplied = {
                key: details[key]
                for key in pending.intersection(fields)
                if _has_metadata_value(key, details.get(key))
            }
            series = book.get("seriesName") or selected.get("seriesName")
            if (
                series
                and details.get("seriesName")
                and normalize_identity_part(series)
                != normalize_identity_part(details["seriesName"])
            ):
                supplied.pop("seriesIndex", None)
            # Attribute a failed cover download to the source that supplied its URL.
            if (
                not selected
                or (supplied and pending == missing)
                or "coverUrl" in supplied
            ):
                selected.update(source=source, id=entry.external_id)
                selected_execution = execution
            selected.update(supplied)
            pending.difference_update(supplied)
        if not pending:
            break

    if not lookup_persist.lookup_task_is_active(db, task_id):
        return "CANCELLED"
    if not selected:
        if failed:
            message = (
                "Could not load the linked entry. Check the source or identify the book again."
                if configured_locale(db) == "en-US"
                else "无法读取关联条目，请检查数据源或重新识别。"
            )
            return _schedule_retry(db, task, message)
        if missing and (attempted or not any(e.provider_id in order for e in entries)):
            message = (
                "No linked source is available for this update. Check your metadata sources."
                if configured_locale(db) == "en-US"
                else "当前没有可用于补全的关联数据源，请检查元数据来源设置。"
            )
            _finish_without_match(db, task, "NO_PROVIDER", message)
            return "NO_PROVIDER"
        selected = {"source": entries[0].provider_id, "id": entries[0].external_id}
    return _LookupSelection(selected, selected_execution, missing=missing)


def _search_selection(
    db: Session,
    task: dict[str, Any],
    book: dict[str, Any],
    effective_request_gate: AutomaticMetadataRequestGate | None,
) -> _LookupSelection | str:
    context = metadata_context_for_book(db, str(book["id"]))
    if not context:
        _finish_without_match(
            db,
            task,
            "FAILED",
            "无法建立元数据查询上下文",
        )
        return "FAILED"
    identity_failure_message = (
        "AI title and author analysis failed"
        if configured_locale(db) == "en-US"
        else "AI 标题作者分析失败"
    )
    try:
        identity = recognize_metadata_identity(
            db,
            book_id=str(book["id"]),
            title=str(book.get("title") or ""),
            author=str(book.get("author") or "") or None,
        )
    except Exception as error:  # noqa: BLE001 - task failure retries without stale identity.
        capture_exception(error, persist=False)
        record_exception(LOGGER, "metadata.identity_failed", error)
        return _schedule_retry(db, task, identity_failure_message)
    if identity is not None:
        context = {
            **context,
            "book": {
                **context["book"],
                "title": identity.title or context["book"].get("title"),
                "author": identity.author,
            },
        }
    search_title = str(context["book"].get("title") or "")
    search_author = str(context["book"].get("author") or "")

    enabled_providers = 0
    errors: list[str] = []
    candidates: list[dict[str, Any]] = []
    executions: dict[str, str | None] = {}
    # AI identity is fallback only, never a source that short-circuits websites.
    for provider in (item for item in _provider_order(task) if item != "ai"):
        if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
            return "CANCELLED"
        execution_id = _start_provider_execution(db, task, provider)
        if execution_id is None:
            return "CANCELLED"
        executions[provider] = execution_id
        try:
            result = _search_provider(
                db, context, provider, search_title, effective_request_gate
            )
        except Exception as exc:  # noqa: BLE001 - contains one provider attempt.
            capture_exception(exc, persist=False)
            record_exception(LOGGER, "metadata.source_search_failed", exc)
            _finish_provider_execution(
                db, execution_id, status="FAILED", error=str(exc)
            )
            errors.append(f"{provider}: {exc}")
            continue
        if not result.get("enabled"):
            _finish_provider_execution(db, execution_id, status="SKIPPED")
            continue
        enabled_providers += 1
        raw = result.get("candidates", [])
        if isinstance(raw, list):
            candidates.extend(
                {**item, "source": provider}
                for item in raw[:10]
                if isinstance(item, dict) and item.get("id")
            )
        _finish_provider_execution(db, execution_id, status="COMPLETED")
    try:
        match = match_metadata_candidates(
            db,
            book_id=str(book["id"]),
            title=search_title,
            author=search_author,
            identity=identity,
            candidates=candidates,
        )
    except Exception as error:  # noqa: BLE001 - failed matching retries with original diagnosis.
        capture_exception(error, persist=False)
        record_exception(LOGGER, "metadata.match_failed", error)
        match_failure_message = (
            "AI source matching failed"
            if configured_locale(db) == "en-US"
            else "AI 条目对应判断失败"
        )
        return _schedule_retry(db, task, match_failure_message)
    final_identity = match.identity
    if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
        return "CANCELLED"
    candidate = (
        None
        if final_identity and (final_identity.needs_review or not final_identity.title)
        else prepare_matched_metadata(
            db, match, candidates, automatic_request_gate=effective_request_gate
        )
    )
    if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
        return "CANCELLED"
    if candidate:
        source = str(candidate["source"])
        execution_id = executions.get(source) or _start_provider_execution(
            db, task, source
        )
        if not execution_id:
            return "CANCELLED"
        return _LookupSelection(
            candidate, execution_id, match.external_entries(candidates)
        )
    if enabled_providers == 0 and not errors:
        if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
            return "CANCELLED"
        _finish_without_match(
            db,
            task,
            "NO_PROVIDER",
            "所有适用的元数据插件均未启用",
        )
        return "NO_PROVIDER"
    if errors:
        if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
            return "CANCELLED"
        _schedule_retry(db, task, "；".join(errors))
        refreshed_status = lookup_persist.get_lookup_task_status(db, str(task["id"]))
        return str(refreshed_status or "FAILED")
    if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
        return "CANCELLED"
    _finish_without_match(
        db,
        task,
        "NO_MATCH",
        "No confirmed matching entry"
        if configured_locale(db) == "en-US"
        else "未找到可确认的对应条目",
    )
    return "NO_MATCH"


def process_metadata_lookup_task(
    db: Session,
    settings: Settings,
    task: dict[str, Any],
    automatic_request_gate: AutomaticMetadataRequestGate | None = None,
) -> str:
    with exception_diagnostic_boundary(LOGGER, "metadata.task_failed"):
        try:
            import_status = lookup_persist.get_import_task_status(
                db, task.get("importTaskId")
            )
            if import_status is not None and import_status != "SUCCEEDED":
                return _schedule_retry(
                    db, task, "等待本地导入任务完成", import_status=import_status
                )
            book = lookup_persist.get_book(db, task.get("bookId"))
            if not book:
                _finish_without_match(db, task, "FAILED", "图书已不存在")
                return "FAILED"
            metadata_guard = lookup_persist.book_metadata_guard(db, str(book["id"]))
            if metadata_guard is not None and metadata_guard.metadata_pending:
                task_id = str(task["id"])
                now = _now()
                owner_id = str(task.get("leaseOwnerId") or "") or None
                db.close()
                with MetadataWriteTransaction(db):
                    _update_task(
                        db,
                        task_id,
                        updated_at=now,
                        owner_id=owner_id,
                        status="PENDING",
                        startedAt=None,
                        leaseOwnerId=None,
                        leaseExpiresAt=None,
                    )
                return "PENDING"
            if lookup_persist.local_identification_failed(db, str(book["id"])):
                _finish_without_match(
                    db, task, "FAILED", "本地元数据识别失败，请重试识别"
                )
                return "FAILED"
            automatic, rematch = lookup_persist.lookup_job_intent(db, task)
            gate = automatic_request_gate if automatic else None
            selection = (
                _linked_selection(db, settings, task, book, gate)
                if book.get("externalEntries") and not rematch
                else _search_selection(db, task, book, gate)
            )
            if isinstance(selection, str):
                return selection
            candidate = selection.candidate
            provider = str(candidate["source"])
            execution_id = selection.execution_id
            missing = selection.missing
            if missing is None or (
                execution_id
                and any(
                    field in missing
                    and not _has_metadata_value(field, candidate.get(field))
                    for field in ("description", "tags")
                )
            ):
                # A linked lookup may use the existing identity to generate missing text,
                # but must never write that identity back over the current book.
                if missing is not None:
                    candidate = {
                        "title": book["title"],
                        "author": book["author"],
                        **candidate,
                    }
                generated = complete_missing_metadata(
                    db, book_id=str(book["id"]), candidate=candidate, scope="book"
                )
                if generated:
                    candidate = generated
                if candidate.get("generationNeedsReview"):
                    candidate = {
                        **candidate,
                        **{
                            field: None
                            for field in cast(
                                list[str], candidate.get("generatedFields", [])
                            )
                        },
                        "generatedFields": [],
                    }
                if missing is not None:
                    candidate = {
                        key: value
                        for key, value in candidate.items()
                        if key in missing or key in ("id", "source", "generatedFields")
                    }
            if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
                return "CANCELLED"
            prepared_application: _PreparedCandidateApplication | None = None
            try:
                prepared_application = _prepare_candidate_application(
                    db,
                    settings,
                    task,
                    provider,
                    candidate,
                    entries=selection.entries,
                    fill_only=missing is not None,
                )
                applied = list(prepared_application.applied)
                applied_fields_json = json.dumps(applied, ensure_ascii=False)
                finished_at = _now()
                completed_attempts = int(task.get("attempts") or 0) + 1
                prepared_execution_finish = (
                    lookup_persist.prepare_provider_execution_finish(
                        execution_id,
                        status=prepared_application.lookup_status,
                        error=prepared_application.cover_error,
                        now=finished_at,
                    )
                )
                task_id = str(task["id"])
                owner_id = str(task.get("leaseOwnerId") or "") or None
                guarded_book_id = str(book["id"])
                with MetadataWriteTransaction(db):
                    active = lookup_persist.lock_active_lookup_task(
                        db, task_id, owner_id=owner_id
                    )
                    if active:
                        if not lookup_persist.lock_book_metadata_write(
                            db, guarded_book_id
                        ):
                            raise RuntimeError("BOOK_METADATA_CHANGED")
                        if (
                            lookup_persist.book_metadata_guard(db, guarded_book_id)
                            != metadata_guard
                        ):
                            raise RuntimeError("BOOK_METADATA_CHANGED")
                        _persist_candidate_application(db, prepared_application)
                if not active:
                    _discard_remote_cover(prepared_application.remote_cover)
                    return "CANCELLED"
                if prepared_application.remote_cover is not None:
                    try:
                        _publish_remote_cover(prepared_application.remote_cover)
                    except OSError as publish_error:
                        capture_exception(publish_error, persist=False)
                        record_exception(
                            LOGGER, "metadata.cover_publish_failed", publish_error
                        )
                        try:
                            _compensate_remote_cover_publish_failure(
                                db,
                                prepared_application,
                            )
                        except Exception as compensation_error:
                            capture_exception(compensation_error, persist=False)
                            record_exception(
                                LOGGER,
                                "metadata.cover_compensation_failed",
                                compensation_error,
                            )
                            raise RuntimeError(
                                "REMOTE_COVER_PUBLISH_COMPENSATION_FAILED"
                            ) from compensation_error
                        raise RuntimeError(
                            "REMOTE_COVER_PUBLISH_FAILED"
                        ) from publish_error
                with MetadataWriteTransaction(db):
                    finished = _update_task(
                        db,
                        task_id,
                        updated_at=finished_at,
                        owner_id=owner_id,
                        status=prepared_application.lookup_status,
                        attempts=completed_attempts,
                        nextAttemptAt=None,
                        resultSource=provider if execution_id else None,
                        appliedFields=applied_fields_json,
                        errorSummary=prepared_application.cover_error,
                        finishedAt=finished_at,
                    )
                    if not finished:
                        return "CANCELLED"
                    if prepared_application.organize_job_id:
                        lookup_persist.finish_organize_job(
                            db,
                            prepared_application.organize_job_id,
                            status=prepared_application.organize_job_status,
                            summary=prepared_application.organize_job_summary,
                            error_summary=prepared_application.cover_error,
                            only_if_not_cancelled=True,
                            now=finished_at,
                        )
                    lookup_persist.write_prepared_provider_execution(
                        db, prepared_execution_finish
                    )
                if missing is not None and not applied:
                    return prepared_application.lookup_status
                projection = writeback_queue.load_metadata_writeback_projection(
                    db,
                    book_id=str(book["id"]),
                    resource_id=(
                        str(task["resourceId"]) if task.get("resourceId") else None
                    ),
                )
                db.close()
                intents = prepare_metadata_writeback_intents(
                    projection,
                    source="AUTOMATIC",
                    lookup_task_id=str(task["id"]),
                )
                with MetadataWriteTransaction(db):
                    writeback_queue.enqueue_prepared_writeback_intents(db, intents)
                return prepared_application.lookup_status
            except Exception as exc:  # noqa: BLE001 - contains candidate application.
                capture_exception(exc, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "services.metadata_lookup_queue.process_metadata_lookup_task.failed",
                    exc,
                )
                _discard_remote_cover(
                    prepared_application.remote_cover
                    if prepared_application is not None
                    else None
                )
                _finish_provider_execution(
                    db, execution_id, status="FAILED", error=f"apply: {exc}"
                )
                if not lookup_persist.lookup_task_is_active(db, str(task["id"])):
                    return "CANCELLED"
                return _schedule_retry(db, task, f"{provider} apply: {exc}")
        finally:
            db.close()


def process_next_metadata_lookup_task(
    db: Session,
    settings: Settings,
    automatic_request_gate: AutomaticMetadataRequestGate | None = None,
    *,
    owner_id: str = "metadata-lookup-compat",
    prefer_writeback: bool = False,
    prefer_preparation: bool = True,
    lookup_ready: bool = True,
    writeback_ready: bool = True,
    standard_handler: Callable[[Session, dict[str, Any], str], None] | None = None,
) -> bool:
    if (
        writeback_ready
        and prefer_writeback
        and process_next_metadata_writeback(
            db,
            settings,
            owner_id=owner_id,
            prefer_preparation=prefer_preparation,
            standard_handler=standard_handler,
        )
    ):
        return True
    task = (
        claim_next_metadata_lookup_task(db, owner_id=owner_id) if lookup_ready else None
    )
    if task:
        process_metadata_lookup_task(db, settings, task, automatic_request_gate)
        return True
    return writeback_ready and process_next_metadata_writeback(
        db,
        settings,
        owner_id=owner_id,
        prefer_preparation=prefer_preparation,
        standard_handler=standard_handler,
    )


@dataclass
class _MetadataRecovery:
    ready: bool = False
    attempts: int = 0
    next_attempt: float = 0.0
    error: str | None = None


class MetadataLookupWorker:
    def __init__(
        self,
        db_factory: Callable[[], Session],
        settings: Settings,
        poll_seconds: float = 2.0,
        heartbeat_db_factory: Callable[[], Session] | None = None,
        automatic_request_gate: AutomaticMetadataRequestGate | None = None,
        standard_handler: Callable[[Session, dict[str, Any], str], None] | None = None,
        standard_maintenance: Callable[[Session], None] | None = None,
    ) -> None:
        self._db_factory = db_factory
        self._settings = settings
        self._poll_seconds = poll_seconds
        self._automatic_request_gate = automatic_request_gate
        self._standard_handler = standard_handler
        self._standard_maintenance = standard_maintenance
        self._stop = threading.Event()
        self._thread = threading.Thread(
            target=self._run, name="metadata-lookup-worker", daemon=True
        )
        self._instance_id = f"metadata-{uuid4().hex}"
        self._prefer_writeback = False
        self._prefer_preparation = True
        self._lookup_recovery = _MetadataRecovery()
        self._writeback_recovery = _MetadataRecovery()
        self._next_maintenance = 0.0
        self._maintenance_cursor: str | None = None
        self._heartbeat = QueueHeartbeatPump(
            heartbeat_db_factory or db_factory,
            queue_name="metadata",
            instance_id=self._instance_id,
            poll_interval_seconds=poll_seconds,
        )

    def start(self) -> None:
        self._thread.start()

    def _recover(
        self, state: _MetadataRecovery, operation: Callable[[Session], int], name: str
    ) -> None:
        if state.ready or self._stop.is_set() or monotonic() < state.next_attempt:
            return
        try:
            with self._db_factory() as db:
                operation(db)
        except Exception as exc:  # noqa: BLE001 - this component remains gated.
            capture_exception(exc, persist=False)
            state.attempts += 1
            retry = is_database_busy_error(exc) or is_database_operation_timeout(exc)
            state.next_attempt = (
                monotonic() + min(300.0, 5.0 * 2 ** min(state.attempts - 1, 6))
                if retry
                else float("inf")
            )
            state.error = (
                f"{name}:{'retrying' if retry else 'paused'}:{type(exc).__name__}"
            )
            record_exception(
                LOGGER,
                "metadata.recovery_failed",
                exc,
                source="metadata",
                action="metadata.recovery_failed",
            )
        else:
            state.ready = True
            state.error = None

    def _maintain(self) -> None:
        if (
            not self._writeback_recovery.ready
            or self._stop.is_set()
            or monotonic() < self._next_maintenance
        ):
            return
        self._next_maintenance = monotonic() + 300.0
        try:
            with self._db_factory() as db:
                if self._standard_maintenance is not None:
                    self._standard_maintenance(db)
                self._maintenance_cursor = maintain_metadata_writebacks(
                    db, self._settings, after_id=self._maintenance_cursor
                )
        except Exception as exc:  # noqa: BLE001 - maintenance cannot revoke readiness.
            capture_exception(exc, persist=False)
            record_exception(
                LOGGER,
                "metadata.maintenance_deferred",
                exc,
                source="metadata",
                action="metadata.maintenance_deferred",
            )

    def request_stop(self) -> None:
        self._stop.set()

    def shutdown(self) -> None:
        self.request_stop()
        if self._thread.is_alive():
            self._thread.join()

    def _process_iteration(
        self, *, lookup_ready: bool = True, writeback_ready: bool = True
    ) -> bool | None:
        with exception_diagnostic_boundary(LOGGER, "metadata.iteration_failed"):
            prefer_writeback = self._prefer_writeback
            prefer_preparation = self._prefer_preparation
            self._prefer_writeback = not self._prefer_writeback
            self._prefer_preparation = not self._prefer_preparation
            for attempt in range(len(DATABASE_BUSY_RETRY_DELAYS_SECONDS) + 1):
                if attempt and self._stop.wait(
                    DATABASE_BUSY_RETRY_DELAYS_SECONDS[attempt - 1]
                ):
                    return None
                try:
                    with self._db_factory() as db:
                        return bool(
                            process_next_metadata_lookup_task(
                                db,
                                self._settings,
                                self._automatic_request_gate,
                                owner_id=self._instance_id,
                                prefer_writeback=prefer_writeback,
                                prefer_preparation=prefer_preparation,
                                lookup_ready=lookup_ready,
                                writeback_ready=writeback_ready,
                                standard_handler=self._standard_handler,
                            )
                        )
                except OperationalError as error:
                    capture_exception(error, persist=False)
                    record_exception(LOGGER, "metadata.database_attempt_failed", error)
                    if not is_database_busy_error(error) or attempt == len(
                        DATABASE_BUSY_RETRY_DELAYS_SECONDS
                    ):
                        raise
            raise AssertionError("metadata retry loop exhausted")

    def _record_iteration_error(self, error: BaseException) -> None:
        record_exception(
            LOGGER,
            "metadata.iteration_failed",
            error,
            source="metadata",
        )

    def _run(self) -> None:
        self._heartbeat.start()
        try:
            self._heartbeat.pulse(status="recovering")
            while not self._stop.is_set():
                self._recover(
                    self._lookup_recovery, recover_stale_metadata_lookup_tasks, "lookup"
                )
                self._recover(
                    self._writeback_recovery,
                    recover_interrupted_metadata_writebacks,
                    "writeback",
                )
                if self._stop.is_set():
                    break
                worked = False
                for name, state in (
                    ("lookup", self._lookup_recovery),
                    ("writeback", self._writeback_recovery),
                ):
                    if self._stop.is_set():
                        break
                    if not state.ready or monotonic() < state.next_attempt:
                        continue
                    try:
                        iteration_result = self._process_iteration(
                            lookup_ready=name == "lookup",
                            writeback_ready=name == "writeback",
                        )
                        worked = bool(iteration_result) or worked
                        state.error = None
                    except Exception as exc:  # noqa: BLE001 - only the failed path pauses.
                        capture_exception(exc)
                        self._record_iteration_error(exc)
                        retry = is_database_busy_error(exc)
                        state.error = f"{name}:{'retrying' if retry else 'paused'}:{type(exc).__name__}"
                        state.next_attempt = monotonic() + 60 if retry else float("inf")
                        if not retry:
                            state.ready = False
                self._heartbeat.pulse(
                    status="running"
                    if self._lookup_recovery.ready
                    and self._writeback_recovery.ready
                    and not self._lookup_recovery.error
                    and not self._writeback_recovery.error
                    else "degraded",
                    processed=worked,
                    error=self._lookup_recovery.error or self._writeback_recovery.error,
                )
                self._maintain()
                if not worked:
                    self._stop.wait(self._poll_seconds)
        finally:
            self._heartbeat.stop()
