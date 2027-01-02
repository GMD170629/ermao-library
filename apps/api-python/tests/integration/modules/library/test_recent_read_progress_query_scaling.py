"""Regression for per-book rescans of the actor's entire v5 progress history.

Reuse the existing library seed and VM-step instrumentation. No HTTP server,
release fixture mutation, custom query implementation, or wall-time assertions.
"""

from __future__ import annotations

import json
from collections.abc import Iterator
from dataclasses import replace
from datetime import UTC, datetime, timedelta

import pytest
from sqlalchemy import create_engine, delete, event, select
from sqlalchemy.orm import Session

from app.core.authorization import authorization_context
from app.db.base import Base
from app.models import (
    Library,
    LibraryBook,
    LibraryReadableResource,
    ReaderResourceProgressV5,
    ReaderResourceReadingStatusV5,
)
from app.models.auth import User, UserLibraryAccess
from app.modules.library.infrastructure.book_list import list_books
from app.modules.library.public import BookListQuery
from app.modules.reader.infrastructure.v5_library_queries import (
    SqlAlchemyReaderV5LibraryPresentationQueries,
)
from app.modules.reader.public import ReaderV5LibraryPresentationQueryPort
from tests.contract.api.test_reader_v5_progress import _presentation
from tests.integration.modules.library.test_dashboard_query_scaling import (
    _seed_manual_library,
    _sqlite_vm_steps,
)


@pytest.fixture()
def recent_read_session() -> Iterator[Session]:
    engine = create_engine("sqlite+pysqlite:///:memory:")
    try:
        Base.metadata.create_all(engine)
        with Session(engine, expire_on_commit=False) as db:
            db.add(
                Library(
                    id="test-library",
                    name="Recent read test",
                    root_path="/recent-read-test",
                    organization_mode="FLAT",
                )
            )
            db.commit()
            yield db
    finally:
        engine.dispose()


@pytest.fixture()
def recent_read_queries(
    recent_read_session: Session,
) -> ReaderV5LibraryPresentationQueryPort:
    return SqlAlchemyReaderV5LibraryPresentationQueries(recent_read_session)


def _actor(db: Session, *, role: str = "admin", user_id: str = "recent-reader") -> User:
    user = User(
        id=user_id,
        account=f"{user_id}@example.test",
        name="Recent reader",
        password_hash="test",
        role=role,
    )
    db.add(user)
    db.flush()
    if role == "member":
        db.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    return user


def _progress(db: Session, *, user_id: str, index: int, when: datetime) -> None:
    db.add(
        ReaderResourceProgressV5(
            id=f"recent-progress-{user_id}-{index}",
            user_id=user_id,
            resource_id=f"scale-resource-{index:06d}",
            client_id="recent-read-test",
            mutation_id=f"00000000-0000-4000-8000-{index:012d}",
            locator_json="{}",
            presentation_json=json.dumps(
                _presentation(display_percent=40, total_progression=0.4)
            ),
            display_percent=40,
            total_progression=0.4,
            captured_at=when,
            updated_at=when,
            revision=1,
        )
    )


def test_reading_state_batch_selects_only_required_scalars(recent_read_session):
    db = recent_read_session
    user = _actor(db)
    other = _actor(db, user_id="other-scalar-reader")
    _seed_manual_library(db, book_count=6)
    now = datetime.now(UTC)
    for index in (0, 1):
        _progress(db, user_id=user.id, index=index, when=now)
    _progress(db, user_id=other.id, index=4, when=now)
    for index, status in [(0, "UNREAD"), (1, "FINISHED"), (2, "FINISHED")]:
        db.add(
            ReaderResourceReadingStatusV5(
                user_id=user.id,
                resource_id=f"scale-resource-{index:06d}",
                status=status,
                updated_at=now,
            )
        )
    db.commit()
    statements = []

    def before(_c, _cursor, statement, _parameters, _context, _many):
        statements.append(statement)

    engine = db.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        states = SqlAlchemyReaderV5LibraryPresentationQueries(db).list_reading_states(
            user_id=user.id,
            resource_ids=[*(f"scale-resource-{i:06d}" for i in range(5)), "missing"],
        )
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert len(statements) == 1
    assert not any(
        name in statements[0]
        for name in (
            "presentationJson",
            "locatorJson",
            "clientId",
            "mutationId",
            "chapterTitle",
        )
    )
    assert len(states) == 5
    assert states["scale-resource-000000"].percent == 40
    assert states["scale-resource-000000"].display_percent == 0
    assert states["scale-resource-000001"].display_percent == 100
    assert states["scale-resource-000002"].display_percent == 100
    assert states["scale-resource-000002"].last_read_at is None
    assert states["scale-resource-000004"].percent == 0


