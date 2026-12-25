"""Track and cancel existing in-library moves."""

from collections.abc import Callable
from dataclasses import dataclass
from typing import Protocol

from app.core.authorization import AuthorizationContext
from app.modules.library.application.file_move_operations import FileMoveOperationPort
from app.modules.library.application.file_move_plans import (
    MoveActor,
)
from app.modules.library.application.management_commands import (
    LibraryManagementUnitOfWork,
    management_edit,
)
from app.modules.library.domain.file_moves import FileMoveError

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

    def enabled(self, library_id: str) -> bool: ...
    def reserve(self, library_id: str) -> None: ...
    def recheck(self, actor: MoveActor) -> MoveActor: ...
    def history(
        self, library_id: str | None, operation_id: str | None, offset: int, limit: int
    ) -> tuple[FolderMove, ...]: ...


@dataclass(frozen=True, slots=True)
class AdminFolders:
    scope: FolderScope
    operations: FileMoveOperationPort
    uow: LibraryManagementUnitOfWork
    clock_ms: Callable[[], int]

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
