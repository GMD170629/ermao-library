"""Read-only library diagnostics. No scan jobs, cleanup or catalog mutation."""

from collections.abc import Callable
from dataclasses import dataclass
from pathlib import PurePosixPath
from typing import Literal, Protocol

from app.core.authorization import AuthorizationContext
from app.modules.library.domain.file_health import FileProblem

DuplicateMatch = Literal["identity", "isbn"]
GapSource = Literal["all", "series", "volumes"]
MissingField = Literal[
    "all", "title", "author", "cover", "description", "tags", "seriesIndex"
]
QualityIssue = Literal["all", "unreadable", "failed", "empty", "pages", "audio"]
BookProblem = Literal[
    "title",
    "author",
    "cover",
    "description",
    "tags",
    "seriesIndex",
    "unreadable",
    "failed",
    "empty",
    "pages",
    "audio",
]

GROUPS_PER_PAGE = 10
COMPARISON_SIZE = 4
FILE_BATCH_SIZE = 64


@dataclass(frozen=True, slots=True)
class HealthQuery:
    library_id: str | None
    search: str
    page: int
    size: int

    @property
    def offset(self) -> int:
        return (self.page - 1) * self.size


@dataclass(frozen=True, slots=True)
class DuplicateMember:
    id: str
    title: str
    author: str | None
    library_name: str
    path: str


@dataclass(frozen=True, slots=True)
class DuplicateGroup:
    key: str
    books: int
    members: tuple[DuplicateMember, ...]


@dataclass(frozen=True, slots=True)
class HealthCount:
    issue: BookProblem
    count: int


@dataclass(frozen=True, slots=True)
class HealthBook:
    id: str
    title: str
    author: str | None
    library_name: str
    issues: tuple[BookProblem, ...]


@dataclass(frozen=True, slots=True)
class HealthReport:
    items: tuple[HealthBook, ...]
    counts: tuple[HealthCount, ...]
    affected: int
    total: int


@dataclass(frozen=True, slots=True)
class VolumeGap:
    source: Literal["series", "volumes"]
    book_id: str | None
    name: str
    library_name: str | None
    previous: int
    following: int


@dataclass(frozen=True, slots=True)
class IndexedFile:
    node_id: str
    root: str
    path: str
    title: str
    library_name: str
    book_id: str
    size: int | None
    mtime_ns: int | None

    @property
    def suffix(self) -> str:
        return PurePosixPath(self.path).suffix.lower()


@dataclass(frozen=True, slots=True)
class FileFinding:
    book_id: str
    title: str
    library_name: str
    path: str
    issue: FileProblem


@dataclass(frozen=True, slots=True)
class FileBatch:
    total: int | None
    checked: int
    text_samples: int
    next_cursor: str | None
    items: tuple[FileFinding, ...]


class HealthReader(Protocol):
    context: AuthorizationContext

    def duplicates(
        self, query: HealthQuery, match: DuplicateMatch, group: str | None
    ) -> tuple[tuple[DuplicateGroup, ...], bool]: ...
    def incomplete(self, query: HealthQuery, field: MissingField) -> HealthReport: ...
    def quality(self, query: HealthQuery, issue: QualityIssue) -> HealthReport: ...
    def gaps(self, query: HealthQuery, source: GapSource) -> tuple[VolumeGap, ...]: ...
    def files(
        self, library_id: str | None, after: str | None, limit: int
    ) -> tuple[tuple[IndexedFile, ...], int | None]: ...


class InspectFile(Protocol):
    def __call__(self, file: IndexedFile) -> FileProblem | None: ...


@dataclass(frozen=True, slots=True)
class AdminHealth:
    reader: HealthReader
    inspect: InspectFile
    release_read: Callable[[], None]

    def __post_init__(self) -> None:
        if not self.reader.context.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def duplicates(
        self,
        library_id: str | None,
        search: str,
        page: int,
        match: DuplicateMatch,
        group: str | None,
    ) -> tuple[tuple[DuplicateGroup, ...], bool]:
        # Inside a large group keep the first book pinned for each comparison.
        size = COMPARISON_SIZE - 1 if group else GROUPS_PER_PAGE
        return self.reader.duplicates(
            HealthQuery(library_id, search.strip(), page, size), match, group
        )

    def incomplete(self, query: HealthQuery, field: MissingField) -> HealthReport:
        return self.reader.incomplete(query, field)

    def quality(self, query: HealthQuery, issue: QualityIssue) -> HealthReport:
        return self.reader.quality(query, issue)

    def gaps(
        self, query: HealthQuery, source: GapSource
    ) -> tuple[tuple[VolumeGap, ...], bool]:
        rows = self.reader.gaps(query, source)
        return rows[: query.size], len(rows) > query.size

    def files(self, library_id: str | None, after: str | None) -> FileBatch:
        # Release the DB connection before any potentially slow NAS I/O.
        rows, total = self.reader.files(library_id, after, FILE_BATCH_SIZE + 1)
        self.release_read()
        page = rows[:FILE_BATCH_SIZE]
        findings: list[FileFinding] = []
        text_samples = 0
        offline: set[str] = set()
        for file in page:
            # A disconnected mount need only be probed once per batch.
            issue: FileProblem | None = (
                "root" if file.root in offline else self.inspect(file)
            )
            if issue == "root":
                offline.add(file.root)
            if file.suffix == ".txt" and issue in (None, "blank", "encoding"):
                text_samples += 1
            if issue is not None:
                findings.append(
                    FileFinding(
                        file.book_id, file.title, file.library_name, file.path, issue
                    )
                )
        cursor = page[-1].node_id if len(rows) > len(page) else None
        return FileBatch(total, len(page), text_samples, cursor, tuple(findings))
