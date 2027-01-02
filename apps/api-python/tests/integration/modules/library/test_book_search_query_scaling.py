from concurrent.futures import Future, ThreadPoolExecutor
from datetime import UTC, datetime
from threading import Event

import pytest
import sqlalchemy as sa
from alembic import command
from alembic.operations import Operations
from alembic.runtime.migration import MigrationContext

from app.db.runner import alembic_config_for_engine
from app.db.sqlite import create_sqlite_engine
from app.models import (
    Library,
    LibraryBook,
    LibraryBookMetadata,
    LibrarySourceNode,
    User,
    UserLibraryAccess,
)
from app.modules.library.application.book_list import BookListQuery
from app.modules.library.application.filter_ast import FilterCondition, FilterExpression
from app.modules.library.infrastructure import concurrent_reads
from app.modules.library.infrastructure.book_list import list_books
from app.modules.library.infrastructure.book_search import (
    book_matches_search,
    matching_search_book_ids,
)
from app.modules.library.infrastructure.books import (
    book_ids_statement,
    selected_book_ids_statement,
)
from app.modules.reader.infrastructure.v5_library_queries import (
    SqlAlchemyReaderV5LibraryPresentationQueries,
)
from tests.contract.api.test_library_smart_filters import _book
from tests.integration.modules.library.test_dashboard_query_scaling import (
    _seed_manual_library,
    _sqlite_vm_steps,
)


@pytest.mark.parametrize("fail", [False, True])
def test_overlapping_pages_share_only_inflight_keys_and_release_on_error(
    db_session, monkeypatch, fail
):
    from sqlalchemy.orm import Session

    _seed_manual_library(db_session, book_count=20)
    for role in ("admin", "member"):
        db_session.add(
            User(
                id=role,
                account=f"{role}@example.test",
                name=role,
                role=role,
                password_hash="test",
            )
        )
    db_session.commit()
    engine = db_session.get_bind()
    query = BookListQuery(1, 10, sort="title", projection="import-status")
    started, waiting, release = Event(), Event(), Event()
    pages = []

    class WaitingFuture(Future):
        def result(self, timeout=None):
            waiting.set()
            return super().result(timeout)

    monkeypatch.setattr(concurrent_reads, "Future", WaitingFuture)

    def hold_first(_c, _cursor, sql, _params, _context, _many):
        if "matching_page AS" not in sql:
            return
        pages.append(sql)
        if len(pages) == 1:
            started.set()
            assert release.wait(10)
            if fail:
                raise RuntimeError("page failed")

    def request(role):
        with Session(engine) as db:
            return list_books(
                db,
                db.get(User, role),
                query,
                reader_queries=SqlAlchemyReaderV5LibraryPresentationQueries(db),
            )

    sa.event.listen(engine, "before_cursor_execute", hold_first)
    try:
        with ThreadPoolExecutor(max_workers=2) as pool:
            first = pool.submit(request, "admin")
            try:
                assert started.wait(5)
                second = pool.submit(request, "admin")
                assert waiting.wait(5)
                assert request("member").total == 0
                assert len(pages) == 2
            finally:
                release.set()
            if fail:
                for job in (first, second):
                    with pytest.raises(RuntimeError, match="page failed"):
                        job.result(timeout=5)
            else:
                assert first.result(timeout=5) == second.result(timeout=5)
        assert request("admin").total == 20
        assert len(pages) == 3
    finally:
        sa.event.remove(engine, "before_cursor_execute", hold_first)


@pytest.mark.parametrize("sort", ["title", "recent_read"])
def test_missing_substring_uses_index_without_catalog_scan(db_session, sort):
    db = db_session
    _seed_manual_library(db, book_count=5000)
    user = User(
        id="empty-search",
        account="empty@example.test",
        name="Empty",
        role="admin",
        password_hash="test",
    )
    db.add(user)
    db.commit()
    db.connection().exec_driver_sql("ANALYZE")
    result, steps = _sqlite_vm_steps(
        db,
        lambda: list_books(
            db,
            user,
            BookListQuery(
                1, 20, search="NASPERF-flac-", sort=sort, projection="import-status"
            ),
            reader_queries=SqlAlchemyReaderV5LibraryPresentationQueries(db),
        ),
    )
    assert result.total == 0 and result.books == []
    assert steps < 5000, steps


