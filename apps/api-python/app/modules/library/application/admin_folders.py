"""Browse the existing source index and submit confirmed in-library moves."""

from collections.abc import Callable
from dataclasses import dataclass
from pathlib import PurePosixPath
from typing import Protocol

from app.core.authorization import AuthorizationContext
from app.modules.library.application.file_move_operations import FileMoveOperationPort
from app.modules.library.application.file_move_plans import (
    FileMovePlan,
    MoveActor,
    PrepareFileMovePlan,
)
from app.modules.library.application.management_commands import (
    LibraryManagementUnitOfWork,
    management_edit,
)
from app.modules.library.application.source_browser import (
    BrowseSourceNodes,
    SourceNodePage,
)
from app.modules.library.domain.file_moves import FileMoveError, MoveRequest

# This namespace cannot be issued by the token service. Manager authorization
# is also explicitly identified in the frozen actor and rechecked by the worker.
MANAGER_MOVES = "internal:library-management"


@dataclass(frozen=True, slots=True)
class FolderMove:
    id: str
    library_id: str
    library_name: str
    source: str
    destination: str
    created_at_ms: int
    status: str
    cancel_requested: bool
    error_code: str | None


@dataclass(frozen=True, slots=True)
class RecheckFileMove:
    grant: Callable[[MoveActor], MoveActor]
    manager: Callable[[MoveActor], MoveActor]

    def __call__(self, actor: MoveActor) -> MoveActor:
        if actor.manager_version is None:
            return self.grant(actor)
        return self.manager(actor)


class FolderScope(Protocol):
    context: AuthorizationContext
    can_move: bool

    def enabled(self, library_id: str) -> bool: ...
    def reserve(self, library_id: str) -> None: ...
    def validate_targets(self, plan: FileMovePlan) -> None: ...
    def recheck(self, actor: MoveActor) -> MoveActor: ...
    def history(
        self, library_id: str | None, operation_id: str | None, offset: int, limit: int
    ) -> tuple[FolderMove, ...]: ...


@dataclass(frozen=True, slots=True)
class AdminFolders:
    scope: FolderScope
    browser: BrowseSourceNodes
    planner: PrepareFileMovePlan
    operations: FileMoveOperationPort
    uow: LibraryManagementUnitOfWork
    clock_ms: Callable[[], int]
    new_id: Callable[[], str]

    def __post_init__(self) -> None:
        if not self.scope.context.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def _actor(self, library_id: str) -> MoveActor:
        context = self.scope.context
        if not self.scope.enabled(library_id):
            raise FileMoveError("RESOURCE_NOT_FOUND")
        return MoveActor(
            context.user_id,
            MANAGER_MOVES,
            frozenset({library_id}),
            allow_cross_library=False,
            manager_version=context.authz_version,
        )

    def browse(
        self, library_id: str, parent_id: str | None, page: int, page_size: int
    ) -> SourceNodePage:
        return self.browser.execute(
            library_ids=self._actor(library_id).library_ids,
            library_id=library_id,
            parent_id=parent_id,
            page=page,
            page_size=page_size,
        )

    def preview(self, library_id: str, node_id: str, destination: str) -> FileMovePlan:
        actor = self._actor(library_id)
        if not self.scope.can_move:
            raise FileMoveError("MOVE_UNSUPPORTED")
        plan = self.planner.execute(
            actor, (MoveRequest(node_id, library_id, destination),)
        )
        # The planner places any companion files before their owner.
        primary = plan.moves[-1]
        if primary.destination.identity_policy != "PRESERVE_IDENTITY":
            raise FileMoveError("COMPLETE_BOOK_UNIT_REQUIRED")
        if not primary.inventory.entries[0].directory and (
            PurePosixPath(primary.source.relative_path).suffix.lower()
            != PurePosixPath(destination).suffix.lower()
        ):
            raise FileMoveError("EXTENSION_CHANGE")
        self.scope.validate_targets(plan)
        with management_edit(self.uow):
            self.operations.save_plan(plan)
            self.scope.recheck(actor)
        return plan

    def submit(self, library_id: str, plan_id: str) -> str:
        actor = self._actor(library_id)
        with management_edit(self.uow):
            # Serialize double submissions before looking up the immutable plan.
            self.scope.reserve(library_id)
            plan = self.operations.load_plan(plan_id, actor)
            if plan.actor != actor:
                raise FileMoveError("MOVE_PLAN_REQUIRES_REFRESH")
            self.scope.recheck(actor)
            return self.operations.enqueue(
                plan, self.new_id(), plan.id, self.clock_ms()
            )

    def history(
        self, library_id: str | None, operation_id: str | None, page: int, size: int
    ) -> tuple[tuple[FolderMove, ...], bool]:
        rows = self.scope.history(library_id, operation_id, (page - 1) * size, size + 1)
        return rows[:size], len(rows) > size

    def cancel(self, library_id: str, operation_id: str) -> None:
        actor = self._actor(library_id)
        with management_edit(self.uow):
            self.scope.reserve(library_id)
            self.scope.recheck(actor)
            self.operations.cancel(operation_id, actor, self.clock_ms())
