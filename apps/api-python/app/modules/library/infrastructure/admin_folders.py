"""Library scope, live manager authorization and move list projections."""

import os
import sys

from sqlalchemy import func, select
from sqlalchemy.orm import Session, load_only

from app.core.authorization import ACTIVE_STATUS, authorization_context
from app.core.library_lifecycle import lock_active_library
from app.models import Library, LibrarySourceNode
from app.models.auth import User
from app.modules.library.application.admin_folders import MANAGER_MOVES, FolderMove
from app.modules.library.application.file_move_plans import FileMovePlan, MoveActor
from app.modules.library.domain.file_moves import FileMoveError
from app.modules.library.infrastructure.admin_predicates import manager_move_scope
from app.modules.library.infrastructure.admin_scope import AdminLibraryScope
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveOperation as Operation,
)
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMovePlan as Plan,
)
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveTarget as Target,
)


def recheck_manager_move(db: Session, actor: MoveActor) -> MoveActor:
    if (
        actor.grant_id != MANAGER_MOVES
        or actor.manager_version is None
        or actor.allow_cross_library
        or len(actor.library_ids) != 1
    ):
        raise FileMoveError("AUTHORIZATION_REVOKED")
    user = db.scalar(
        select(User)
        .options(
            load_only(
                User.id,
                User.role,
                User.can_manage_system,
                User.can_view_manual_imports,
                User.authz_version,
            )
        )
        .where(
            User.id == actor.user_id,
            User.status == ACTIVE_STATUS,
            User.authz_version == actor.manager_version,
        )
        .execution_options(populate_existing=True)
    )
    if user is None:
        raise FileMoveError("AUTHORIZATION_REVOKED")
    current = SqlAlchemyAdminFolders(db, authorization_context(db, user))
    if not current.context.can_manage_system or not current.enabled(
        next(iter(actor.library_ids))
    ):
        raise FileMoveError("AUTHORIZATION_REVOKED")
    return actor


class SqlAlchemyAdminFolders(AdminLibraryScope):
    can_move = (
        sys.platform in {"linux", "darwin"}
        and os.open in os.supports_dir_fd
        and hasattr(os, "O_NOFOLLOW")
    )

    def enabled(self, library_id: str) -> bool:
        return (
            self.db.scalar(self._libraries(library_id).where(Library.enabled.is_(True)))
            is not None
        )

    def validate_targets(self, plan: FileMovePlan) -> None:
        root_move = plan.moves[-1]
        parent = root_move.destination_inspection.parent_relative_path
        targets = {move.destination.relative_path for move in plan.moves}
        targets.update(root_move.destination_inspection.missing_directories)
        indexed = dict(
            self.db.execute(
                select(
                    LibrarySourceNode.relative_path, LibrarySourceNode.physical_kind
                ).where(
                    LibrarySourceNode.library_id == root_move.destination.library_id,
                    LibrarySourceNode.relative_path.in_(targets | {parent}),
                )
            )
            .tuples()
            .all()
        )
        if targets.intersection(indexed):
            raise FileMoveError("DESTINATION_INDEX_CHANGED")
        if parent and indexed.get(parent) != "DIRECTORY":
            raise FileMoveError("DESTINATION_PARENT_NOT_INDEXED")

    def reserve(self, library_id: str) -> None:
        if not lock_active_library(self.db, library_id):
            raise FileMoveError("RESOURCE_NOT_FOUND")

    def recheck(self, actor: MoveActor) -> MoveActor:
        return recheck_manager_move(self.db, actor)

    def history(
        self, library_id: str | None, operation_id: str | None, offset: int, limit: int
    ) -> tuple[FolderMove, ...]:
        # One selected owner per admin plan, after any associated OPF/cover.
        # Project the two paths only, never return the frozen inventory or root.
        error = (
            select(Target.error_code)
            .where(Target.operation_id == Operation.id, Target.error_code.is_not(None))
            .order_by(Target.ordinal)
            .limit(1)
            .correlate(Operation)
            .scalar_subquery()
        )
        statement = (
            select(
                Operation.id,
                Library.id,
                Library.name,
                func.json_extract(Plan.payload, "$.moves[#-1].source.relative_path"),
                func.json_extract(
                    Plan.payload, "$.moves[#-1].destination.relative_path"
                ),
                Operation.created_at_ms,
                Operation.status,
                Operation.cancel_requested,
                error,
            )
            .select_from(Operation)
            .join(Plan, Plan.id == Operation.plan_id)
            .join(
                Target,
                manager_move_scope(self.context.user_id, self._libraries(library_id)),
            )
            .join(Library, Library.id == Target.source_library_id)
            .order_by(Operation.created_at_ms.desc(), Operation.id.desc())
            .offset(offset)
            .limit(limit)
        )
        if operation_id:
            statement = statement.where(Operation.id == operation_id)
        return tuple(FolderMove(*row) for row in self.db.execute(statement))
