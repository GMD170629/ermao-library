"""Scoped SQL projections. No eager loading of catalog entities or task payloads."""

from __future__ import annotations

import os
import shutil
from collections import defaultdict
from datetime import datetime
from pathlib import Path

from sqlalchemy import (
    exists,
    func,
    select,
)

from app.core.exception_diagnostics import capture_exception
from app.infrastructure.posix_files import posix
from app.models import (
    Library,
)
from app.models import (
    LibraryBook as Book,
)
from app.models import (
    LibraryImportTask as Task,
)
from app.models import (
    LibraryReadableResource as Resource,
)
from app.models import (
    LibraryResourceAsset as Asset,
)
from app.models import (
    LibrarySourceNode as Node,
)
from app.modules.library.application.admin_overview import (
    DiskSpace,
    FormatCount,
    LibraryFiles,
    LibrarySummary,
)
from app.modules.library.application.source_browser import SourceAccessError
from app.modules.library.infrastructure.admin_predicates import (
    latest_scan_id,
)
from app.modules.library.infrastructure.admin_scope import (
    AdminLibraryScope,
    shared_report,
)
from app.modules.library.infrastructure.source_file_access import open_library_directory


def disk_space(root: str) -> DiskSpace | None:
    """Read filesystem capacity once per configured root, never traverse the files."""
    try:
        path = Path(root).expanduser()
        if os.name == "nt":
            if path.is_symlink() or not path.is_dir():
                return None
            usage = shutil.disk_usage(path)
            return DiskSpace(usage.total, usage.free)
        with open_library_directory(path) as directory:
            stats = posix.fstatvfs(directory)
            return DiskSpace(
                stats.f_blocks * stats.f_frsize, stats.f_bavail * stats.f_frsize
            )
    except (SourceAccessError, OSError) as error:
        capture_exception(error, level="debug")
        return None


class SqlAlchemyAdminOverview(AdminLibraryScope):
    def summary(self, since: datetime) -> tuple[LibrarySummary, ...]:
        # Aggregate independently: a multi-volume book contributes once to book totals.
        books = (
            select(
                Book.library_id,
                func.count().label("books"),
                func.count().filter(Book.created_at >= since).label("added"),
            )
            .where(self._books(None))
            .group_by(Book.library_id)
            .subquery()
        )
        rows = self.db.execute(
            select(
                Library.id,
                Library.name,
                Library.enabled,
                Library.organization_mode,
                books.c.books,
                books.c.added,
                Task.id.label("scan_task_id"),
                Task.state,
                func.coalesce(Task.finished_at, Task.started_at, Task.created_at).label(
                    "last_scan"
                ),
            )
            .outerjoin(books, books.c.library_id == Library.id)
            .outerjoin(Task, Task.id == latest_scan_id())
            .where(Library.id.in_(self._libraries()))
            .order_by(Library.sort_order, Library.created_at.desc(), Library.id.desc())
        ).all()
        if not rows:
            return ()
        formats: dict[str, list[FormatCount]] = defaultdict(list)
        for library_id, item in self._format_counts():
            formats[library_id].append(item)
        return tuple(
            LibrarySummary(
                row.id,
                row.name,
                row.enabled,
                row.organization_mode,
                row.books or 0,
                row.added or 0,
                tuple(formats[row.id]),
                row.scan_task_id,
                row.last_scan,
                row.state,
            )
            for row in rows
        )

    @shared_report
    def _format_counts(self) -> tuple[tuple[str, FormatCount], ...]:
        # Only this projection is independent of the request's seven-day cutoff.
        return tuple(
            (library_id, FormatCount(fmt, count))
            for library_id, fmt, count in self.db.execute(
                select(Resource.library_id, Resource.format, func.count())
                .join(Book, Book.id == Resource.book_id)
                .where(self._readable_resources(None))
                .group_by(Resource.library_id, Resource.format)
                .order_by(Resource.library_id, Resource.format)
            )
        )

    @shared_report
    def files(self) -> tuple[LibraryFiles, ...]:
        # A source file can back multiple resources. Count its observed size once.
        sizes = (
            select(
                Node.library_id,
                func.count().label("files"),
                func.sum(Node.observed_size_bytes).label("size_bytes"),
            )
            .where(
                Node.library_id.in_(self._libraries()),
                Node.physical_kind == "REGULAR_FILE",
                exists(
                    select(Asset.id).where(
                        Asset.source_node_id == Node.id, Asset.import_state == "READY"
                    )
                ),
            )
            .group_by(Node.library_id)
            .subquery()
        )
        return tuple(
            LibraryFiles(
                row.id, row.name, row.root_path, row.files or 0, row.size_bytes or 0
            )
            for row in self.db.execute(
                select(
                    Library.id,
                    Library.name,
                    Library.root_path,
                    sizes.c.files,
                    sizes.c.size_bytes,
                )
                .outerjoin(sizes, sizes.c.library_id == Library.id)
                .where(Library.id.in_(self._libraries()))
                .order_by(sizes.c.size_bytes.desc(), Library.sort_order, Library.id)
            )
        )
