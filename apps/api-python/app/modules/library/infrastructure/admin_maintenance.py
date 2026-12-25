"""Scoped, payload-free maintenance projections and reversible catalog removal."""

from datetime import datetime

from sqlalchemy import (
    String,
    and_,
    case,
    func,
    or_,
    select,
    true,
    update,
)

from app.models import Library, User
from app.models import LibraryBook as Book
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryOperation as Operation
from app.models import LibrarySourceNode as Node
from app.modules.library.application.admin_maintenance import (
    HistoryFilter,
    OperationHistory,
    OperationRecord,
    StaleTrashSelection,
    TrashAction,
    TrashedBook,
    TrashPage,
)
from app.modules.library.infrastructure.admin_predicates import (
    manager_move_scope,
)
from app.modules.library.infrastructure.admin_scope import AdminLibraryScope
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveOperation as Move,
)
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveTarget as MoveTarget,
)
from app.modules.library.infrastructure.operation_management import UNDOABLE_ACTIONS
from app.modules.library.infrastructure.operations import create_operation


class SqlAlchemyMaintenance(AdminLibraryScope):
    def history(
        self,
        search: str,
        action: str | None,
        status: HistoryFilter,
        offset: int,
        limit: int,
        now: datetime,
    ) -> OperationHistory:
        # Operations can cover several libraries and have no reliable library key.
        # Only a global administrator may inspect a different actor's journal.
        own_only = not self.context.is_admin
        scope = Operation.user_id == self.context.user_id if own_only else true()
        actions = tuple(
            self.db.scalars(
                select(Operation.action)
                .where(scope)
                .distinct()
                .order_by(Operation.action)
            )
        )
        state = case(
            (Operation.status == "UNDONE", "undone"),
            (
                and_(
                    Operation.status == "COMPLETED",
                    Operation.expires_at >= now,
                    Operation.action.in_(UNDOABLE_ACTIONS),
                ),
                "available",
            ),
            else_="closed",
        )
        # A move journal entry is a single file (possibly a sidecar). Scope it
        # to the same task as the move detail view, before disclosing either path.
        actor = self.context.user_id
        payload = Operation.payload_json
        candidate = case(
            (
                and_(Operation.action == "MOVE_FILES", Operation.user_id == actor),
                case(
                    (
                        func.json_valid(payload),
                        func.json_extract(payload, "$.operationId"),
                    )
                ),
            )
        )
        source = func.json_extract(payload, "$.sourceRelativePath", type_=String)
        destination = func.json_extract(
            payload, "$.destinationRelativePath", type_=String
        )
        move_id = MoveTarget.operation_id
        summary = case(
            (
                move_id.is_not(None),
                func.coalesce(source + " → " + destination, Operation.summary),
            ),
            else_=Operation.summary,
        )
        query = (
            select(
                Operation.id,
                Operation.action,
                summary.label("summary"),
                move_id.label("move_id"),
                User.name,
                Operation.created_at,
                Operation.expires_at,
                Operation.undone_at,
                state.label("availability"),
            )
            .select_from(Operation)
            .where(scope)
        )
        if action:
            query = query.where(Operation.action == action)
        if status != "all":
            query = query.where(state == status)
        count_query = query.with_only_columns(func.count())
        query = (
            query.outerjoin(User, User.id == Operation.user_id)
            .outerjoin(Move, Move.id == candidate)
            .outerjoin(MoveTarget, manager_move_scope(actor, self._libraries()))
        )
        if search:
            query = query.where(
                or_(
                    Operation.summary.icontains(search, autoescape=True),
                    summary.icontains(search, autoescape=True),
                    User.name.icontains(search, autoescape=True),
                )
            )
            count_query = query.with_only_columns(func.count())
        total = self.db.scalar(count_query) or 0
        rows = self.db.execute(
            query.order_by(Operation.created_at.desc(), Operation.id.desc())
            .offset(offset)
            .limit(limit)
        )
        return OperationHistory(
            tuple(
                OperationRecord(
                    row.id,
                    row.action,
                    row.summary,
                    row.name,
                    row.move_id,
                    row.created_at,
                    row.expires_at,
                    row.undone_at,
                    row.availability,
                )
                for row in rows
            ),
            total,
            actions,
            own_only,
        )

    def trash(
        self, library_id: str | None, search: str, offset: int, limit: int
    ) -> TrashPage:
        title = func.coalesce(func.nullif(Metadata.title, ""), Node.name)
        query = (
            select(
                Book.id,
                title.label("title"),
                Metadata.author,
                Library.name,
                Book.updated_at,
            )
            .select_from(Book)
            .join(Library, Library.id == Book.library_id)
            .join(Node, Node.id == Book.source_node_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(
                Book.visibility_state == "TRASHED",
                Book.library_id.in_(self._libraries(library_id)),
            )
        )
        if search:
            query = query.where(
                or_(
                    title.icontains(search, autoescape=True),
                    Metadata.author.icontains(search, autoescape=True),
                )
            )
        total = self.db.scalar(query.with_only_columns(func.count())) or 0
        rows = self.db.execute(
            query.order_by(Book.updated_at.desc(), Book.id.desc())
            .offset(offset)
            .limit(limit)
        )
        return TrashPage(
            tuple(
                TrashedBook(row.id, row.title, row.author, row.name, row.updated_at)
                for row in rows
            ),
            total,
        )

    def change_visibility(
        self,
        book_ids: tuple[str, ...],
        action: TrashAction,
        now: datetime,
    ) -> None:
        removing = action == "trash"
        # HIDDEN is the separate ignore list. Never promote those rows on restore.
        changed = self.db.scalars(
            update(Book)
            .where(
                Book.id.in_(book_ids),
                Book.library_id.in_(self._libraries()),
                Book.visibility_state == ("VISIBLE" if removing else "TRASHED"),
            )
            .values(
                visibility_state="TRASHED" if removing else "VISIBLE", updated_at=now
            )
            .returning(Book.id)
            .execution_options(synchronize_session=False)
        ).all()
        if len(changed) != len(book_ids):
            raise StaleTrashSelection
        titles = self.db.scalars(
            select(
                func.substr(
                    func.coalesce(func.nullif(Metadata.title, ""), Node.name), 1, 80
                )
            )
            .select_from(Book)
            .join(Node, Node.id == Book.source_node_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(Book.id.in_(book_ids[:3]))
            .order_by(Book.id)
        )
        sample = "、".join(f"《{title}》" for title in titles)
        if len(changed) > 3:
            sample += "…"
        create_operation(
            self.db,
            user_id=self.context.user_id,
            action="TRASH_BOOKS" if removing else "RESTORE_BOOKS",
            target_type="BOOKS",
            target_id=book_ids[0] if len(book_ids) == 1 else None,
            summary=(
                f"将 {len(changed)} 本图书移入回收站 · {sample}"
                if removing
                else f"从回收站恢复 {len(changed)} 本图书 · {sample}"
            ),
            payload={"bookIds": list(book_ids)},
            inverse={},
            now=now,
            undoable=False,
        )