def test_substring_index_preserves_like_unicode_null_and_wildcard_semantics(db_session):
    db = db_session
    samples = [
        "ASCII ABC",
        "École café",
        "中文阅读器💡",
        "Straße",
        "a%b_c",
        "Other",
        'a"b OR c*d',
        "abc bcd cde",
        "abcde",
        '"""',
        "abcabc",
        "abc",
        "Kelvin",
        "Kelvin",
        "abc\0tail",
    ]
    _seed_manual_library(db, book_count=len(samples))
    for index, title in enumerate(samples):
        metadata = db.get(LibraryBookMetadata, f"scale-book-{index:06d}")
        metadata.title = title
        metadata.author = "Writer ABC" if index == 1 else None
        metadata.series_name = "Series 中文" if index == 2 else None
        metadata.description = "Description abc" if index == 3 else None
    db.commit()
    for term in [
        "ABC",
        "école",
        "café",
        "阅读器",
        "中文",
        "💡",
        "straße",
        "strasse",
        "%b_c",
        "a%b",
        "_",
        "%%",
        "abc\0",
        'a"b',
        '"""',
        "b OR c*",
        "abcde",
        "abc%def",
        "abc_bcd",
        "abcabc",
        "Writer ABC",
        "Series",
        "Description",
        "kel",
        "tail",
    ]:
        term = term.casefold()
        pattern = f"%{term}%"
        expected = set(
            db.scalars(
                sa.select(LibraryBookMetadata.book_id).where(
                    sa.or_(
                        sa.func.lower(LibraryBookMetadata.title).like(pattern),
                        *(
                            sa.func.lower(sa.func.coalesce(field, "")).like(pattern)
                            for field in (
                                LibraryBookMetadata.author,
                                LibraryBookMetadata.series_name,
                                LibraryBookMetadata.description,
                            )
                        ),
                    )
                )
            )
        )
        candidates = matching_search_book_ids(term)
        assert sorted(db.scalars(candidates)) == sorted(expected), term
        selected = book_ids_statement(
            [LibraryBook.library_id == "test-library"], candidates=candidates
        )
        assert sorted(db.scalars(selected)) == sorted(expected), term
        if term in ("中文", "abc\0"):
            assert "GROUP BY" not in str(selected)
        assert (
            set(
                db.scalars(
                    sa.select(LibraryBook.id).where(
                        book_matches_search(LibraryBook.id, term)
                    )
                )
            )
            == expected
        ), term
    metadata = db.get(LibraryBookMetadata, "scale-book-000000")
    metadata.title = "replacement unique"
    db.flush()
    assert set(db.scalars(matching_search_book_ids("replacement"))) == {
        metadata.book_id
    }
    db.rollback()
    assert not list(db.scalars(matching_search_book_ids("replacement")))
    db.delete(db.get(LibraryBookMetadata, "scale-book-000001"))
    db.commit()
    assert not list(db.scalars(matching_search_book_ids("writer")))


def test_grouped_candidates_keep_sparse_authorized_pages_and_title_ties(db_session):
    db = db_session
    _seed_manual_library(db, book_count=500)
    actor = User(
        id="scoped",
        account="scoped@example.test",
        name="Scoped",
        role="member",
        password_hash="test",
    )
    db.add_all(
        [
            actor,
            Library(
                id="small", name="Small", root_path="/small", organization_mode="FLAT"
            ),
        ]
    )
    db.flush()
    db.add(UserLibraryAccess(user_id=actor.id, library_id="small"))
    for key in ("c", "b", "a"):
        title = "Scale 中文阅读" + ("2" if key == "c" else "1")
        _book(db, book_id=key, title=title, author=title, library_id="small")
    _book(
        db,
        book_id="hidden",
        title="Scale 中文阅读3",
        author=None,
        library_id="small",
        visibility_state="HIDDEN",
    )
    db.commit()

    for term in ("scale", "中文", "中文阅读", "Scale%阅读_", "Scale_中文%"):
        for page, expected in ((1, ["c", "a"]), (2, ["b"]), (3, [])):
            query = BookListQuery(
                page,
                2,
                sort="title",
                sort_direction="desc",
                search=term,
                projection="import-status",
            )
            result = list_books(
                db,
                actor,
                query,
                reader_queries=SqlAlchemyReaderV5LibraryPresentationQueries(db),
            )
            assert result.total == 3 and [b["id"] for b in result.books] == expected, (
                term
            )


