"""Explicit, scoped selections for a manual recognition run."""

from collections.abc import Callable
from dataclasses import dataclass
from typing import Literal, Protocol

from app.core.authorization import AuthorizationContext

SelectionMode = Literal["rules", "all"]


class ProviderRequired(ValueError):
    """The lookup worker cannot identify books without an enabled provider."""


class SelectionChanged(ValueError):
    """The selection is unavailable or already being organized."""


@dataclass(frozen=True, slots=True)
class Candidate:
    id: str
    title: str
    author: str | None
    library_name: str
    unrecognized: bool
    missing_metadata: bool


@dataclass(frozen=True, slots=True)
class CandidatePage:
    items: tuple[Candidate, ...]
    total: int


@dataclass(frozen=True, slots=True)
class SelectionRun:
    run_id: str
    queued: int


class CandidateReader(Protocol):
    def page(
        self,
        scope: AuthorizationContext,
        library_id: str | None,
        search: str,
        mode: SelectionMode,
        offset: int,
        size: int,
    ) -> CandidatePage: ...


@dataclass(frozen=True, slots=True)
class AdminSelection:
    scope: AuthorizationContext
    reader: CandidateReader
    enqueue: Callable[[AuthorizationContext, tuple[str, ...]], SelectionRun]

    def __post_init__(self) -> None:
        if not self.scope.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def candidates(
        self,
        library_id: str | None,
        search: str,
        mode: SelectionMode,
        page: int,
        size: int,
    ) -> CandidatePage:
        return self.reader.page(
            self.scope, library_id, search.strip(), mode, (page - 1) * size, size
        )

    def start(self, ids: tuple[str, ...]) -> SelectionRun:
        if (
            not 1 <= len(ids) <= 100
            or len(set(ids)) != len(ids)
            or not all(key.strip() for key in ids)
        ):
            raise SelectionChanged
        return self.enqueue(self.scope, ids)