@pytest.mark.parametrize("role", ["admin", "member"])
def test_recent_reading_resource_identities_use_covering_point_lookups(
    recent_read_session, role
):
    db = recent_read_session
    user = _actor(db, role=role)
    _seed_manual_library(db, book_count=1_000)
    now = datetime.now(UTC)
    for index in range(5):
        _progress(db, user_id=user.id, index=index, when=now)
    db.get(LibraryBook, "scale-book-000002").visibility_state = "HIDDEN"
    db.get(LibraryReadableResource, "scale-resource-000003").import_state = "FAILED"
    db.get(
        LibraryReadableResource, "scale-resource-000004"
    ).enablement_state = "DISABLED"
    db.commit()
    context = authorization_context(db, user)
    statements = []

    def before(_c, _cursor, sql, args, _context, _many):
        statements.append((sql, args))

    engine = db.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        result, steps = _sqlite_vm_steps(
            db,
            lambda: SqlAlchemyReaderV5LibraryPresentationQueries(
                db
            ).recent_reading_book_ids(context=context, user_id=user.id, limit=10),
        )
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert result == ("scale-book-000001", "scale-book-000000")
    assert steps < 5_000
    assert len(statements) == 1
    sql, args = statements[0]
    plan = db.connection().exec_driver_sql("EXPLAIN QUERY PLAN " + sql, args).all()
    assert any(
        "COVERING INDEX LibraryReadableResource_identity_cover_idx" in row[3]
        for row in plan
    ), plan


@pytest.mark.parametrize("role", ["admin", "member"])
def test_continue_reading_selects_actor_scalars_before_resource_metadata(
    recent_read_session, role
):
    db = recent_read_session
    user = _actor(db, role=role)
    other = _actor(db, user_id="other-continue-reader")
    _seed_manual_library(db, book_count=10_000)
    now = datetime.now(UTC)
    for index in range(100):
        _progress(db, user_id=user.id, index=index, when=now + timedelta(seconds=index))
        _progress(db, user_id=other.id, index=index + 100, when=now + timedelta(days=1))
    db.get(
        LibraryReadableResource, "scale-resource-000099"
    ).enablement_state = "DISABLED"
    db.get(LibraryReadableResource, "scale-resource-000098").import_state = "FAILED"
    db.get(LibraryBook, "scale-book-000097").visibility_state = "HIDDEN"
    db.get(
        ReaderResourceProgressV5, f"recent-progress-{user.id}-96"
    ).display_percent = 100
    db.commit()
    context = authorization_context(db, user)
    statements = []

    def before(_c, _cursor, sql, args, _context, _many):
        statements.append((sql, args))

    engine = db.get_bind()
    event.listen(engine, "before_cursor_execute", before)
    try:
        result, steps = _sqlite_vm_steps(
            db,
            lambda: SqlAlchemyReaderV5LibraryPresentationQueries(
                db
            ).latest_continue_reading(context=context, user_id=user.id),
        )
    finally:
        event.remove(engine, "before_cursor_execute", before)
    assert result is not None and result.resource_id == "scale-resource-000095"
    assert result.display_percent == 40
    assert len(statements) == 1
    sql, args = statements[0]
    assert "MATERIALIZED" in sql
    assert not any(
        name in sql
        for name in ("presentationJson", "locatorJson", "chapterTitle", "coverPath")
    )
    plan = db.connection().exec_driver_sql("EXPLAIN QUERY PLAN " + sql, args).all()
    assert steps < 20_000, plan
    assert any(
        "COVERING INDEX LibraryReadableResource_identity_cover_idx" in row[3]
        for row in plan
    ), plan
    assert not any("LibraryBook_visible_" in row[3] for row in plan), plan