@pytest.mark.parametrize("partial", [False, True])
def test_substring_index_migration_backfills_and_restarts(tmp_path, partial):
    from sqlalchemy.orm import Session

    engine = create_sqlite_engine(tmp_path / "substring.sqlite3")
    try:
        config = alembic_config_for_engine(engine)
        command.upgrade(config, "0056_resource_identity_cover")
        with Session(engine) as db:
            db.execute(
                sa.insert(Library),
                [
                    {
                        "id": "test-library",
                        "name": "Test",
                        "root_path": "/test",
                        "organization_mode": "FLAT",
                    }
                ],
            )
            db.commit()
            _seed_manual_library(db, book_count=2)
        if partial:
            with engine.begin() as connection:
                connection.execute(
                    sa.DDL(
                        'CREATE VIRTUAL TABLE "LibraryBookSearch" USING fts5("bookId" UNINDEXED, title, author, "seriesName", description, tokenize=trigram, detail=none)'
                    )
                )
        command.upgrade(config, "head")
        command.upgrade(config, "head")
        with Session(engine) as db:
            assert len(list(db.scalars(matching_search_book_ids("scale")))) == 2
    finally:
        engine.dispose()


@pytest.mark.parametrize("partial", [False, True])
def test_title_page_migration_restarts_and_downgrades(tmp_path, partial):
    engine = create_sqlite_engine(tmp_path / "title.sqlite3")
    name, table, columns = (
        "LibraryBookMetadata_title_page_idx",
        "LibraryBookMetadata",
        ["title", "bookId"],
    )
    try:
        config = alembic_config_for_engine(engine)
        command.upgrade(config, "0061_search_date_cover")
        if partial:
            with engine.begin() as connection:
                Operations(MigrationContext.configure(connection)).create_index(
                    name, table, columns
                )
        command.upgrade(config, "head")
        command.upgrade(config, "head")
        assert (
            next(i for i in sa.inspect(engine).get_indexes(table) if i["name"] == name)[
                "column_names"
            ]
            == columns
        )
        command.downgrade(config, "0061_search_date_cover")
        assert not any(i["name"] == name for i in sa.inspect(engine).get_indexes(table))
    finally:
        engine.dispose()


def test_selected_pages_share_compilation_but_recheck_each_set_of_ids(db_session):
    db = db_session
    _seed_manual_library(db, book_count=4)
    db.get(LibraryBook, "scale-book-000001").visibility_state = "HIDDEN"
    db.commit()
    hits = []

    def observe(_connection, _cursor, sql, _parameters, context, _many):
        if "selected_book_ids" in sql:
            hits.append(context.cache_hit.name)

    sa.event.listen(db.get_bind(), "after_cursor_execute", observe)
    try:

        def page(ids):
            keys = selected_book_ids_statement(
                ids, (LibraryBook.visibility_state == "VISIBLE",)
            )
            return sorted(db.scalars(sa.select(keys.c.id)))

        assert page(["scale-book-000000"]) == ["scale-book-000000"]
        assert page(
            [
                "scale-book-000001",
                "scale-book-000002",
                "scale-book-000002",
                "unknown",
            ]
        ) == ["scale-book-000002"]
        assert page([]) == []
        assert len(hits) == 3 and hits[1:] == ["CACHE_HIT", "CACHE_HIT"]
    finally:
        sa.event.remove(db.get_bind(), "after_cursor_execute", observe)


