"""Structured logging, clock, unit-of-work, and best-effort sidecar hooks."""

from __future__ import annotations

import logging
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from datetime import UTC, datetime

from sqlalchemy.orm import Session

from app.core.exception_diagnostics import (
    SessionFactory,
    capture_exception,
    flush_deferred_exception_diagnostics,
    persist_exception_diagnostic,
    prepare_exception_diagnostic,
    record_exception,
)
from app.modules.imports.application.readable_resource.ports import (
    BeforeRollbackDiagnostics,
    ClockPort,
    PipelineLogPort,
    SidecarWritebackPort,
    UnitOfWorkPort,
)

logger = logging.getLogger("ermao.readable_resource_pipeline")


class StructuredPipelineLog(PipelineLogPort):
    def __init__(self, session_factory: SessionFactory | None = None) -> None:
        self._session_factory = session_factory

    def emit(
        self,
        event: str,
        *,
        stage: str | None = None,
        outcome: str | None = None,
        error: BaseException | None = None,
        step: str | None = None,
    ) -> None:
        if error is not None:
            record_exception(
                logger,
                event,
                error,
                source="import",
                session_factory=self._session_factory,
            )
            return
        logger.info(
            event,
            extra={
                "stage": stage,
                "outcome": outcome,
            },
        )


class UtcClock(ClockPort):
    def now(self) -> datetime:
        return datetime.now(tz=UTC)


class SqlAlchemyUnitOfWork(UnitOfWorkPort):
    def __init__(self, session: Session) -> None:
        self._session = session

    def release_before_io(self) -> None:
        session = self._session
        if session.new or session.dirty or session.deleted:
            raise RuntimeError("release_before_io called with pending session changes")
        if session.in_transaction():
            session.rollback()
        self._flush_diagnostics()

    def _flush_diagnostics(self) -> None:
        if not self._session.in_transaction():
            flush_deferred_exception_diagnostics(logger)

    @contextmanager
    def transaction(
        self,
        *,
        before_rollback: BeforeRollbackDiagnostics | None = None,
    ) -> Iterator[None]:
        try:
            yield
            self._session.commit()
        except Exception as error:
            capture_exception(error)
            if before_rollback is not None:
                try:
                    before_rollback(error)
                except Exception as diagnostic_error:  # noqa: BLE001 - retain the original transaction failure
                    capture_exception(diagnostic_error, persist=False)
                    secondary = prepare_exception_diagnostic(
                        logger,
                        "readable_resource.before_rollback_diagnostic_failed",
                        diagnostic_error,
                        source="import",
                        action="readable_resource.diagnostic_failed",
                    )
                    persist_exception_diagnostic(logger, secondary)
            try:
                self._session.rollback()
            except Exception as rollback_error:
                capture_exception(rollback_error, persist=False)
                secondary = prepare_exception_diagnostic(
                    logger,
                    "readable_resource.transaction_rollback_failed",
                    rollback_error,
                    source="import",
                    action="readable_resource.rollback_failed",
                )
                persist_exception_diagnostic(logger, secondary)
                raise rollback_error from error
            self._flush_diagnostics()
            raise
        else:
            self._flush_diagnostics()

    def rollback(self) -> None:
        self._session.rollback()
        self._flush_diagnostics()

    def recover_after_failure(self) -> None:
        self.rollback()


class InMemorySidecarWriteback(SidecarWritebackPort):
    """Test-only sidecar scheduler that records resource ids in memory."""

    def __init__(self) -> None:
        self.scheduled: list[str] = []

    def schedule_after_commit(self, resource_id: str) -> None:
        self.scheduled.append(resource_id)


class BestEffortSidecarWriteback(SidecarWritebackPort):
    """Call an optional public writeback; failures are logged only."""

    def __init__(self, writeback_fn: Callable[[str], None] | None = None) -> None:
        self._writeback = writeback_fn

    def schedule_after_commit(self, resource_id: str) -> None:
        if self._writeback is None:
            logger.info(
                "readable_resource.sidecar.skipped",
                extra={
                    "resource_id": resource_id,
                    "stage": "sidecar",
                    "outcome": "noop",
                },
            )
            return
        try:
            self._writeback(resource_id)
            logger.info(
                "readable_resource.sidecar.ok",
                extra={
                    "resource_id": resource_id,
                    "stage": "sidecar",
                    "outcome": "ok",
                },
            )
        except Exception as error:  # noqa: BLE001 - sidecar failure remains observable after primary import.
            capture_exception(error, persist=False)
            record_exception(
                logger,
                "readable_resource.sidecar.failed",
                error,
                source="import",
            )


__all__ = [
    "BestEffortSidecarWriteback",
    "InMemorySidecarWriteback",
    "SqlAlchemyUnitOfWork",
    "StructuredPipelineLog",
    "UtcClock",
]
