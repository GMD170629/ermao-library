"""Report the effect of restoring an archive, without exposing its records."""

from collections import Counter
from dataclasses import dataclass
from typing import Protocol

from app.modules.backup.application.restore import PreparedRestorePlan


@dataclass(frozen=True, slots=True)
class Inventory:
    users: int
    libraries: int
    books: int
    resources: int
    shelves: int


@dataclass(frozen=True, slots=True)
class MigrationRoot:
    name: str
    root_path: str
    books: int
    readable: bool


@dataclass(frozen=True, slots=True)
class MigrationPreview:
    id: str
    current: Inventory
    incoming: Inventory
    roots: tuple[MigrationRoot, ...]


class MigrationReader(Protocol):
    def validate(self, backup_id: str) -> PreparedRestorePlan: ...
    def readable(self, path: str) -> bool: ...
    def inventory(self) -> Inventory: ...


@dataclass(frozen=True, slots=True)
class PreviewMigration:
    reader: MigrationReader

    def execute(self, backup_id: str) -> MigrationPreview:
        plan = self.reader.validate(backup_id)
        records = {batch.export_key: batch.records for batch in plan.batches}
        by_library = Counter(str(book["libraryId"]) for book in records["books"])
        roots = tuple(
            MigrationRoot(
                name=str(library["name"]),
                root_path=str(library["rootPath"]),
                books=by_library[str(library.get("id"))],
                readable=self.reader.readable(str(library["rootPath"])),
            )
            for library in records["libraries"]
        )
        counts = plan.restored_counts
        return MigrationPreview(
            id=backup_id,
            current=self.reader.inventory(),
            incoming=Inventory(
                users=counts["users"],
                libraries=counts["libraries"],
                books=counts["books"],
                resources=counts["resources"],
                shelves=counts["shelves"],
            ),
            roots=roots,
        )