def test_title_index_skips_other_libraries_and_keeps_sparse_pages_bounded(db_session):
    db = db_session
    _seed_manual_library(db, book_count=5000)
    db.add(
        Library(id="small", name="Small", root_path="/small", organization_mode="FLAT")
    )
    large = User(
        id="large",
        account="large@example.test",
        name="Large",
        role="member",
        password_hash="test",
    )
    small = User(
        id="small",
        account="small@example.test",
        name="Small",
        role="member",
        password_hash="test",
    )
    db.add_all([large, small])
    db.flush()
    db.add_all(
        [
            UserLibraryAccess(user_id=large.id, library_id="test-library"),
            UserLibraryAccess(user_id=small.id, library_id="small"),
        ]
    )
    for i in range(25):
        _book(
            db, book_id=f"small-{i:02d}", title="ZZZ", author=None, library_id="small"
        )
    db.get(LibraryBookMetadata, "scale-book-000000").title = "ZZZ"
    db.get(LibraryBookMetadata, "scale-book-000001").title = "ZZZ"
    db.get(LibraryBookMetadata, "scale-book-000002").title = "ZZZZ"
    db.get(LibraryBook, "scale-book-000002").visibility_state = "HIDDEN"
    db.commit()

    def load(actor, library_id, direction, page=1):
        query = BookListQuery(
            page,
            10,
            sort="title",
            sort_direction=direction,
            projection="import-status",
            filter_expression=FilterExpression(
                "ALL", (FilterCondition("library", "equals", library_id),)
            ),
        )
        # Measure these small fixtures at 1,000-step resolution. Production
        # bulk callbacks alone would round the entire first page down to zero.
        cursors = []

        def capture_page(_conn, cursor, sql, _params, _ctx, _many):
            if "matching_page AS" in sql:
                assert _ctx.execution_options.get("sqlite_bulk_read")
                cursor._progress_steps = 1_000
                cursors.append(cursor)

        sa.event.listen(db.get_bind(), "before_cursor_execute", capture_page)
        try:
            result = list_books(
                db,
                actor,
                query,
                reader_queries=SqlAlchemyReaderV5LibraryPresentationQueries(db),
            )
        finally:
            sa.event.remove(db.get_bind(), "before_cursor_execute", capture_page)
        (cursor,) = cursors
        return result, cursor._progress_calls * cursor._progress_steps

    for direction in ("asc", "desc"):
        expected = list(
            db.scalars(
                sa.select(LibraryBook.id)
                .join(LibraryBookMetadata)
                .where(
                    LibraryBook.visibility_state == "VISIBLE",
                    LibraryBook.library_id == "test-library",
                )
                .order_by(
                    LibraryBookMetadata.title.desc()
                    if direction == "desc"
                    else LibraryBookMetadata.title.asc(),
                    LibraryBook.id.asc(),
                )
            )
        )
        for page in (1, 125, 500, 501):
            result, steps = load(large, "test-library", direction, page)
            assert result.total == 4999
            assert [b["id"] for b in result.books] == expected[
                10 * (page - 1) : 10 * page
            ]
            if page in (1, 501):
                assert 0 < steps < 50_000, steps
        result, steps = load(small, "small", direction)
        assert result.total == 25 and [b["id"] for b in result.books] == [
            f"small-{i:02d}" for i in range(10)
        ]
        assert steps < 15_000, steps
        denied, steps = load(large, "small", direction)
        assert denied.total == 0 and denied.books == [] and steps < 5_000


@pytest.mark.parametrize("direction", ["asc", "desc"])
@pytest.mark.parametrize("sort", ["title", "recent_import", "updated"])
def test_filtered_pages_preserve_missing_metadata_ties_and_exact_totals(
    db_session, direction, sort
):
    db = db_session
    _seed_manual_library(db, book_count=80)
    user = User(
        id="title-user",
        account="title@example.test",
        name="Title",
        role="admin",
        password_hash="test",
    )
    db.add(user)
    for index in (0, 1):
        db.delete(db.get(LibraryBookMetadata, f"scale-book-{index:06d}"))
    for index in (2, 3):
        db.get(LibraryBookMetadata, f"scale-book-{index:06d}").title = "duplicate"
    db.get(LibraryBook, "scale-book-000004").visibility_state = "HIDDEN"
    db.commit()
    key = (
        LibraryBookMetadata.title
        if sort == "title"
        else (
            LibraryBook.created_at
            if sort == "recent_import"
            else LibraryBook.updated_at
        )
    )
    order = key.desc() if direction == "desc" else key.asc()
    tie = (
        LibraryBook.id.desc()
        if sort != "title" and direction == "desc"
        else LibraryBook.id.asc()
    )
    expected = list(
        db.scalars(
            sa.select(LibraryBook.id)
            .outerjoin(
                LibraryBookMetadata,
                LibraryBookMetadata.book_id == LibraryBook.id,
            )
            .where(LibraryBook.visibility_state == "VISIBLE")
            .order_by(order, tie)
        )
    )
    reader = SqlAlchemyReaderV5LibraryPresentationQueries(db)
    for page, size in [
        (1, 20),
        (2, 20),
        (4, 20),
        (99, 20),
        (1, 100),
        (1, None),
        (2, None),
    ]:
        result = list_books(
            db,
            user,
            BookListQuery(
                page,
                size,
                sort=sort,
                sort_direction=direction,
                projection="import-status",
                filter_expression=FilterExpression(
                    "ALL", (FilterCondition("library", "equals", "test-library"),)
                ),
            ),
            reader_queries=reader,
        )
        actual_size = size or len(expected)
        assert result.total == 79
        assert [x["id"] for x in result.books] == expected[
            (page - 1) * actual_size : page * actual_size
        ]


