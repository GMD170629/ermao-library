from __future__ import annotations

from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import TypeVar

from sqlalchemy import MetaData, Table, event, insert
from sqlalchemy.orm import Session

from app.core.authorization import AuthorizationContext
from app.models import (
    LibraryBook,
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibrarySourceNode,
    ReaderResourceProgressV5,
)
from app.models.auth import User, UserLibraryAccess
from app.modules.library.application.book_list import BookListQuery
from app.modules.library.application.bookshelf import ListBookshelfItems
from app.modules.library.infrastructure.book_list import list_books
from app.modules.library.infrastructure.bookshelf import SqlAlchemyBookshelfItemQueries
from app.modules.library.infrastructure.dashboard import (
    SqlAlchemyDashboardActivityQueries,
    continue_reading_progress,
)
from app.modules.library.infrastructure.groupings import (
    SqlAlchemyLibraryGroupingQueries,
)
from app.modules.reader.infrastructure.v5_library_queries import (
    SqlAlchemyReaderV5LibraryPresentationQueries,
)

_ResultT = TypeVar("_ResultT")


def test_full_dashboard_projection_only_visits_selected_books(
    db_session: Session,
) -> None:
    _seed_manual_library(db_session, book_count=10_000)
    context = AuthorizationContext("dashboard-admin", True, True, True, (), 1)
    reader = SqlAlchemyReaderV5LibraryPresentationQueries(db_session)
    activity = SqlAlchemyDashboardActivityQueries(db_session, reader_queries=reader)
    shelf = SqlAlchemyBookshelfItemQueries(db_session, reader_queries=reader)
    result, steps = _sqlite_vm_steps(
        db_session,
        lambda: shelf.list_items(
            context=context,
            book_ids=activity.recent_book_ids(context=context, limit=10),
        ),
    )
    assert len(result) == 10
    assert steps < 10_000
    empty, empty_steps = _sqlite_vm_steps(
        db_session,
        lambda: shelf.list_items(
            context=context,
            book_ids=(),
        ),
    )
    assert empty == () and empty_steps == 0


