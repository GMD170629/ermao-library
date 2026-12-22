"""Read-only collection analytics within a manager's library and account scope."""

from collections.abc import Callable
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta, tzinfo
from typing import Literal, Protocol

from app.core.authorization import AuthorizationContext
from app.modules.library.application.admin_overview import FormatCount

Period = Literal["7d", "30d", "12m"]
ReadingState = Literal["UNREAD", "READING", "FINISHED"]
SizeBand = Literal["xs", "sm", "md", "lg", "xl"]
SIZE_BANDS: tuple[tuple[SizeBand, int], ...] = (
    ("xs", 0),
    ("sm", 1 << 20),
    ("md", 10 << 20),
    ("lg", 100 << 20),
    ("xl", 1 << 30),
)


@dataclass(frozen=True, slots=True)
class BookCount:
    id: str
    name: str
    books: int


@dataclass(frozen=True, slots=True)
class Ranking:
    total: int
    top: tuple[BookCount, ...]


@dataclass(frozen=True, slots=True)
class CollectionStats:
    libraries: tuple[BookCount, ...]
    formats: tuple[FormatCount, ...]
    authors: Ranking
    series: Ranking
    tags: Ranking


@dataclass(frozen=True, slots=True)
class Addition:
    id: str
    title: str | None
    author: str | None
    library_name: str
    added_at: datetime


@dataclass(frozen=True, slots=True)
class TrendPoint:
    start: date
    added: int
    cumulative: int


@dataclass(frozen=True, slots=True)
class CollectionTrend:
    previous: int
    points: tuple[TrendPoint, ...]
    selected: date | None
    items: tuple[Addition, ...]


@dataclass(frozen=True, slots=True)
class ReadingBook:
    id: str
    title: str | None
    author: str | None
    library_name: str
    status: ReadingState
    progress_at: datetime | None
    progress_percent: float | None


@dataclass(frozen=True, slots=True)
class ReadingLibrary:
    id: str
    name: str
    unread: int
    reading: int
    finished: int


@dataclass(frozen=True, slots=True)
class ReadingStats:
    libraries: tuple[ReadingLibrary, ...]
    items: tuple[ReadingBook, ...]


@dataclass(frozen=True, slots=True)
class FileCount:
    band: SizeBand
    min_bytes: int
    files: int
    size_bytes: int


@dataclass(frozen=True, slots=True)
class LibraryUsage:
    id: str
    name: str
    files: int
    size_bytes: int


@dataclass(frozen=True, slots=True)
class SourceFile:
    source_node_id: str
    path: str
    library_name: str
    size_bytes: int
    resources: int


@dataclass(frozen=True, slots=True)
class SpaceStats:
    bands: tuple[FileCount, ...]
    libraries: tuple[LibraryUsage, ...]
    largest_bytes: int
    items: tuple[SourceFile, ...]


class AnalyticsReader(Protocol):
    context: AuthorizationContext

    def stats(self, library_id: str | None) -> CollectionStats: ...
    def additions(
        self,
        library_id: str | None,
        previous: datetime,
        starts: tuple[datetime, ...],
        until: datetime,
    ) -> dict[int, int]: ...
    def added_books(
        self,
        library_id: str | None,
        start: datetime,
        until: datetime,
        offset: int,
        limit: int,
    ) -> tuple[Addition, ...]: ...
    def reading(
        self,
        library_id: str | None,
        status: ReadingState | None,
        offset: int,
        limit: int,
    ) -> ReadingStats: ...
    def space(
        self, library_id: str | None, band: SizeBand | None, offset: int, limit: int
    ) -> SpaceStats: ...


def _calendar_start(today: date, period: Period, ago: int, zone: tzinfo) -> datetime:
    # Calculate local midnights separately, including months and days with DST changes.
    if period == "12m":
        year, month = divmod(today.year * 12 + today.month - 1 - ago, 12)
        start = date(year, month + 1, 1)
    else:
        start = today - timedelta(days=ago)
    return datetime.combine(start, time.min, tzinfo=zone)


@dataclass(frozen=True, slots=True)
class AdminAnalytics:
    reader: AnalyticsReader
    now: Callable[[], datetime]

    def __post_init__(self) -> None:
        if not self.reader.context.can_manage_system:
            raise PermissionError("SYSTEM_MANAGER_REQUIRED")

    def stats(self, library_id: str | None) -> CollectionStats:
        return self.reader.stats(library_id)

    def trends(
        self,
        library_id: str | None,
        period: Period,
        zone: tzinfo,
        bucket: date | None,
        page: int,
        size: int,
    ) -> CollectionTrend:
        now = self.now()
        today = now.astimezone(zone).date()
        length = {"7d": 7, "30d": 30, "12m": 12}[period]
        starts = tuple(
            _calendar_start(today, period, ago, zone) for ago in reversed(range(length))
        )
        previous = _calendar_start(today, period, 2 * length - 1, zone)
        # Exclusive upper bound with the database's millisecond precision.
        until = now + timedelta(milliseconds=1)
        counts = self.reader.additions(library_id, previous, starts, until)
        cumulative = counts.get(-2, 0) + counts.get(-1, 0)
        points: list[TrendPoint] = []
        selected = None
        first, end = starts[0], until
        for index, start in enumerate(starts):
            added = counts.get(index, 0)
            cumulative += added
            points.append(TrendPoint(start.date(), added, cumulative))
            if bucket == start.date():
                selected = bucket
                first = start
                if index + 1 < length:
                    end = starts[index + 1]
        total = sum(
            point.added for point in points if not selected or selected == point.start
        )
        offset = (page - 1) * size
        items = (
            self.reader.added_books(library_id, first, end, offset, size)
            if offset < total
            else ()
        )
        return CollectionTrend(counts.get(-1, 0), tuple(points), selected, items)

    def reading(
        self, library_id: str | None, status: ReadingState | None, page: int, size: int
    ) -> ReadingStats:
        return self.reader.reading(library_id, status, (page - 1) * size, size)

    def space(
        self, library_id: str | None, band: SizeBand | None, page: int, size: int
    ) -> SpaceStats:
        return self.reader.space(library_id, band, (page - 1) * size, size)