@pytest.mark.parametrize("match_count", [1, 10, 5000])
@pytest.mark.parametrize("sort", ["updated", "recent_import", "title"])
def test_metadata_search_is_a_covering_scan_not_per_book_heap_lookups(
    db_session, match_count, sort
):
    db = db_session
    now = datetime.now(UTC)
    user = User(
        id="search-admin",
        account="search-admin@example.test",
        name="search",
        role="admin",
        password_hash="test",
    )
    db.add(user)
    for start in range(0, 5000, 1000):
        db.execute(
            sa.insert(LibrarySourceNode),
            [
                {
                    "id": f"source-{i}",
                    "library_id": "test-library",
                    "name": str(i),
                    "relative_path": str(i),
                    "path_key": "v1:" + f"{i:064x}",
                    "physical_kind": "DIRECTORY",
                    "observed_mtime_ns": 1,
                    "observed_at": now,
                }
                for i in range(start, start + 1000)
            ],
        )
        db.execute(
            sa.insert(LibraryBook),
            [
                {
                    "id": f"book-{i}",
                    "library_id": "test-library",
                    "source_node_id": f"source-{i}",
                }
                for i in range(start, start + 1000)
            ],
        )
        db.execute(
            sa.insert(LibraryBookMetadata),
            [
                {
                    "book_id": f"book-{i}",
                    "title": f"NASPERF {i}" if i < match_count else f"Other {i}",
                    "normalized_title": str(i),
                    "description": "metadata " * 100,
                }
                for i in range(start, start + 1000)
            ],
        )
    db.commit()
    reader = SqlAlchemyReaderV5LibraryPresentationQueries(db)
    statements = []

    def before(_c, _cursor, sql, parameters, _context, _many):
        statements.append((sql, parameters))

    sa.event.listen(db.get_bind(), "before_cursor_execute", before)
    try:
        positive = list_books(
            db,
            user,
            BookListQuery(
                page=1,
                requested_page_size=10,
                search="NASPERF",
                sort=sort,
                projection="import-status",
            ),
            reader_queries=reader,
        )
        count_statement = statements[0]
        hydration_statement = statements[1]
        statements.clear()
        negative = list_books(
            db,
            user,
            BookListQuery(
                page=1,
                requested_page_size=10,
                search="no-such-NASPERF",
                projection="import-status",
            ),
            reader_queries=reader,
        )
    finally:
        sa.event.remove(db.get_bind(), "before_cursor_execute", before)
    assert positive.total == match_count and len(positive.books) == min(match_count, 10)
    assert negative.total == 0 and negative.books == []
    assert len(statements) == 1
    assert 'LEFT OUTER JOIN "LibraryBookMetadata"' not in count_statement[0]
    plan = (
        db.connection()
        .exec_driver_sql("EXPLAIN QUERY PLAN " + count_statement[0], count_statement[1])
        .all()
    )
    scans = [r[3] for r in plan if "LibraryBookSearch VIRTUAL TABLE INDEX" in r[3]]
    assert len(scans) == 1 and ":M" in scans[0], plan
    # SQLite 3.40 drops a plain ORDER BY in a joined, materialized CTE.
    # Confirm candidate grouping runs before the identity lookups.
    operations = [row[3] for row in plan]
    assert (
        "USE TEMP B-TREE FOR GROUP BY"
        in operations[: operations.index("SCAN selected_book_ids")]
    ), plan
    for field in ("title", "author", "seriesName", "description"):
        assert (
            f'."{field}" LIKE' in count_statement[0]
            or f".{field} LIKE" in count_statement[0]
        )
    assert not any("SCAN LibraryBookMetadata" in r[3] for r in plan)
    assert all(
        "COVERING INDEX" in r[3] for r in plan if "SEARCH LibraryBookMetadata" in r[3]
    )
    assert 'authorized_selected_books JOIN "LibraryBook"' not in count_statement[0]
    book_reads = [r[3] for r in plan if "SEARCH LibraryBook " in r[3]]
    assert (
        len(book_reads) == 1
        and "COVERING INDEX LibraryBook_identity_scope_cover_idx" in book_reads[0]
    ), plan
    if match_count <= 10:
        hydration_plan = (
            db.connection()
            .exec_driver_sql(
                "EXPLAIN QUERY PLAN " + hydration_statement[0], hydration_statement[1]
            )
            .all()
        )
        assert "authorized_selected_books" in hydration_statement[0]
        assert any(
            "COVERING INDEX LibraryBook_identity_scope_cover_idx (id>? AND id<?)"
            in r[3]
            for r in hydration_plan
        ), hydration_plan
        assert not any(
            "LibraryBook_visible_imported_page_idx" in r[3]
            or "LibraryBook_visible_updated_page_idx" in r[3]
            for r in hydration_plan
        )

    nested = book_ids_statement(
        [LibraryBook.id.in_(sa.select(LibraryBookMetadata.book_id))]
    )
    assert "LEFT OUTER JOIN" not in str(nested)


