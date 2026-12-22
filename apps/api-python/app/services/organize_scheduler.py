from __future__ import annotations

import hashlib
import logging
import threading
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any
from uuid import uuid4

from sqlalchemy.exc import OperationalError
from sqlalchemy.orm import Session

from app.bootstrap.organize import (
    DEFAULT_INTERVAL_MINUTES,
    DEFAULT_POLICY_ID,
    DEFAULT_RULES,
    MAX_INTERVAL_MINUTES,
    MIN_INTERVAL_MINUTES,
    ensure_organize_policy,
    get_organize_policy,
    get_organize_run,
    list_organize_runs,
    mark_organize_policy_scheduled_command,
    sync_organize_runs,
    sync_organize_runs_command,
)
from app.bootstrap.organize import (
    cancel_organize_job_command as persist_cancel_organize_job,
)
from app.bootstrap.organize import (
    create_organize_run_command as persist_organize_run,
)
from app.bootstrap.organize import (
    delete_organize_job_command as persist_delete_organize_job,
)
from app.bootstrap.organize import (
    recognize_organize_job_command as persist_recognize_organize_job,
)
from app.bootstrap.organize import (
    update_organize_policy_command as persist_organize_policy,
)
from app.core.authorization import AuthorizationContext
from app.core.database_errors import is_database_busy_error
from app.core.exception_diagnostics import (
    capture_exception,
    exception_diagnostic_boundary,
    record_exception,
)
from app.modules.organize.application.admin_selection import (
    ProviderRequired,
    SelectionChanged,
    SelectionRun,
)
from app.modules.organize.application.commands import (
    InvalidOrganizeRequestError,
    prepare_organize_policy_update,
)
from app.modules.organize.application.dto import PreparedOrganizeJobEnqueue
from app.modules.organize.infrastructure import eligibility as organize_eligibility
from app.modules.organize.infrastructure import jobs as organize_jobs
from app.modules.organize.infrastructure import runs as organize_runs
from app.services.metadata_provider_registry import enabled_metadata_provider_ids

LOGGER = logging.getLogger(__name__)
DATABASE_BUSY_RETRY_DELAYS_SECONDS = (0.25, 1.0)
ACTIVE_JOB_STATUSES = (
    "LOOKUP_PENDING",
    "PENDING",
    "QUEUED",
    "RUNNING",
    "RETRY_WAIT",
    "REVIEWING",
)
UNRESOLVED_JOB_STATUSES = organize_eligibility.UNRESOLVED_JOB_STATUSES
TERMINAL_JOB_STATUSES = ("APPLIED", "COMPLETED", "DISMISSED", "CANCELLED", "FAILED")

__all__ = [
    "ACTIVE_JOB_STATUSES",
    "DEFAULT_INTERVAL_MINUTES",
    "DEFAULT_POLICY_ID",
    "DEFAULT_RULES",
    "MAX_INTERVAL_MINUTES",
    "MIN_INTERVAL_MINUTES",
    "TERMINAL_JOB_STATUSES",
    "UNRESOLVED_JOB_STATUSES",
    "OrganizerScheduler",
    "cancel_organize_job",
    "create_organize_run",
    "delete_organize_job",
    "eligible_organize_books",
    "ensure_organize_policy",
    "get_organize_policy",
    "get_organize_run",
    "list_organize_runs",
    "organize_candidate_summary",
    "process_organize_schedule_tick",
    "recognize_organize_job",
    "retry_organize_job",
    "sync_organize_runs",
    "update_organize_policy",
    "update_organize_policy_command",
]


def _now() -> datetime:
    return datetime.now(UTC)


def _id(prefix: str) -> str:
    return f"py_{prefix}_{uuid4().hex}"


def update_organize_policy_command(
    db: Session, payload: dict[str, Any]
) -> dict[str, Any]:
    """Own the policy mutation transaction outside the HTTP adapter."""

    current = get_organize_policy(db)
    prepared = prepare_organize_policy_update(current, payload, timestamp=_now())
    return persist_organize_policy(db, prepared)


def update_organize_policy(db: Session, payload: dict[str, Any]) -> dict[str, Any]:
    """Apply the public organize policy update command."""

    return update_organize_policy_command(db, payload)