def _seed_manual_library(db: Session, *, book_count: int) -> None:
    now = datetime.now(UTC)
    # This seed also runs on revision 0056, before externalEntries was added.
    schema = MetaData()
    books = Table(
        LibraryBookMetadata.__tablename__, schema, autoload_with=db.connection()
    )
    resources = Table(
        LibraryReadableResourceMetadata.__tablename__,
        schema,
        autoload_with=db.connection(),
    )
    timestamp = int(now.timestamp() * 1000)
    chunk_size = 500
    for start in range(0, book_count, chunk_size):
        stop = min(book_count, start + chunk_size)
        db.execute(
            insert(LibrarySourceNode),
            [
                {
                    "id": f"scale-book-node-{index:06d}",
                    "library_id": "test-library",
                    "relative_path": f"scale-book-{index:06d}/",
                    "path_key": "v1:" + f"{index:064x}",
                    "name": f"scale-book-{index:06d}",
                    "physical_kind": "DIRECTORY",
                    "observed_size_bytes": None,
                    "observed_mtime_ns": 1,
                    "observed_at": now,
                    "created_at": now,
                    "updated_at": now,
                }
                for index in range(start, stop)
            ],
        )
        db.execute(
            insert(LibrarySourceNode),
            [
                {
                    "id": f"scale-resource-node-{index:06d}",
                    "library_id": "test-library",
                    "relative_path": f"scale-book-{index:06d}.epub",
                    "path_key": "v1:" + f"{book_count + index:064x}",
                    "name": f"scale-book-{index:06d}.epub",
                    "physical_kind": "REGULAR_FILE",
                    "observed_size_bytes": 10,
                    "observed_mtime_ns": 1,
                    "observed_at": now,
                    "created_at": now,
                    "updated_at": now,
                }
                for index in range(start, stop)
            ],
        )
        db.execute(
            insert(LibraryBook),
            [
                {
                    "id": f"scale-book-{index:06d}",
                    "library_id": "test-library",
                    "source_node_id": f"scale-book-node-{index:06d}",
                    "visibility_state": "VISIBLE",
                    "curation_state": "PENDING",
                    "created_at": now,
                    "updated_at": now,
                }
                for index in range(start, stop)
            ],
        )
        db.execute(
            books.insert(),
            [
                {
                    "bookId": f"scale-book-{index:06d}",
                    "title": f"Scale book {index}",
                    "normalizedTitle": f"scalebook{index}",
                    "author": "Scale author",
                    "normalizedAuthor": "scaleauthor",
                    "createdAt": timestamp,
                    "updatedAt": timestamp,
                }
                for index in range(start, stop)
            ],
        )
        db.execute(
            insert(LibraryReadableResource),
            [
                {
                    "id": f"scale-resource-{index:06d}",
                    "library_id": "test-library",
                    "book_id": f"scale-book-{index:06d}",
                    "source_node_id": f"scale-resource-node-{index:06d}",
                    "adapter_id": "epub-file",
                    "adapter_version": "1",
                    "format": "EPUB",
                    "enablement_state": "ENABLED",
                    "import_state": "READY",
                    "created_at": now,
                    "updated_at": now,
                }
                for index in range(start, stop)
            ],
        )
        db.execute(
            resources.insert(),
            [
                {
                    "resourceId": f"scale-resource-{index:06d}",
                    "title": f"Scale book {index}",
                    "resourceIndex": 0,
                    "createdAt": timestamp,
                    "updatedAt": timestamp,
                }
                for index in range(start, stop)
            ],
        )
        db.execute(
            insert(LibraryResourceAsset),
            [
                {
                    "id": f"scale-asset-{index:06d}",
                    "library_id": "test-library",
                    "resource_id": f"scale-resource-{index:06d}",
                    "source_node_id": f"scale-resource-node-{index:06d}",
                    "source_node_physical_kind": "REGULAR_FILE",
                    "role": "PRIMARY",
                    "import_state": "READY",
                    "sequence_index": 0,
                    "sort_key": "0",
                    "created_at": now,
                    "updated_at": now,
                }
                for index in range(start, stop)
            ],
        )
    db.commit()


def _sqlite_vm_steps(
    db: Session, operation: Callable[[], _ResultT]
) -> tuple[_ResultT, int]:
    driver_connection = db.connection().connection.driver_connection
    callback_count = 0

    def count_steps() -> int:
        nonlocal callback_count
        callback_count += 1
        return 0

    step_interval = 1_000
    driver_connection.set_progress_handler(count_steps, step_interval)
    try:
        result = operation()
    finally:
        driver_connection.set_progress_handler(None, 0)
    return result, callback_count * step_interval


def test_indexed_pages_batch_count_and_offset_callbacks_only(
    db_session: Session,
) -> None:
    db = db_session
    _seed_manual_library(db, book_count=41)
    user = User(
        id="pages",
        account="pages@example.test",
        name="Pages",
        role="admin",
        password_hash="test",
    )
    db.add(user)
    db.commit()
    reader = SqlAlchemyReaderV5LibraryPresentationQueries(db)
    batched = []

    def observe(_connection, _cursor, sql, _params, context, _many):
        if context.execution_options.get("sqlite_bulk_read"):
            batched.append(sql)

    event.listen(db.get_bind(), "before_cursor_execute", observe)
    try:
        ids = []
        for page, expected in [(1, 1), (2, 2), (3, 2), (4, 2), (5, 1), (6, 1)]:
            batched.clear()
            result = list_books(
                db,
                user,
                BookListQuery(
                    page, 10, sort="recent_import", projection="import-status"
                ),
                reader_queries=reader,
            )
            assert result.total == 41
            assert len(batched) == expected
            assert "count(" in batched[0].lower()
            ids.extend(book["id"] for book in result.books)
        assert len(ids) == len(set(ids)) == 41
    finally:
        event.remove(db.get_bind(), "before_cursor_execute", observe)