@pytest.mark.parametrize("partial", [False, True])
def test_search_cover_index_restart(tmp_path, partial):
    engine = create_sqlite_engine(tmp_path / "search.sqlite3")
    try:
        config = alembic_config_for_engine(engine)
        command.upgrade(config, "0050_book_import_status_page")
        if partial:
            with engine.begin() as c:
                Operations(MigrationContext.configure(c)).create_index(
                    "LibraryBookMetadata_search_cover_idx",
                    "LibraryBookMetadata",
                    ["bookId", "title", "author", "seriesName", "description"],
                )
        command.upgrade(config, "head")
        command.upgrade(config, "head")
        assert next(
            i
            for i in sa.inspect(engine).get_indexes("LibraryBookMetadata")
            if i["name"] == "LibraryBookMetadata_search_cover_idx"
        )["column_names"] == ["bookId", "title", "author", "seriesName", "description"]
    finally:
        engine.dispose()


@pytest.mark.parametrize("partial", [0, 1, 2])
def test_candidate_cover_migration_preserves_restart_and_columns(tmp_path, partial):
    engine = create_sqlite_engine(tmp_path / "covers.sqlite3")
    indexes = [
        (
            "LibraryBook_identity_scope_cover_idx",
            "LibraryBook",
            ["id", "visibilityState", "libraryId"],
        ),
        (
            "LibraryBookMetadata_identity_title_cover_idx",
            "LibraryBookMetadata",
            ["bookId", "title"],
        ),
    ]
    try:
        config = alembic_config_for_engine(engine)
        command.upgrade(config, "0057_book_substring_search")
        with engine.begin() as connection:
            for name, table, columns in indexes[:partial]:
                Operations(MigrationContext.configure(connection)).create_index(
                    name, table, columns
                )
        command.upgrade(config, "0060_filename_template")
        for name, table, columns in indexes:
            assert (
                next(
                    i
                    for i in sa.inspect(engine).get_indexes(table)
                    if i["name"] == name
                )["column_names"]
                == columns
            )
        name, table, columns = indexes[0]
        if partial:
            with engine.begin() as connection:
                operations = Operations(MigrationContext.configure(connection))
                operations.drop_index(name, table_name=table)
                if partial == 2:
                    operations.create_index(
                        name, table, [*columns, "createdAt", "updatedAt"]
                    )
        for target, expected in [
            ("head", [*columns, "createdAt", "updatedAt"]),
            ("0060_filename_template", columns),
            ("head", [*columns, "createdAt", "updatedAt"]),
        ]:
            migrate = command.upgrade if target == "head" else command.downgrade
            migrate(config, target)
            assert (
                next(
                    i
                    for i in sa.inspect(engine).get_indexes(table)
                    if i["name"] == name
                )["column_names"]
                == expected
            )
    finally:
        engine.dispose()
