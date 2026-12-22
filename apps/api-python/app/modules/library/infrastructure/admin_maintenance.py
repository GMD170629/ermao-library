"""Scoped, payload-free maintenance projections and reversible catalog removal."""

from datetime import datetime

from sqlalchemy import (
    ColumnElement,
    Integer,
    String,
    and_,
    case,
    column,
    delete,
    func,
    insert,
    or_,
    select,
    true,
    update,
)
from sqlalchemy.sql.selectable import Subquery

from app.core.library_lifecycle import lock_active_library
from app.models import Library, User
from app.models import LibraryBook as Book
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryImportTask as Task
from app.models import LibraryOperation as Operation
from app.models import LibraryReadableResource as Resource
from app.models import LibrarySourceNode as Node
from app.models import book_search_index as search_index
from app.modules.library.application.admin_maintenance import (
    HistoryFilter,
    IndexUnavailable,
    LibraryIndex,
    OperationHistory,
    OperationRecord,
    SearchIndexCheck,
    StaleTrashSelection,
    TrashAction,
    TrashedBook,
    TrashPage,
)
from app.modules.library.infrastructure.admin_predicates import (
    latest_scan_id,
    manager_move_scope,
)
from app.modules.library.infrastructure.admin_scope import AdminLibraryScope
from app.modules.library.infrastructure.book_search_schema import SEARCH_FIELDS
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveOperation as Move,
)
from app.modules.library.infrastructure.file_move_schema import (
    LibraryFileMoveTarget as MoveTarget,
)
from app.modules.library.infrastructure.operation_management import UNDOABLE_ACTIONS
from app.modules.library.infrastructure.operations import create_operation


# The trigger-maintained FTS rowid is the metadata rowid. Keep it unambiguous
# by selecting it from the source table before any joins.
def _index_source() -> Subquery:
    return (
        select(
            column("rowid", Integer).label("record_id"),
            *(Metadata.__table__.c[name] for name in SEARCH_FIELDS),
        )
        .select_from(Metadata)
        .subquery()
    )


def _index_mismatch(source: Subquery) -> ColumnElement[bool]:
    return or_(
        *(
            source.c[name].is_distinct_from(search_index.c[name])
            for name in SEARCH_FIELDS
        )
    )


class SqlAlchemyMaintenance(AdminLibraryScope):
    def indexes(self, library_id: str | None) -> tuple[LibraryIndex, ...]:
        scope = self._libraries(library_id)
        books = (
            select(Book.library_id, func.count().label("books"))
            .where(self._books(library_id))
            .group_by(Book.library_id)
            .subquery()
        )
        files = (
            select(Node.library_id, func.count().label("files"))
            .where(Node.library_id.in_(scope), Node.physical_kind == "REGULAR_FILE")
            .group_by(Node.library_id)
            .subquery()
        )
        resources = (
            select(
                Resource.library_id,
                func.count().filter(Resource.import_state == "READY").label("ready"),
                func.count()
                .filter(Resource.import_state == "PENDING")
                .label("pending"),
                func.count().filter(Resource.import_state == "FAILED").label("failed"),
            )
            .join(Book, Book.id == Resource.book_id)
            .where(
                self._books(library_id),
                Resource.enablement_state == "ENABLED",
            )
            .group_by(Resource.library_id)
            .subquery()
        )
        tasks = (
            select(Task.library_id, func.count().label("active_tasks"))
            .where(Task.library_id.in_(scope), Task.state.in_(("QUEUED", "RUNNING")))
            .group_by(Task.library_id)
            .subquery()
        )
        rows = self.db.execute(
            select(
                Library.id,
                Library.name,
                Library.enabled,
                books.c.books,
                files.c.files,
                resources.c.ready,
                resources.c.pending,
                resources.c.failed,
                tasks.c.active_tasks,
                Task.id.label("scan_id"),
                Task.state,
                func.coalesce(Task.finished_at, Task.started_at, Task.created_at).label(
                    "last_scan"
                ),
            )
            .outerjoin(books, books.c.library_id == Library.id)
            .outerjoin(files, files.c.library_id == Library.id)
            .outerjoin(resources, resources.c.library_id == Library.id)
            .outerjoin(tasks, tasks.c.library_id == Library.id)
            .outerjoin(Task, Task.id == latest_scan_id())
            .where(Library.id.in_(scope))
            .order_by(Library.sort_order, Library.created_at.desc(), Library.id.desc())
        )
        return tuple(
            LibraryIndex(
                row.id,
                row.name,
                row.enabled,
                row.books or 0,
                row.files or 0,
                row.ready or 0,
                row.pending or 0,
                row.failed or 0,
                row.active_tasks or 0,
                row.scan_id,
                row.state,
                row.last_scan,
            )
            for row in rows
        )

    def check_index(self, library_id: str, after: str | None) -> SearchIndexCheck:
        if self.db.scalar(self._libraries(library_id)) is None:
            raise IndexUnavailable
        source = _index_source()
        query = (
            select(Book.id, _index_mismatch(source).label("stale"))
            .select_from(Book)
            .join(source, source.c.bookId == Book.id)
            .outerjoin(search_index, search_index.c.rowid == source.c.record_id)
            .where(self._books(library_id), Book.library_id == library_id)
        )
        if after:
            query = query.where(Book.id > after)
        # Bound the metadata/FTS comparison, even for large NAS libraries.
        limit = 1000
        rows = self.db.execute(query.order_by(Book.id).limit(limit + 1)).all()
        page = rows[:limit]
        return SearchIndexCheck(
            len(page),
            tuple(row.id for row in page if row.stale),
            page[-1].id if len(rows) > limit else None,
        )

    def repair_index(
        self, library_id: str, book_ids: tuple[str, ...], now: datetime
    ) -> int:
        if self.db.scalar(
            self._libraries(library_id)
        ) is None or not lock_active_library(self.db, library_id):
            raise IndexUnavailable
        source = _index_source()
        # Re-read under the writer lock. Never trust a stale client report or
        # replace the catalog metadata that owns the search projection.
        rows = self.db.execute(
            select(Book.id, source.c.record_id)
            .select_from(Book)
            .join(source, source.c.bookId == Book.id)
            .outerjoin(search_index, search_index.c.rowid == source.c.record_id)
            .where(
                self._books(library_id), Book.id.in_(book_ids), _index_mismatch(source)
            )
        ).all()
        if not rows:
            return 0
        row_ids = tuple(row.record_id for row in rows)
        self.db.execute(delete(search_index).where(search_index.c.rowid.in_(row_ids)))
        self.db.execute(
            insert(search_index).from_select(
                ("rowid", *SEARCH_FIELDS),
                select(source).where(source.c.record_id.in_(row_ids)),
            )
        )
        create_operation(
            self.db,
            user_id=self.context.user_id,
            action="REPAIR_SEARCH_INDEX",
            target_type="LIBRARY",
            target_id=library_id,
            summary=f"修复 {len(rows)} 条图书搜索索引",
            payload={"bookIds": [row.id for row in rows]},
            inverse={},
            now=now,
            undoable=False,
        )
        return len(rows)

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
