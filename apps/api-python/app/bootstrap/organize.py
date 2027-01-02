"""Organize capability composition root."""

from __future__ import annotations

import json
from datetime import UTC, datetime
from typing import Any

from sqlalchemy.orm import Session

from app.modules.imports.application.readable_resource.book_work import BookWork
from app.modules.imports.infrastructure.readable_resource.task_queue import (
    SqlAlchemyLibraryImportTaskQueue,
)
from app.modules.organize.application.dto import (
    PreparedOrganizeJobEnqueue,
    PreparedOrganizePolicyUpdate,
)
from app.modules.organize.infrastructure import job_queries as organize_job_queries
from app.modules.organize.infrastructure import jobs as organize_jobs
from app.modules.organize.infrastructure import runs as organize_runs
from app.modules.organize.infrastructure.policy import (
    DEFAULT_INTERVAL_MINUTES,
    DEFAULT_POLICY_ID,
    DEFAULT_RULES,
    MAX_INTERVAL_MINUTES,
    MIN_INTERVAL_MINUTES,
    ensure_organize_policy,
    get_organize_policy,
    mark_policy_scheduled,
    prepare_organize_policy_update_statement,
    write_prepared_organize_policy_update,
)
from app.modules.organize.infrastructure.runs import (
    count_jobs_for_run,
    execute_sync_organize_runs,
    get_job_row,
    get_organize_run,
    get_run_by_dedupe_key,
    list_organize_runs,
    prepare_sync_organize_runs,
    run_view,
    sync_organize_runs,
    update_run_after_enqueue,
)
from app.modules.organize.public import OrganizeWriteTransaction


def _request_local_identification(db: Session, book_ids: tuple[str, ...]) -> None:
    queue = SqlAlchemyLibraryImportTaskQueue(db)
    requested_at = datetime.now(UTC)
    for book_id in book_ids:
        queue.request_book_work(
            book_id=book_id,
            work=BookWork(identify=True),
            requested_at=requested_at,
        )


def update_organize_policy_command(
    db: Session, prepared: PreparedOrganizePolicyUpdate
) -> dict[str, Any]:
    statement = prepare_organize_policy_update_statement(prepared)
    with OrganizeWriteTransaction(db):
        write_prepared_organize_policy_update(db, statement)
    return get_organize_policy(db)


def create_organize_run_command(
    db: Session,
    *,
    run_id: str,
    trigger: str,
    scope: dict[str, Any],
    dedupe_key: str,
    run_status: str,
    timestamp: datetime,
    job_plans: tuple[PreparedOrganizeJobEnqueue, ...],
) -> int:
    prepared_write = organize_jobs.prepare_organize_run_write(
        run_id=run_id,
        trigger=trigger,
        scope_json=json.dumps(scope, ensure_ascii=False),
        dedupe_key=dedupe_key,
        run_status=run_status,
        timestamp=timestamp,
        job_plans=job_plans,
    )
    with OrganizeWriteTransaction(db):
        queued_count = organize_jobs.execute_organize_run_write(db, prepared_write)
        if trigger == "MANUAL" and queued_count:
            _request_local_identification(
                db, organize_jobs.book_ids_for_run(db, run_id)
            )
    return queued_count


def cancel_organize_job_command(
    db: Session,
    *,
    job_id: str,
    book_id: str,
    timestamp: datetime,
) -> None:
    sync_statement = prepare_sync_organize_runs(now=timestamp)
    with OrganizeWriteTransaction(db):
        organize_jobs.cancel_lookup_tasks_for_job(db, job_id=job_id, now=timestamp)
        organize_jobs.cancel_job(db, job_id=job_id, now=timestamp)
        organize_jobs.mark_book_curation_state(
            db, book_id=book_id, status="UNASSESSED", now=timestamp
        )
        execute_sync_organize_runs(db, sync_statement)


def recognize_organize_job_command(
    db: Session,
    *,
    job_id: str,
    task_ids: tuple[str, ...],
    task_id: str,
    book_id: str,
    resource_id: str | None,
    provider_order: tuple[str, ...],
    run_id: str | None,
    rematch: bool,
    timestamp: datetime,
) -> None:
    prepared_task_ids = list(task_ids)
    prepared_task = organize_jobs.prepare_lookup_task_row(
        task_id=task_id,
        book_id=book_id,
        resource_id=resource_id,
        job_id=job_id,
        provider_order=provider_order,
        timestamp=timestamp,
    )
    with OrganizeWriteTransaction(db):
        organize_jobs.clear_job_recognition_artifacts(
            db, job_id=job_id, task_ids=prepared_task_ids
        )
        _request_local_identification(db, (book_id,))
        organize_jobs.insert_prepared_lookup_task(db, prepared_task)
        organize_jobs.reset_job_for_recognition(
            db, job_id=job_id, rematch=rematch, now=timestamp
        )
        organize_jobs.mark_book_curation_state(
            db, book_id=book_id, status="LOOKUP_PENDING", now=timestamp
        )
        if run_id is not None:
            organize_jobs.reopen_run(db, run_id=run_id, now=timestamp)


def delete_organize_job_command(
    db: Session,
    *,
    job_id: str,
    task_ids: tuple[str, ...],
    book_id: str,
    curation_state: str | None,
    run_id: str | None,
    timestamp: datetime,
) -> None:
    prepared_task_ids = list(task_ids)
    refresh_statement = (
        organize_jobs.prepare_refresh_run_queue_count(
            run_id=run_id,
            now=timestamp,
        )
        if run_id is not None
        else None
    )
    sync_statement = prepare_sync_organize_runs(now=timestamp)
    with OrganizeWriteTransaction(db):
        organize_jobs.delete_job_graph(
            db,
            job_id=job_id,
            task_ids=prepared_task_ids,
        )
        if book_id and curation_state is not None:
            organize_jobs.mark_book_curation_state(
                db, book_id=book_id, status=curation_state, now=timestamp
            )
        if refresh_statement is not None:
            organize_jobs.execute_refresh_run_queue_count(db, refresh_statement)
        execute_sync_organize_runs(db, sync_statement)


def sync_organize_runs_command(db: Session) -> int:
    statement = prepare_sync_organize_runs(now=datetime.now(UTC))
    with OrganizeWriteTransaction(db):
        updated = execute_sync_organize_runs(db, statement)
    return updated


def mark_organize_policy_scheduled_command(
    db: Session, *, timestamp: datetime, next_run_at: datetime
) -> None:
    with OrganizeWriteTransaction(db):
        mark_policy_scheduled(db, now=timestamp, next_run_at=next_run_at)


__all__ = [
    "DEFAULT_INTERVAL_MINUTES",
    "DEFAULT_POLICY_ID",
    "DEFAULT_RULES",
    "MAX_INTERVAL_MINUTES",
    "MIN_INTERVAL_MINUTES",
    "cancel_organize_job_command",
    "count_jobs_for_run",
    "create_organize_run_command",
    "delete_organize_job_command",
    "ensure_organize_policy",
    "get_job_row",
    "get_organize_policy",
    "get_organize_run",
    "get_run_by_dedupe_key",
    "list_organize_runs",
    "mark_organize_policy_scheduled_command",
    "mark_policy_scheduled",
    "organize_job_queries",
    "organize_jobs",
    "organize_runs",
    "recognize_organize_job_command",
    "run_view",
    "sync_organize_runs",
    "sync_organize_runs_command",
    "update_organize_policy_command",
    "update_run_after_enqueue",
]