def test_member_recent_import_listing_has_bounded_query_work(
    db_session: Session,
) -> None:
    user = User(
        id="scale-member",
        account="scale-member@example.test",
        name="Scale member",
        password_hash="test",
        role="member",
        can_view_manual_imports=True,
    )
    db_session.add_all(
        [
            user,
            UserLibraryAccess(user_id=user.id, library_id="test-library"),
        ]
    )
    _seed_manual_library(db_session, book_count=2_000)
    reader_queries = SqlAlchemyReaderV5LibraryPresentationQueries(db_session)

    result, vm_steps = _sqlite_vm_steps(
        db_session,
        lambda: list_books(
            db_session,
            user,
            BookListQuery(
                page=1,
                requested_page_size=50,
                visibility="active",
                sort="recent_import",
                sort_direction="desc",
            ),
            reader_queries=reader_queries,
        ),
    )

    assert result.total == 2_000
    assert len(result.books) == 50
    assert vm_steps < 1_000_000

    context = AuthorizationContext(
        user_id=user.id,
        is_admin=False,
        can_manage_system=False,
        can_view_manual_imports=True,
        library_ids=("test-library",),
        authz_version=1,
    )
    recent, recent_vm_steps = _sqlite_vm_steps(
        db_session,
        lambda: SqlAlchemyDashboardActivityQueries(
            db_session, reader_queries=reader_queries
        ).recent_book_ids(context=context, limit=10),
    )

    assert len(recent) == 10
    assert recent_vm_steps < 5_000

    select_count = 0

    def count_selects(
        _connection: object,
        _cursor: object,
        statement: str,
        _parameters: object,
        _context: object,
        _executemany: bool,
    ) -> None:
        nonlocal select_count
        if statement.lstrip().upper().startswith(("SELECT", "WITH")):
            select_count += 1

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", count_selects)
    try:
        views = ListBookshelfItems(
            SqlAlchemyBookshelfItemQueries(
                db_session,
                reader_queries=reader_queries,
            )
        ).execute(
            context=context,
            book_ids=recent,
        )
    finally:
        event.remove(engine, "before_cursor_execute", count_selects)

    assert len(views) == 10
    # The v5 presentation batch is an explicit third read alongside the
    # bookshelf book/resource queries; it remains constant-time (no N+1).
    assert select_count == 3

    filtered_result, filtered_vm_steps = _sqlite_vm_steps(
        db_session,
        lambda: list_books(
            db_session,
            user,
            BookListQuery(
                page=1,
                requested_page_size=50,
                visibility="active",
                sort="recent_import",
                sort_direction="desc",
                status="UNREAD",
            ),
            reader_queries=reader_queries,
        ),
    )

    assert filtered_result.total == 2_000
    assert len(filtered_result.books) == 50
    assert filtered_vm_steps < 1_500_000

    now = datetime.now(UTC)
    author_count = 100
    db_session.execute(
        insert(LibraryFacet),
        [
            {
                "id": f"scale-author-{index:03d}",
                "kind": "AUTHOR",
                "name": f"Scale author {index:03d}",
                "normalized_name": f"scaleauthor{index:03d}",
                "aliases": "[]",
                "created_at": now,
                "updated_at": now,
            }
            for index in range(author_count)
        ],
    )
    db_session.execute(
        insert(LibraryBookFacet),
        [
            {
                "facet_id": f"scale-author-{index % author_count:03d}",
                "book_id": f"scale-book-{index:06d}",
                "sort_order": 0,
                "created_at": now,
            }
            for index in range(2_000)
        ],
    )
    db_session.commit()
    grouping_page, grouping_vm_steps = _sqlite_vm_steps(
        db_session,
        lambda: SqlAlchemyLibraryGroupingQueries(db_session).list_groupings(
            kind="AUTHOR",
            context=context,
            search="",
            page=1,
            page_size=48,
        ),
    )

    assert grouping_page.total == author_count
    assert len(grouping_page.groups) == 48
    assert grouping_vm_steps < 2_000_000