@pytest.mark.parametrize("search", [None, "Scale book"])
@pytest.mark.parametrize("role", ["admin", "member"])
def test_recent_read_work_does_not_multiply_books_by_progress(
    recent_read_session: Session,
    recent_read_queries: ReaderV5LibraryPresentationQueryPort,
    search: str | None,
    role: str,
) -> None:
    db = recent_read_session
    user = _actor(db, role=role)
    _seed_manual_library(db, book_count=1_000)
    reader = recent_read_queries
    query = BookListQuery(
        page=1,
        requested_page_size=5 if search else 50,
        sort="recent_read",
        projection="search" if search else "bookshelf",
        search=search,
    )
    empty, empty_steps = _sqlite_vm_steps(
        db, lambda: list_books(db, user, query, reader_queries=reader)
    )
    now = datetime(2026, 9, 6, tzinfo=UTC)
    for index in range(800):
        _progress(db, user_id=user.id, index=index, when=now + timedelta(seconds=index))
    db.commit()
    statements = []

    def before(_c, _cursor, sql, _parameters, _context, _many):
        statements.append(sql)

    event.listen(db.get_bind(), "before_cursor_execute", before)
    try:
        populated, populated_steps = _sqlite_vm_steps(
            db, lambda: list_books(db, user, query, reader_queries=reader)
        )
    finally:
        event.remove(db.get_bind(), "before_cursor_execute", before)
    if search:
        assert sum("LibraryBookSearch" in sql for sql in statements) == 1
    assert empty.total == populated.total == 1_000
    assert len(populated.books) == query.requested_page_size
    assert [book["id"] for book in populated.books] == [
        f"scale-book-{index:06d}"
        for index in range(799, 799 - len(populated.books), -1)
    ]
    # Retain the neighboring owner's existing bound for 2,000 books. This case
    # has half as many books and must not perform B*P progress/resource lookups.
    print(
        f"recent_read search={search!r}: empty={empty_steps}, populated={populated_steps}"
    )
    assert populated_steps < 1_000_000, (empty_steps, populated_steps)


