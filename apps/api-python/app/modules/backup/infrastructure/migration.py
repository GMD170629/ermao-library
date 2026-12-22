"""Read-only comparison against the same trial restore used for a live restore."""

from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.core.config import Settings
from app.core.exception_diagnostics import capture_exception
from app.models import Library, LibraryBook, LibraryReadableResource, Shelf, User
from app.modules.backup.application.preview import Inventory
from app.modules.backup.application.restore import PreparedRestorePlan
from app.modules.backup.infrastructure.archive import validated_restore
from app.modules.backup.infrastructure.problems import backup_stage
from app.modules.imports.public import LibraryPathError


@dataclass(frozen=True, slots=True)
class ArchiveMigrationReader:
    db: Session
    settings: Settings
    resolve_root: Callable[[object], Path]

    def validate(self, backup_id: str) -> PreparedRestorePlan:
        with backup_stage("validate"):
            _, plan = validated_restore(self.db, self.settings, backup_id)
            return plan

    def readable(self, path: str) -> bool:
        try:
            self.resolve_root(path)
        except (LibraryPathError, OSError, ValueError) as error:
            capture_exception(error, level="debug", persist=False)
            return False
        return True

    def inventory(self) -> Inventory:
        # All counts describe the complete restore scope, including the recycle bin.
        row = self.db.execute(
            select(
                select(func.count()).select_from(User).scalar_subquery().label("users"),
                select(func.count())
                .select_from(Library)
                .scalar_subquery()
                .label("libraries"),
                select(func.count())
                .select_from(LibraryBook)
                .scalar_subquery()
                .label("books"),
                select(func.count())
                .select_from(LibraryReadableResource)
                .scalar_subquery()
                .label("resources"),
                select(func.count())
                .select_from(Shelf)
                .scalar_subquery()
                .label("shelves"),
            )
        ).one()
        return Inventory(
            row.users, row.libraries, row.books, row.resources, row.shelves
        )
