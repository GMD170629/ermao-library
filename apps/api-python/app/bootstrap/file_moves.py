"""Wire file-move execution to the canonical index and existing work queues."""

import logging
from datetime import UTC, datetime

from sqlalchemy.orm import Session

from app.bootstrap.automation import build_automation_authorizer
from app.bootstrap.readable_resource_pipeline import build_readable_resource_pipeline
from app.contracts.source_relocation import SourceRelocation
from app.core.failure_diagnostics import RuntimeFailureDiagnostics
from app.core.time import now_timestamp_ms
from app.modules.automation.application.execution import RecheckMoveAccess
from app.modules.download.infrastructure.transfers import relocate_published_files
from app.modules.imports.infrastructure.readable_resource.source_node_deletion import (
    LibrarySourceNodeDeletionAdapter,
)
from app.modules.imports.infrastructure.readable_resource.task_queue import (
    SqlAlchemyLibraryImportTaskQueue,
)
from app.modules.library.application.admin_folders import RecheckFileMove
from app.modules.library.application.execute_file_moves import ExecuteFileMoveOperation
from app.modules.library.application.file_move_worker import FileMoveWorker
from app.modules.library.infrastructure.admin_folders import recheck_manager_move
from app.modules.library.infrastructure.file_move_index import SqlAlchemyFileMoveIndex
from app.modules.library.infrastructure.file_move_io import SystemMovePublication
from app.modules.library.infrastructure.file_move_operations import (
    SqlAlchemyFileMoveOperations,
)
from app.modules.metadata.infrastructure.writeback_queue import (
    discard_relocated_writebacks,
)
from app.modules.system.infrastructure.automation_settings import (
    SqlAlchemyAutomationSettings,
)


def build_file_move_worker(db: Session) -> FileMoveWorker:
    imports = SqlAlchemyLibraryImportTaskQueue(db)

    def reconcile(change: SourceRelocation) -> None:
        relocate_published_files(db, change)
        imports.reconcile_relocation(change)

    store = SqlAlchemyFileMoveOperations(db)
    files = SystemMovePublication()
    diagnostics = RuntimeFailureDiagnostics(
        logging.getLogger(__name__), "library", lambda: Session(db.get_bind())
    )
    return FileMoveWorker(
        store,
        ExecuteFileMoveOperation(
            store,
            files,
            SqlAlchemyFileMoveIndex(db),
            RecheckFileMove(
                RecheckMoveAccess(
                    build_automation_authorizer(db), SqlAlchemyAutomationSettings(db)
                ),
                lambda actor: recheck_manager_move(db, actor),
            ),
            reconcile,
            lambda change: discard_relocated_writebacks(db, change),
            db,
            now_timestamp_ms,
            lambda: datetime.now(UTC),
            diagnostics,
            LibrarySourceNodeDeletionAdapter(
                build_readable_resource_pipeline(db).delete_source_node
            ).delete_source_node,
        ),
        db,
        now_timestamp_ms,
        diagnostics,
    )