@pytest.mark.parametrize("role", ["admin", "member"])
def test_recent_read_preserves_resource_visibility_actor_scope_and_pagination(
    recent_read_session: Session,
    recent_read_queries: ReaderV5LibraryPresentationQueryPort,
    role: str,
) -> None:
    db = recent_read_session
    user = _actor(db, role=role)
    other = _actor(db, user_id="other-reader")
    _seed_manual_library(db, book_count=9)
    now = datetime(2026, 9, 6, tzinfo=UTC)
    for index, seconds in ((0, 10), (1, 20), (2, 20), (4, 100), (5, 100), (6, 30)):
        _progress(
            db, user_id=user.id, index=index, when=now + timedelta(seconds=seconds)
        )
    _progress(db, user_id=other.id, index=3, when=now + timedelta(seconds=200))
    resources = {
        resource.id: resource
        for resource in db.scalars(select(LibraryReadableResource))
    }
    resources["scale-resource-000004"].enablement_state = "DISABLED"
    resources["scale-resource-000005"].import_state = "FAILED"
    # A second visible resource contributes max(updated_at) to the same book.
    resources["scale-resource-000006"].book_id = "scale-book-000000"
    db.add_all(
        [
            ReaderResourceReadingStatusV5(
                id="recent-explicit-unread",
                user_id=user.id,
                resource_id="scale-resource-000001",
                status="UNREAD",
                updated_at=now + timedelta(seconds=300),
            ),
            ReaderResourceReadingStatusV5(
                id="recent-status-only",
                user_id=user.id,
                resource_id="scale-resource-000008",
                status="FINISHED",
                updated_at=now + timedelta(seconds=400),
            ),
        ]
    )
    db.commit()
    reader = recent_read_queries
    query = BookListQuery(
        page=1,
        requested_page_size=2,
        sort="recent_read",
        sort_direction="desc",
        projection="search",
    )
    first = list_books(db, user, query, reader_queries=reader)
    second = list_books(db, user, replace(query, page=2), reader_queries=reader)
    ascending = list_books(
        db,
        user,
        replace(query, requested_page_size=20, sort_direction="asc"),
        reader_queries=reader,
    )
    hit = list_books(
        db,
        user,
        replace(query, search="Scale book", requested_page_size=20),
        reader_queries=reader,
    )
    hit_ascending = list_books(
        db,
        user,
        replace(
            query, search="Scale book", requested_page_size=20, sort_direction="asc"
        ),
        reader_queries=reader,
    )
    hit_second = list_books(
        db,
        user,
        replace(query, search="Scale book", page=2),
        reader_queries=reader,
    )
    miss = list_books(
        db,
        user,
        replace(query, search="no-such-recent-read-test"),
        reader_queries=reader,
    )
    assert first.total == second.total == ascending.total == hit.total == 9
    assert [book["id"] for book in first.books] == [
        "scale-book-000000",
        "scale-book-000001",
    ]
    assert [book["id"] for book in second.books] == [
        "scale-book-000002",
        "scale-book-000003",
    ]
    assert [book["id"] for book in hit.books] == [
        f"scale-book-{index:06d}" for index in range(9)
    ]
    assert [book["id"] for book in ascending.books] == [
        f"scale-book-{index:06d}" for index in (3, 4, 5, 6, 7, 8, 1, 2, 0)
    ]
    assert [book["id"] for book in hit_ascending.books] == [
        book["id"] for book in ascending.books
    ]
    assert [book["id"] for book in hit_second.books] == [
        book["id"] for book in second.books
    ]
    assert miss.total == 0 and miss.books == []
    if role == "member":
        db.execute(
            delete(UserLibraryAccess).where(UserLibraryAccess.user_id == user.id)
        )
        db.commit()
        revoked = list_books(db, user, query, reader_queries=reader)
        assert revoked.total == 0 and revoked.books == []


@pytest.mark.parametrize("role", ["admin", "member"])
def test_dashboard_recent_reading_starts_from_actor_progress(
    recent_read_session, recent_read_queries, role
):
    from app.core.authorization import authorization_context
    from app.models import LibraryBook

    db = recent_read_session
    user = _actor(db, role=role)
    other = _actor(db, user_id="other-dashboard-reader")
    _seed_manual_library(db, book_count=5000)
    now = datetime.now(UTC)
    for i in [0, 10, 20, 30, 40, 50]:
        _progress(db, user_id=user.id, index=i, when=now + timedelta(minutes=i))
    _progress(db, user_id=other.id, index=4999, when=now + timedelta(days=1))
    db.get(LibraryBook, "scale-book-000040").visibility_state = "HIDDEN"
    db.get(
        LibraryReadableResource, "scale-resource-000030"
    ).enablement_state = "DISABLED"
    db.get(LibraryReadableResource, "scale-resource-000020").import_state = "FAILED"
    db.commit()
    context = authorization_context(db, user)
    ids, steps = _sqlite_vm_steps(
        db,
        lambda: recent_read_queries.recent_reading_book_ids(
            context=context, user_id=user.id, limit=3
        ),
    )
    assert ids == ("scale-book-000050", "scale-book-000010", "scale-book-000000")
    assert steps < 15000
    db.get(
        LibraryReadableResource, "scale-resource-000010"
    ).book_id = "scale-book-000050"
    db.commit()
    assert recent_read_queries.recent_reading_book_ids(
        context=context, user_id=user.id, limit=3
    ) == ("scale-book-000050", "scale-book-000000")
    if role == "member":
        assert not recent_read_queries.recent_reading_book_ids(
            context=replace(context, library_ids=()), user_id=user.id, limit=3
        )
    db.get(Library, "test-library").deletion_requested_at = now
    db.commit()
    assert not recent_read_queries.recent_reading_book_ids(
        context=context, user_id=user.id, limit=3
    )