def eligible_organize_books(
    db: Session,
    policy: dict[str, Any] | None = None,
    *,
    book_ids: list[str] | None = None,
    trigger: str = "MANUAL",
    limit: int = 500,
    force_selected: bool = False,
) -> list[dict[str, Any]]:
    policy = policy or get_organize_policy(db)
    return organize_eligibility.select_eligible_books(
        db,
        rules=policy["rules"],
        book_ids=book_ids,
        trigger=trigger,
        limit=limit,
        force_selected=force_selected,
        auto_run_on_new_since=policy.get("autoRunOnNewSince"),
    )


def organize_candidate_summary(db: Session) -> dict[str, Any]:
    policy = get_organize_policy(db)
    books = eligible_organize_books(db, policy, limit=2000)
    counts: dict[str, int] = {}
    for book in books:
        for reason in book.get("reasonCodes") or []:
            counts[reason] = counts.get(reason, 0) + 1
    return {
        "total": len(books),
        "reasonCounts": counts,
        "books": [
            {
                "id": book.get("id"),
                "title": book.get("title"),
                "author": book.get("author"),
                "coverPath": book.get("coverPath"),
                "metadataQuality": int(book.get("metadataQuality") or 0),
                "reasonCodes": book.get("reasonCodes") or [],
                "createdAt": book.get("createdAt"),
            }
            for book in books
        ],
    }


def _run_dedupe_key(
    trigger: str, book_ids: list[str], supplied: str | None = None
) -> str:
    if supplied:
        return supplied
    digest = hashlib.sha256("\n".join(sorted(book_ids)).encode("utf-8")).hexdigest()[
        :20
    ]
    return f"{trigger.lower()}:{digest}:{uuid4().hex}"


def create_organize_run(
    db: Session,
    *,
    trigger: str = "MANUAL",
    book_ids: list[str] | None = None,
    dedupe_key: str | None = None,
    limit: int = 500,
) -> dict[str, Any]:
    normalized_trigger = str(trigger or "MANUAL").upper()
    if normalized_trigger not in {"MANUAL", "SCHEDULE", "NEW"}:
        raise InvalidOrganizeRequestError("不支持的整理任务触发方式")
    policy = get_organize_policy(db)
    selected = [str(item) for item in (book_ids or []) if str(item).strip()]
    books = eligible_organize_books(
        db,
        policy,
        book_ids=selected or None,
        trigger=normalized_trigger,
        limit=limit,
        force_selected=bool(selected) and normalized_trigger == "MANUAL",
    )
    resources = organize_eligibility.first_enabled_resources(
        db, tuple(str(book["id"]) for book in books)
    )
    targets = tuple(
        (
            str(book["id"]),
            resources[str(book["id"])],
            tuple(str(reason) for reason in book.get("reasonCodes") or []),
        )
        for book in books
        if str(book["id"]) in resources
    )
    providers = tuple(enabled_metadata_provider_ids(db)) if targets else ()
    db.close()
    key = _run_dedupe_key(normalized_trigger, [item[0] for item in targets], dedupe_key)
    if dedupe_key:
        existing = organize_runs.get_run_by_dedupe_key(db, key)
        db.close()
        if existing:
            return organize_runs.run_view(existing)

    result = _queue_run(
        db, normalized_trigger, key, selected, policy["rules"], targets, providers
    )
    run_id, queued_count = result.run_id, result.queued
    persisted_run = get_organize_run(db, run_id)
    db.close()
    return persisted_run or {
        "id": run_id,
        "status": "RUNNING" if queued_count else "COMPLETED",
        "queuedCount": queued_count,
    }


def queue_selected_organize_run(
    db: Session, context: AuthorizationContext, ids: tuple[str, ...]
) -> SelectionRun:
    if not context.can_manage_system:
        raise PermissionError("SYSTEM_MANAGER_REQUIRED")
    resources = organize_eligibility.first_enabled_resources(db, ids, scope=context)
    if not ids or len(resources) != len(ids):
        raise SelectionChanged
    providers = tuple(enabled_metadata_provider_ids(db))
    if not providers:
        raise ProviderRequired
    rules = get_organize_policy(db)["rules"]
    db.close()
    # An empty or stale selection may never expand to a whole-library scan.
    targets = tuple((key, resources[key], ("MANUAL_SELECTED",)) for key in ids)
    return _queue_run(
        db,
        "MANUAL",
        _run_dedupe_key("MANUAL", list(ids)),
        list(ids),
        rules,
        targets,
        providers,
    )


