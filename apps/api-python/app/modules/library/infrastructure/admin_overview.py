"""Scoped SQL projections. No eager loading of catalog entities or task payloads."""

from __future__ import annotations

import os
import shutil
from collections import defaultdict
from datetime import datetime
from pathlib import Path
from typing import cast

from sqlalchemy import (
    ColumnElement,
    and_,
    case,
    exists,
    func,
    literal,
    select,
    union_all,
)

from app.core.exception_diagnostics import capture_exception
from app.models import (
    Library,
    OrganizeJob,
)
from app.models import (
    LibraryBook as Book,
)
from app.models import (
    LibraryBookMetadata as Metadata,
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
    ChangeFilter,
    ChangeKind,
    DiskSpace,
    FormatCount,
    IssueCounts,
    IssueItem,
    IssueKind,
    LibraryChange,
    LibraryFiles,
    LibrarySummary,
)
from app.modules.library.application.source_browser import SourceAccessError
from app.modules.library.infrastructure.admin_predicates import (
    book_problems,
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
            stats = os.fstatvfs(directory)
            return DiskSpace(
                stats.f_blocks * stats.f_frsize, stats.f_bavail * stats.f_frsize
            )
    except (SourceAccessError, OSError) as error:
        capture_exception(error, level="debug")
        return None


def _reviewing() -> ColumnElement[bool]:
    return and_(OrganizeJob.status == "REVIEWING", Book.curation_state != "DISMISSED")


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

    def changes(
        self,
        library_id: str | None,
        kind: ChangeFilter,
        since: datetime | None,
        offset: int,
        limit: int,
    ) -> tuple[LibraryChange, ...]:
        # Use the original addition and the most recent metadata update; these
        # timestamps cannot reconstruct intervening edits or deleted books.
        sources = []
        if kind in ("all", "added"):
            added = select(
                Book.id.label("key"),
                Book.library_id.label("library_id"),
                Book.created_at.label("at"),
                literal("added").label("kind"),
            ).where(self._books(library_id))
            if since:
                added = added.where(Book.created_at >= since)
            sources.append(added)
        if kind in ("all", "metadata"):
            metadata = (
                select(
                    Book.id.label("key"),
                    Book.library_id.label("library_id"),
                    Metadata.updated_at.label("at"),
                    literal("metadata").label("kind"),
                )
                .join(Metadata, Metadata.book_id == Book.id)
                .where(
                    self._books(library_id), Metadata.updated_at > Metadata.created_at
                )
            )
            if since:
                metadata = metadata.where(Metadata.updated_at >= since)
            sources.append(metadata)
        if kind in ("all", "scan"):
            scans = select(
                Task.id.label("key"),
                Task.library_id.label("library_id"),
                Task.finished_at.label("at"),
                case((Task.state == "FAILED", "scan_failed"), else_="scanned").label(
                    "kind"
                ),
            ).where(
                Task.library_id.in_(self._libraries(library_id)),
                Task.kind == "SCAN_LIBRARY",
                Task.state.in_(("FAILED", "SUCCEEDED")),
                Task.finished_at.is_not(None),
            )
            if since:
                scans = scans.where(Task.finished_at >= since)
            sources.append(scans)
        events = union_all(*sources).subquery()
        page = (
            select(events)
            .order_by(events.c.at.desc(), events.c.key.desc(), events.c.kind)
            .limit(limit)
            .offset(offset)
            .subquery()
        )
        rows = self.db.execute(
            select(
                page.c.kind,
                page.c.key,
                Library.name,
                page.c.at,
                Metadata.title,
                Metadata.author,
            )
            .select_from(page)
            .join(Library, Library.id == page.c.library_id)
            .outerjoin(
                Metadata,
                and_(
                    page.c.kind.in_(("added", "metadata")),
                    Metadata.book_id == page.c.key,
                ),
            )
            .order_by(page.c.at.desc(), page.c.key.desc(), page.c.kind)
        )
        return tuple(
            LibraryChange(
                cast(ChangeKind, row.kind),
                row.key,
                row.name,
                row.at,
                row.title,
                row.author,
            )
            for row in rows
        )

    def _failed(self, library_id: str | None) -> ColumnElement[bool]:
        # A retry is a new record. Only the newest attempt for the same source
        # and work type is actionable, even when older failures remain in history.
        failed = and_(
            Task.library_id.in_(self._libraries(library_id)),
            Task.state == "FAILED",
            Task.superseded_by_task_id.is_(None),
        )
        # Limit the ranking to sources with failures. The composite FK fixes
        # their library. Scans have no source node, so scope them by library.
        sources = select(Task.source_node_id).where(
            failed, Task.source_node_id.is_not(None)
        )
        libraries = select(Task.library_id).where(failed, Task.kind == "SCAN_LIBRARY")
        attempts = select(
            Task.id,
            func.row_number()
            .over(
                partition_by=(
                    Task.library_id,
                    Task.kind,
                    Task.source_node_id,
                    Task.resource_id,
                    Task.scan_scopes,
                ),
                order_by=(Task.created_at.desc(), Task.id.desc()),
            )
            .label("position"),
        )
        ranked = union_all(
            attempts.where(Task.source_node_id.in_(sources)),
            attempts.where(Task.kind == "SCAN_LIBRARY", Task.library_id.in_(libraries)),
        ).subquery()
        return and_(
            failed, Task.id.in_(select(ranked.c.id).where(ranked.c.position == 1))
        )

    @shared_report
    def issue_counts(self, library_id: str | None) -> IssueCounts:
        problems = book_problems()
        review = (
            select(func.count())
            .select_from(OrganizeJob)
            .join(Book, Book.id == OrganizeJob.book_id)
            .where(self._books(library_id), _reviewing())
            .scalar_subquery()
        )
        failed = (
            select(func.count())
            .select_from(Task)
            .where(self._failed(library_id))
            .scalar_subquery()
        )
        row = self.db.execute(
            select(
                failed.label("failed"),
                review.label("review"),
                *(
                    func.count().filter(predicate).label(key)
                    for key, predicate in problems.items()
                ),
            )
            .select_from(Book)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(self._books(library_id))
        ).one()
        return IssueCounts(
            row.failed, row.review, row.unreadable, row.author, row.cover
        )

    def issue_items(
        self, library_id: str | None, kind: IssueKind, offset: int, limit: int
    ) -> tuple[IssueItem, ...]:
        if kind == "import":
            query = (
                select(
                    Task.id,
                    Library.name,
                    Node.name.label("title"),
                    func.coalesce(Task.finished_at, Task.created_at).label("at"),
                )
                .join(Library, Library.id == Task.library_id)
                .outerjoin(Node, Node.id == Task.source_node_id)
                .where(self._failed(library_id))
                .order_by(Task.created_at.desc(), Task.id.desc())
            )
        else:
            target = OrganizeJob if kind == "review" else Book
            query = (
                select(
                    target.id,
                    Library.name,
                    Metadata.title,
                    target.updated_at.label("at"),
                )
                .select_from(Book)
                .join(Library, Library.id == Book.library_id)
                .outerjoin(Metadata, Metadata.book_id == Book.id)
                .where(self._books(library_id))
                .order_by(target.updated_at.desc(), target.id.desc())
            )
            if kind == "review":
                query = query.join(OrganizeJob, OrganizeJob.book_id == Book.id).where(
                    _reviewing()
                )
            else:
                query = query.where(book_problems()[kind])
        return tuple(
            IssueItem(row.id, row.name, row.title, row.at)
            for row in self.db.execute(query.limit(limit).offset(offset))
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