def test_continue_reading_does_not_scan_every_visible_resource(
    db_session: Session,
) -> None:
    user = User(
        id="scale-reader",
        account="scale-reader@example.test",
        name="Scale reader",
        password_hash="test",
        role="admin",
    )
    db_session.add(user)
    _seed_manual_library(db_session, book_count=2_000)
    reader_queries = SqlAlchemyReaderV5LibraryPresentationQueries(db_session)
    now = datetime.now(UTC)
    db_session.add(
        ReaderResourceProgressV5(
            id="scale-reader-progress",
            user_id=user.id,
            resource_id="scale-resource-001999",
            client_id="scale-reader-client",
            mutation_id="00000000-0000-4000-8000-000000000021",
            locator_json="{}",
            presentation_json=(
                '{"chapter":null,"currentHref":null,"displayPercent":40,'
                '"page":null,"playback":null,"totalProgression":0.4}'
            ),
            display_percent=40,
            total_progression=0.4,
            captured_at=now,
            revision=1,
            updated_at=now,
        )
    )
    db_session.commit()
    context = AuthorizationContext(
        user_id=user.id,
        is_admin=True,
        can_manage_system=True,
        can_view_manual_imports=True,
        library_ids=(),
        authz_version=1,
    )

    select_parameter_counts: list[int] = []

    def record_select(
        _connection: object,
        _cursor: object,
        statement: str,
        parameters: tuple[object, ...],
        _context: object,
        _executemany: bool,
    ) -> None:
        if statement.lstrip().upper().startswith("SELECT"):
            select_parameter_counts.append(len(parameters))

    engine = db_session.get_bind()
    event.listen(engine, "before_cursor_execute", record_select)
    try:
        progress, vm_steps = _sqlite_vm_steps(
            db_session,
            lambda: continue_reading_progress(
                db_session,
                context,
                user.id,
                reader_queries=reader_queries,
            ),
        )
    finally:
        event.remove(engine, "before_cursor_execute", record_select)

    assert progress is not None
    assert progress["bookId"] == "scale-book-001999"
    assert progress["resourceId"] == "scale-resource-001999"
    assert vm_steps < 10_000
    assert select_parameter_counts
    assert max(select_parameter_counts) < 10

    db_session.add_all(
        ReaderResourceProgressV5(
            id=f"scale-reader-progress-{index}",
            user_id=user.id,
            resource_id=f"scale-resource-{index:06d}",
            client_id="scale-reader-client",
            mutation_id=f"00000000-0000-4000-8000-{index:012d}",
            locator_json="{}",
            presentation_json=(
                '{"chapter":null,"currentHref":null,"displayPercent":40,'
                '"page":null,"playback":null,"totalProgression":0.4}'
            ),
            display_percent=percent,
            total_progression=0.4,
            captured_at=now + timedelta(minutes=minutes),
            revision=1,
            updated_at=now + timedelta(minutes=minutes),
        )
        for index, percent, minutes in ((1998, 100, 1), (1997, 20, 2))
    )
    hidden_book = db_session.get(LibraryBook, "scale-book-001997")
    assert hidden_book is not None
    hidden_book.visibility_state = "HIDDEN"
    db_session.commit()

    assert (
        continue_reading_progress(
            db_session, context, user.id, reader_queries=reader_queries
        )["resourceId"]
        == "scale-resource-001999"
    )
    no_access = AuthorizationContext(
        user_id=user.id,
        is_admin=False,
        can_manage_system=False,
        can_view_manual_imports=False,
        library_ids=(),
        authz_version=1,
    )
    assert (
        continue_reading_progress(
            db_session, no_access, user.id, reader_queries=reader_queries
        )
        is None
    )

    original_progress = db_session.get(
        ReaderResourceProgressV5, "scale-reader-progress"
    )
    assert original_progress is not None
    original_progress.display_percent = 100
    db_session.commit()
    assert (
        continue_reading_progress(
            db_session, context, user.id, reader_queries=reader_queries
        )["resourceId"]
        == "scale-resource-001998"
    )