def _queue_run(
    db: Session,
    trigger: str,
    key: str,
    selected: list[str],
    rules: dict[str, bool],
    targets: tuple[tuple[str, str, tuple[str, ...]], ...],
    providers: tuple[str, ...],
) -> SelectionRun:
    run_id = _id("organize_run")
    plans = tuple(
        PreparedOrganizeJobEnqueue(
            job_id=_id("organize_job"),
            task_id=_id("metadata_lookup"),
            book_id=book_id,
            resource_id=resource_id,
            provider_order=providers,
            reasons=reasons,
        )
        for book_id, resource_id, reasons in targets
    )
    # The unique active-job index arbitrates concurrent requests. Report
    # the number actually accepted, never the initial selection count.
    accepted = persist_organize_run(
        db,
        run_id=run_id,
        trigger=trigger,
        scope={"bookIds": selected, "rules": rules},
        dedupe_key=key,
        run_status="RUNNING" if plans else "COMPLETED",
        timestamp=_now(),
        job_plans=plans,
    )
    return SelectionRun(run_id, accepted)


def cancel_organize_job(db: Session, job_id: str) -> dict[str, Any]:
    job = organize_runs.get_job_row(db, job_id)
    if not job:
        raise InvalidOrganizeRequestError("整理任务不存在")
    if str(job.get("status")) in TERMINAL_JOB_STATUSES:
        raise InvalidOrganizeRequestError("当前状态无法取消")
    now = _now()
    persist_cancel_organize_job(
        db, job_id=job_id, book_id=str(job["bookId"]), timestamp=now
    )
    return organize_runs.get_job_row(db, job_id) or {}


def recognize_organize_job(db: Session, job_id: str) -> dict[str, Any]:
    job = organize_runs.get_job_row(db, job_id)
    if not job:
        raise InvalidOrganizeRequestError("整理记录不存在")
    book = organize_jobs.get_book_row(db, str(job["bookId"]))
    if not book:
        raise InvalidOrganizeRequestError("图书已不存在")
    current_unresolved = organize_jobs.get_unresolved_job_for_book(
        db,
        book_id=str(job["bookId"]),
        exclude_job_id=job_id,
    )
    if current_unresolved:
        # Re-recognition is a book-level intent. Reuse its unresolved record
        # when the action originated from an older successful history row.
        job = current_unresolved
        job_id = str(current_unresolved["id"])
    now = _now()
    selection = organize_eligibility.first_resource_selection_for_book(
        db,
        str(job["bookId"]),
        str(job.get("resourceId") or "") or None,
    )
    if selection is None:
        raise InvalidOrganizeRequestError("图书没有可整理的资源")
    resource_id, _resource_format = selection
    providers = enabled_metadata_provider_ids(db)
    task_ids = organize_jobs.list_lookup_task_ids_for_job(db, job_id)
    new_task_id = _id("metadata_lookup")
    run_id = str(job.get("runId") or "") or None

    # A new recognition pass owns a clean set of provider executions and does
    # not carry previous provider rows into the new automatic run.
    persist_recognize_organize_job(
        db,
        job_id=job_id,
        task_ids=tuple(task_ids),
        task_id=new_task_id,
        book_id=str(job["bookId"]),
        resource_id=resource_id,
        provider_order=tuple(providers),
        run_id=run_id,
        timestamp=now,
    )
    return organize_runs.get_job_row(db, job_id) or {}


def retry_organize_job(db: Session, job_id: str) -> dict[str, Any]:
    """Restart metadata recognition for an organize job."""

    return recognize_organize_job(db, job_id)


def delete_organize_job(db: Session, job_id: str) -> dict[str, Any]:
    job = organize_runs.get_job_row(db, job_id)
    if not job:
        raise InvalidOrganizeRequestError("整理记录不存在")

    book_id = str(job.get("bookId") or "")
    run_id = str(job.get("runId") or "") or None
    task_ids = organize_jobs.list_lookup_task_ids_for_job(db, job_id)
    now = _now()
    remaining_status = organize_jobs.latest_job_status_for_book_excluding(
        db, book_id, job_id
    )
    curated = organize_jobs.book_is_curated(db, book_id)
    curation_state = remaining_status or ("APPLIED" if curated else "UNASSESSED")
    persist_delete_organize_job(
        db,
        job_id=job_id,
        task_ids=tuple(task_ids),
        book_id=book_id,
        curation_state=curation_state,
        run_id=run_id,
        timestamp=now,
    )
    return {"id": job_id, "bookId": book_id, "deleted": True}


def process_organize_schedule_tick(db: Session) -> int:
    policy = get_organize_policy(db)
    db.close()
    runs_updated = sync_organize_runs_command(db)
    queued = 0
    now = _now()
    if policy["autoRunOnNew"]:
        new_books = eligible_organize_books(db, policy, trigger="NEW", limit=500)
        db.close()
        if new_books:
            ids = [str(item["id"]) for item in new_books]
            result = create_organize_run(
                db,
                trigger="NEW",
                book_ids=ids,
                dedupe_key=f"new:{hashlib.sha256('|'.join(sorted(ids)).encode()).hexdigest()[:24]}",
            )
            queued += int(result.get("queuedCount") or 0)
    next_run = policy.get("nextRunAt")
    next_due = False
    if next_run:
        try:
            next_due = datetime.fromisoformat(str(next_run)) <= now
        except ValueError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "services.organize_scheduler.process_organize_schedule_tick.failed",
                error,
            )
            next_due = True
    if policy["enabled"] and policy["scheduleMode"] == "INTERVAL" and next_due:
        due_key = f"schedule:{next_run!s}"
        result = create_organize_run(db, trigger="SCHEDULE", dedupe_key=due_key)
        queued += int(result.get("queuedCount") or 0)
        next_run_at = now + timedelta(minutes=policy["intervalMinutes"])
        mark_organize_policy_scheduled_command(
            db,
            timestamp=now,
            next_run_at=next_run_at,
        )
    elif runs_updated:
        pass
    return queued


class OrganizerScheduler:
    def __init__(
        self, db_factory: Callable[[], Session], poll_seconds: float = 5.0
    ) -> None:
        self._db_factory = db_factory
        self._poll_seconds = poll_seconds
        self._stop = threading.Event()
        self._thread = threading.Thread(
            target=self._run, name="organizer-scheduler", daemon=True
        )

    def start(self) -> None:
        self._thread.start()

    def request_stop(self) -> None:
        self._stop.set()

    def shutdown(self) -> None:
        self.request_stop()
        if self._thread.is_alive():
            self._thread.join()

    def _process_iteration(self) -> bool:
        with exception_diagnostic_boundary(
            LOGGER, "organize.iteration_failed"
        ):
            for attempt in range(len(DATABASE_BUSY_RETRY_DELAYS_SECONDS) + 1):
                if attempt and self._stop.wait(
                    DATABASE_BUSY_RETRY_DELAYS_SECONDS[attempt - 1]
                ):
                    return False
                try:
                    with self._db_factory() as db:
                        process_organize_schedule_tick(db)
                    return True
                except OperationalError as error:
                    capture_exception(error, persist=False)
                    record_exception(
                        LOGGER,
                        "organize.database_attempt_failed",
                        error,
                    )
                    if not is_database_busy_error(error) or attempt == len(
                        DATABASE_BUSY_RETRY_DELAYS_SECONDS
                    ):
                        raise
            raise AssertionError("organize retry loop exhausted")

    def _record_iteration_error(self, error: BaseException) -> None:
        record_exception(
            LOGGER,
            "organize.iteration_failed",
            error,
            source="organize",
        )

    def _run(self) -> None:
        while not self._stop.is_set():
            try:
                if not self._process_iteration():
                    break
            except Exception as error:  # noqa: BLE001 - worker containment boundary.
                capture_exception(error)
                self._record_iteration_error(error)
                if not is_database_busy_error(error):
                    # Preserve queued work; a deterministic failure requires a
                    # fix/restart, not another execution every five seconds.
                    self._stop.wait()
                    break
            self._stop.wait(self._poll_seconds)
