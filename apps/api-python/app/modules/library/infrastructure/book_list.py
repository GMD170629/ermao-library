"""Resource-authorized ORM book listing."""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import replace
from datetime import datetime
from typing import Any, cast

from sqlalchemy import (
    ColumnElement,
    Select,
    case,
    exists,
    func,
    select,
    true,
)
from sqlalchemy.orm import InstrumentedAttribute, Session, load_only
from sqlalchemy.sql.selectable import CTE

from app.core.authorization import (
    AuthorizationContext,
    authorization_context,
    book_visibility_predicate,
    resource_readiness_predicate,
    resource_visibility_predicate,
    visible_library_ids_statement,
)
from app.models import (
    Library,
    LibraryBook,
    LibraryBookFacet,
    LibraryBookMetadata,
    LibraryFacet,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
)
from app.models.auth import User
from app.modules.library.application.book_list import (
    BookListQuery,
    BookListResult,
    resolve_page_size,
)
from app.modules.library.infrastructure.book_covers import (
    effective_book_cover_exists,
    effective_book_cover_path,
)
from app.modules.library.infrastructure.book_search import (
    book_matches_search,
    matching_search_book_ids,
)
from app.modules.library.infrastructure.books import (
    _book_record,
    book_ids_statement,
    resource_import_summaries,
    selected_book_ids_statement,
)
from app.modules.library.infrastructure.concurrent_reads import shared_library_read
from app.modules.library.infrastructure.filter_query import (
    compile_filter_expression,
    reading_status_predicate,
)
from app.modules.reader.public import (
    ReaderV5LibraryPresentationQueryPort,
    ResourceReadingState,
    choose_continue_resource_id,
    reading_status_for_available_resources,
)


def has_readable_resource(
    *,
    book_id: object,
) -> ColumnElement[bool]:
    """Match readable resources belonging to an already-authorized Book.

    ``LibraryReadableResource`` has a composite foreign key from ``bookId`` and
    ``libraryId`` to ``LibraryBook``. The enclosing Book predicate therefore
    owns both the authorization scope and the library relationship. Keeping
    the correlated predicate on ``bookId`` lets SQLite use the dedicated
    ``LibraryReadableResource_bookId_idx`` instead of rescanning every resource
    through the separate library index for each Book.
    """
    return exists(
        select(LibraryReadableResource.id).where(
            LibraryReadableResource.book_id == book_id,
            resource_readiness_predicate(),
        )
    )


def _predicates(
    context: AuthorizationContext,
    user: User,
    query: BookListQuery,
    reader_queries: ReaderV5LibraryPresentationQueryPort,
    single_library_id: str | None,
) -> list[ColumnElement[bool]]:
    if query.visibility == "ignored":
        return [
            LibraryBook.visibility_state == "HIDDEN",
            book_visibility_predicate(context),
        ]
    # Resolve the requested ID inside the authorized library set once. An
    # absent or unauthorized library yields NULL and cannot match a book.
    scope = (
        LibraryBook.library_id
        == visible_library_ids_statement(context)
        .where(Library.id == single_library_id)
        .scalar_subquery()
        if single_library_id is not None
        else book_visibility_predicate(context)
    )
    predicates: list[ColumnElement[bool]] = [
        LibraryBook.visibility_state == "VISIBLE",
        scope,
    ]
    if query.status:
        predicates.append(
            reading_status_predicate(
                context, user.id, query.status, reader_queries=reader_queries
            )
        )
    if query.tag:
        predicates.append(
            exists(
                select(LibraryBookFacet.book_id)
                .join(LibraryFacet, LibraryFacet.id == LibraryBookFacet.facet_id)
                .where(
                    LibraryBookFacet.book_id == LibraryBook.id,
                    LibraryFacet.kind == "TAG",
                    LibraryFacet.name == query.tag,
                )
            )
        )
    if query.missing_cover:
        predicates.append(~effective_book_cover_exists(LibraryBook.id))
    if query.new_import:
        predicates.append(has_readable_resource(book_id=LibraryBook.id))
    if query.series_name:
        predicates.append(
            func.trim(LibraryBookMetadata.series_name) == query.series_name.strip()
        )
    if query.facet_kind and query.facet_id:
        predicates.append(
            exists(
                select(LibraryBookFacet.book_id).where(
                    LibraryBookFacet.book_id == LibraryBook.id,
                    LibraryBookFacet.facet_id == query.facet_id,
                    exists(
                        select(LibraryFacet.id).where(
                            LibraryFacet.id == LibraryBookFacet.facet_id,
                            LibraryFacet.kind == query.facet_kind,
                        )
                    ),
                )
            )
        )
    if query.filter_expression is not None and single_library_id is None:
        dynamic = compile_filter_expression(
            query.filter_expression,
            context=context,
            user_id=user.id,
            shelf_owner_user_id=user.id,
            reader_queries=reader_queries,
        )
        if dynamic is not None:
            predicates.append(dynamic)
    return predicates


def _title_order(
    query: BookListQuery,
    title: ColumnElement[Any] | InstrumentedAttribute[Any],
    book_id: ColumnElement[Any] | InstrumentedAttribute[Any],
    *,
    reverse: bool = False,
) -> list[ColumnElement[object]]:
    descending = (query.sort_direction or "").lower() == "desc"
    return [
        title.desc() if descending != reverse else title.asc(),
        book_id.desc() if reverse else book_id.asc(),
    ]


def book_list_order(
    query: BookListQuery,
    *,
    context: AuthorizationContext,
    reader_queries: ReaderV5LibraryPresentationQueryPort,
    reverse: bool = False,
) -> list[ColumnElement[object]]:
    if query.sort == "title":
        return _title_order(
            query, LibraryBookMetadata.title, LibraryBook.id, reverse=reverse
        )
    descending = (query.sort_direction or "").lower() == "desc" or (
        not query.sort_direction
        and query.sort in {"updated", "recent_read", "recent_import", "progress"}
    )

    if reverse:
        descending = not descending

    def direction(column: object) -> ColumnElement[object]:
        expression = cast(ColumnElement[object], column)
        return expression.desc() if descending else expression.asc()

    def ascending(column: object) -> ColumnElement[object]:
        expression = cast(ColumnElement[object], column)
        return expression.desc() if reverse else expression.asc()

    if query.sort == "author":
        return [
            direction(LibraryBookMetadata.author),
            ascending(LibraryBookMetadata.title),
            ascending(LibraryBook.id),
        ]
    if query.sort == "series":
        return [
            direction(LibraryBookMetadata.series_name),
            ascending(LibraryBookMetadata.series_index),
            ascending(LibraryBook.id),
        ]
    if query.sort == "series_index":
        return [
            direction(LibraryBookMetadata.series_index),
            ascending(LibraryBookMetadata.title),
            ascending(LibraryBook.id),
        ]
    if query.sort == "recent_read":
        latest_read_at = reader_queries.latest_read_at_expression(
            context=context,
            user_id=context.user_id,
            book_id_expression=LibraryBook.id,
        )
        return [
            direction(cast(ColumnElement[object], latest_read_at)),
            ascending(LibraryBook.id),
        ]
    if query.sort == "recent_import":
        return [direction(LibraryBook.created_at), direction(LibraryBook.id)]
    return [direction(LibraryBook.updated_at), direction(LibraryBook.id)]


def _resource_summaries(
    db: Session,
    *,
    context: AuthorizationContext,
    user: User,
    book_ids: tuple[str, ...],
    reader_queries: ReaderV5LibraryPresentationQueryPort,
    include_formats: bool,
) -> tuple[dict[str, list[ResourceReadingState]], dict[str, set[str]]]:
    if not book_ids:
        return {}, {}
    statement = (
        select(
            LibraryReadableResource.book_id,
            LibraryReadableResource.id.label("resource_id"),
            LibraryReadableResourceMetadata.resource_index,
        )
        .select_from(LibraryReadableResource)
        .outerjoin(
            LibraryReadableResourceMetadata,
            LibraryReadableResourceMetadata.resource_id == LibraryReadableResource.id,
        )
        .where(
            LibraryReadableResource.book_id.in_(book_ids),
            resource_visibility_predicate(context),
        )
        .order_by(
            LibraryReadableResource.book_id.asc(),
            LibraryReadableResourceMetadata.resource_index.asc().nulls_last(),
            LibraryReadableResource.id.asc(),
        )
    )
    formats: dict[str, set[str]] = {}
    if include_formats:
        statement = statement.add_columns(LibraryReadableResource.format)
    rows = db.execute(statement).all()
    resource_ids = [str(row.resource_id) for row in rows]
    reading_states = reader_queries.list_reading_states(
        user_id=user.id,
        resource_ids=resource_ids,
    )
    result: dict[str, list[ResourceReadingState]] = {
        book_id: [] for book_id in book_ids
    }
    for row in rows:
        if include_formats:
            formats.setdefault(row.book_id, set()).add(row.format)
        result[str(row.book_id)].append(
            replace(
                reading_states[str(row.resource_id)],
                sort_order=int(row.resource_index or 0),
            )
        )
    return result, formats


def _tag_names(
    db: Session,
    *,
    book_ids: tuple[str, ...],
) -> dict[str, list[str]]:
    if not book_ids:
        return {}
    rows = db.execute(
        select(LibraryBookFacet.book_id, LibraryFacet.name)
        .join(LibraryFacet, LibraryFacet.id == LibraryBookFacet.facet_id)
        .where(
            LibraryBookFacet.book_id.in_(book_ids),
            LibraryFacet.kind == "TAG",
        )
        .order_by(
            LibraryBookFacet.book_id.asc(),
            LibraryBookFacet.sort_order.asc(),
            LibraryFacet.name.asc(),
            LibraryFacet.id.asc(),
        )
    ).all()
    result: dict[str, list[str]] = {book_id: [] for book_id in book_ids}
    for row in rows:
        result[str(row.book_id)].append(str(row.name))
    return result


def _reading_summary(
    resources: list[ResourceReadingState],
) -> tuple[str, float, datetime | None]:
    if not resources:
        return "UNREAD", 0.0, None
    status = reading_status_for_available_resources(resources)
    continue_resource_id = choose_continue_resource_id(resources)
    progress = next(
        (
            resource.display_percent
            for resource in resources
            if resource.resource_id == continue_resource_id
        ),
        0.0,
    )
    last_read_at = max(
        (resource.last_read_at for resource in resources if resource.last_read_at),
        default=None,
    )
    return status, progress, last_read_at


def _project_books(
    db: Session,
    *,
    context: AuthorizationContext,
    user: User,
    rows: list[tuple[LibraryBook, LibraryBookMetadata | None]],
    cover_paths: Mapping[str, str],
    library_names: Mapping[str, str],
    projection: str,
    reader_queries: ReaderV5LibraryPresentationQueryPort,
) -> list[dict[str, Any]]:
    book_ids = tuple(str(book.id) for book, _metadata in rows)
    import_summaries = resource_import_summaries(db, book_ids)
    if projection == "import-status":
        return [
            {
                "id": book.id,
                "libraryId": book.library_id,
                "metadataState": metadata.metadata_state
                if metadata is not None
                else "WAITING_IMPORT",
                "resourceImportSummary": import_summaries[str(book.id)].as_record(),
            }
            for book, metadata in rows
        ]
    if projection == "full":
        return [
            _book_record(
                book,
                metadata,
                cover_paths.get(str(book.id)),
                import_summaries[str(book.id)],
            )
            for book, metadata in rows
        ]
    resources_by_book, formats = _resource_summaries(
        db,
        context=context,
        user=user,
        book_ids=book_ids,
        reader_queries=reader_queries,
        include_formats=projection == "admin",
    )
    tags_by_book = (
        _tag_names(db, book_ids=book_ids)
        if projection in {"management", "admin"}
        else {}
    )
    projected: list[dict[str, Any]] = []
    for book, metadata in rows:
        book_id = str(book.id)
        resources = resources_by_book[book_id]
        status, progress, last_read_at = _reading_summary(resources)
        title = (
            str(metadata.title).strip()
            if metadata is not None and str(metadata.title).strip()
            else book_id
        )
        author = metadata.author if metadata is not None else None
        effective_cover_path = cover_paths.get(book_id)
        cover_path = effective_cover_path or (
            metadata.cover_path if metadata is not None else None
        )
        common: dict[str, object] = {
            "id": book_id,
            "title": title,
            "author": author,
            "coverPath": cover_path,
            "coverStatus": "READY"
            if effective_cover_path
            else (metadata.cover_status if metadata is not None else "PENDING"),
            "resourceImportSummary": import_summaries[book_id].as_record(),
        }
        if projection == "admin":
            common.update(
                libraryName=library_names[book_id],
                seriesIndex=metadata.series_index if metadata else None,
                formats=sorted(formats.get(book_id, set())),
            )
        if projection in {"bookshelf", "search"}:
            projected.append(
                {
                    **common,
                    "progress": progress,
                }
            )
        else:
            projected.append(
                {
                    **common,
                    "seriesName": metadata.series_name
                    if metadata is not None
                    else None,
                    "tags": tags_by_book[book_id],
                    "gradient": "",
                    "statusValue": status,
                    "lastReadAt": last_read_at,
                    "importedAt": book.created_at,
                }
            )
    return projected


_PageKeys = tuple[int, tuple[str, ...]]


def _matching_page(
    db: Session,
    context: AuthorizationContext,
    query: BookListQuery,
    statement: Select[Any],
) -> _PageKeys:
    def read() -> _PageKeys:
        rows = db.execute(statement.execution_options(sqlite_bulk_read=True)).all()
        return int(rows[0].total), tuple(
            str(row.id) for row in rows if row.id is not None
        )

    # Only the page keys are immutable. Hydrate reader data in each session.
    if query.requested_page_size is None:
        return read()
    return shared_library_read(db, context, query, read)


def _title_totals(
    scope: list[ColumnElement[bool]],
    limit: int,
    offset: int,
) -> CTE:
    # For K authorized books out of N, at worst we skip N-K other titles
    # before finding offset+limit authorized titles. Otherwise sorting only
    # the K scoped keys costs fewer lookups. Count only the excess over K
    # on the same visibility index, stopping once the title plan loses.
    counts = (
        select(func.count().label("total"))
        .select_from(LibraryBook)
        .where(*scope)
        .cte("title_counts")
        .prefix_with("MATERIALIZED")
    )
    total = select(counts.c.total).scalar_subquery()
    budget = total - offset - limit
    tail = (
        select(LibraryBook.library_id)
        .order_by(LibraryBook.library_id, LibraryBook.visibility_state)
        .offset(total)
        .limit(budget + 1)
        .subquery()
    )
    checked = (
        select(
            counts.c.total,
            case(
                (
                    counts.c.total > max(limit, offset + limit - 1),
                    select(func.count()).select_from(tail).scalar_subquery(),
                ),
            ).label("excess"),
        )
        .cte("title_scope")
        .prefix_with("MATERIALIZED")
    )
    # Metadata has a unique, non-null FK to Book. A missing row means NULL
    # belongs in the ordering, so the title index alone cannot supply the page.
    # Counting the non-null title uses the ordered cover. COUNT(*) on
    # SQLite 3.40 reads the unrelated, often fragmented primary key.
    metadata = select(func.count(LibraryBookMetadata.title)).scalar_subquery()
    return (
        select(
            checked.c.total,
            case(
                (
                    checked.c.excess <= checked.c.total - offset - limit,
                    checked.c.total + checked.c.excess == metadata,
                ),
                else_=False,
            ).label("indexed"),
        )
        .cte("matching_total")
        .prefix_with("MATERIALIZED")
    )


def _indexed_title_page(
    query: BookListQuery,
    scope: list[ColumnElement[bool]],
    totals: CTE,
    scoped_sort: Select[Any],
    *,
    limit: int,
    offset: int,
) -> CTE:
    # LIMIT 0 skips the unselected query entirely. Keep both alternatives
    # in the same snapshot as the count, and authorize before pagination.
    indexed = select(totals.c.indexed).scalar_subquery()
    authorized = exists(
        select(LibraryBook.id).where(
            LibraryBook.id == LibraryBookMetadata.book_id,
            *scope,
        )
    )
    ordered = (
        select(LibraryBookMetadata.book_id.label("id"))
        .where(authorized)
        .order_by(
            *_title_order(query, LibraryBookMetadata.title, LibraryBookMetadata.book_id)
        )
        .limit(case((indexed, limit), else_=0))
        .offset(offset)
        .subquery()
    )
    scoped = (
        scoped_sort.limit(
            case(
                (indexed, 0),
                (select(totals.c.total).scalar_subquery() <= offset, 0),
                else_=limit,
            )
        )
        .offset(offset)
        .subquery()
    )
    return select(ordered.c.id).union_all(select(scoped.c.id)).cte("matching_page")


def list_books(
    db: Session,
    user: User,
    query: BookListQuery,
    *,
    reader_queries: ReaderV5LibraryPresentationQueryPort,
) -> BookListResult:
    context = authorization_context(db, user)
    if query.projection == "admin" and not context.can_manage_system:
        raise PermissionError("SYSTEM_MANAGER_REQUIRED")
    filters = query.filter_expression
    single_library_id = None
    if filters is not None and len(filters.conditions) == 1:
        condition = filters.conditions[0]
        if (
            condition.field == "library"
            and condition.operator == "equals"
            and isinstance(condition.value, str)
        ):
            single_library_id = condition.value
    predicates = _predicates(context, user, query, reader_queries, single_library_id)
    if query.library_id is not None:
        predicates.append(LibraryBook.library_id == query.library_id)
    term = (query.search or query.keyword or "").strip().casefold()
    # Preserve the ignored view and wildcard-only behavior, including Books
    # without metadata. Other searches drive identity lookup from their index.
    candidates = (
        matching_search_book_ids(term)
        if query.visibility != "ignored" and term and term.strip("%")
        else None
    )
    hydration_predicates = (
        [*predicates, book_matches_search(LibraryBook.id, term)]
        if candidates is not None
        else predicates
    )
    page = max(1, query.page)
    complete_match_ids: tuple[str, ...] = ()
    # A single library equality leaves the date index in page order. Reuse
    # the indexed count and nearer-end traversal instead of sorting every ID.
    if (
        query.sort == "title"
        or (query.sort == "recent_read" and bool(query.search))
        or (
            query.sort in {"recent_import", "updated"}
            and (
                query.search
                or query.keyword
                or (filters is not None and single_library_id is None)
            )
        )
    ):
        # Count and page the same authorized set, retaining only required sort
        # keys. Display metadata is read after selecting the page.
        date_sort = query.sort not in {"title", "recent_read"}
        order_date = (
            LibraryBook.created_at
            if query.sort == "recent_import"
            else LibraryBook.updated_at
        )
        if candidates is not None:
            matches = selected_book_ids_statement(
                candidates,
                predicates,
                order_date=order_date if date_sort else None,
            ).prefix_with("MATERIALIZED")
        else:
            identities = book_ids_statement(predicates)
            if date_sort:
                identities = identities.add_columns(order_date.label("ordered_at"))
            elif query.sort == "title" and query.requested_page_size is not None:
                # Read the title cover in key order even when the scope scan
                # uses a date index. Only the final page is in display order.
                identities = identities.order_by(LibraryBook.id)
            matches = identities.cte("matching_books").prefix_with("MATERIALIZED")
        limit = (
            resolve_page_size(query.requested_page_size, 0)
            if query.requested_page_size is not None
            else None
        )
        # Use the ordered metadata index only for a plain visibility/library
        # scope. Searches and additional predicates retain candidate ordering.
        plain_title = (
            query.sort == "title"
            and not term
            and query.visibility == "active"
            and (filters is None or single_library_id is not None)
            and not any(
                (
                    query.status,
                    query.tag,
                    query.missing_cover,
                    query.new_import,
                    query.series_name,
                    query.facet_kind,
                    query.facet_id,
                )
            )
        )
        if plain_title and limit is not None:
            totals = _title_totals(predicates, limit, (page - 1) * limit)
        else:
            totals = (
                select(func.count().label("total"))
                .select_from(matches)
                .cte("matching_total")
            )
        if date_sort:
            descending = (query.sort_direction or "desc").lower() == "desc"
            page_query = select(matches.c.id).order_by(
                matches.c.ordered_at.desc()
                if descending
                else matches.c.ordered_at.asc(),
                matches.c.id.desc() if descending else matches.c.id.asc(),
            )
        elif query.sort == "recent_read":
            latest_read = cast(
                ColumnElement[object],
                reader_queries.latest_read_at_expression(
                    context=context,
                    user_id=user.id,
                    book_id_expression=matches.c.id,
                ),
            )
            page_query = select(matches.c.id).order_by(
                latest_read.asc()
                if (query.sort_direction or "desc").lower() == "asc"
                else latest_read.desc(),
                matches.c.id.asc(),
            )
        elif limit is not None:
            # A covering lookup yields NULL for missing metadata. Sort on it
            # directly instead of indexing and joining a second copy of every
            # match. A single-page result is already sorted during hydration.
            title = (
                select(LibraryBookMetadata.title)
                .where(
                    LibraryBookMetadata.book_id.between(matches.c.id, matches.c.id),
                )
                .correlate(matches)
                .scalar_subquery()
            )
            sort_key = case((select(totals.c.total).scalar_subquery() > limit, title))
            page_query = select(matches.c.id).order_by(
                *_title_order(query, sort_key, matches.c.id)
            )
        else:
            page_query = select(matches.c.id)
        if plain_title and limit is not None:
            page_ids = _indexed_title_page(
                query,
                predicates,
                totals,
                page_query,
                limit=limit,
                offset=(page - 1) * limit,
            )
        else:
            page_ids = (
                page_query.limit(limit)
                .offset(
                    (page - 1)
                    * (
                        limit
                        if limit is not None
                        else select(totals.c.total).scalar_subquery()
                    )
                )
                .cte("matching_page")
            )
        total, complete_match_ids = _matching_page(
            db,
            context,
            query,
            select(totals.c.total, page_ids.c.id).select_from(
                totals.outerjoin(page_ids, true())
            ),
        )
    elif query.search and page == 1 and query.requested_page_size is not None:
        # Reuse counting to return only a complete, page-sized identity set.
        # A selective search must not walk the full date index to find its
        # oldest matching book. Large searches still return only the count.
        matches = (
            book_ids_statement(predicates, candidates=candidates)
            .cte("matching_books")
            .prefix_with("MATERIALIZED")
        )
        totals = (
            select(func.count().label("total"))
            .select_from(matches)
            .cte("matching_total")
        )
        count_rows = db.execute(
            select(totals.c.total, matches.c.id)
            .select_from(
                totals.outerjoin(
                    matches,
                    totals.c.total <= resolve_page_size(query.requested_page_size, 0),
                )
            )
            .execution_options(sqlite_bulk_read=True)
        ).all()
        total = int(count_rows[0].total)
        complete_match_ids = tuple(
            str(row.id) for row in count_rows if row.id is not None
        )
    else:
        identities = book_ids_statement(predicates, candidates=candidates)
        count = select(func.count()).select_from(identities.subquery())
        total = int(db.scalar(count.execution_options(sqlite_bulk_read=True)) or 0)
    page_size = resolve_page_size(query.requested_page_size, total)
    offset = (page - 1) * page_size
    if offset >= total:
        return BookListResult(
            books=[],
            total=total,
            page=page,
            page_size=page_size,
            total_pages=max(1, (total + page_size - 1) // page_size),
            progress_sort=query.sort == "progress",
        )
    order = book_list_order(query, context=context, reader_queries=reader_queries)
    # The exact count is already needed for the response. Traverse from the
    # nearer end so a final page never scans every preceding book identity.
    page_limit = min(page_size, total - offset)
    reverse = offset > total // 2
    page_order = (
        book_list_order(
            query, context=context, reader_queries=reader_queries, reverse=True
        )
        if reverse
        else order
    )
    page_offset = total - offset - page_limit if reverse else offset
    selected_page = (
        selected_book_ids_statement(complete_match_ids, hydration_predicates)
        if complete_match_ids
        else book_ids_statement(predicates, page_order, candidates=candidates)
        .limit(page_limit)
        .offset(page_offset)
        .subquery()
    )
    row_query: Select[Any] = (
        select(LibraryBook, LibraryBookMetadata)
        .select_from(selected_page)
        .join(LibraryBook, LibraryBook.id == selected_page.c.id)
        .outerjoin(LibraryBookMetadata, LibraryBookMetadata.book_id == LibraryBook.id)
        .order_by(*order)
    )
    if query.projection != "import-status":
        row_query = row_query.add_columns(
            effective_book_cover_path(
                LibraryBook.id,
                LibraryBookMetadata.cover_path,
                LibraryBookMetadata.cover_status,
            ).label("effective_cover_path")
        )
    metadata_columns: list[InstrumentedAttribute[Any]] = [
        LibraryBookMetadata.book_id,
        LibraryBookMetadata.title,
        LibraryBookMetadata.author,
        LibraryBookMetadata.cover_path,
        LibraryBookMetadata.cover_status,
    ]
    if query.projection == "import-status":
        metadata_columns = [
            LibraryBookMetadata.book_id,
            LibraryBookMetadata.metadata_state,
        ]
    elif query.projection == "full":
        metadata_columns += [
            LibraryBookMetadata.description,
            LibraryBookMetadata.external_entries,
            LibraryBookMetadata.generated_fields,
            LibraryBookMetadata.protected_fields,
            LibraryBookMetadata.series_name,
            LibraryBookMetadata.series_index,
            LibraryBookMetadata.metadata_quality,
            LibraryBookMetadata.metadata_state,
            LibraryBookMetadata.metadata_pending,
            LibraryBookMetadata.publication_status,
            LibraryBookMetadata.tracking_status,
        ]
    elif query.projection in {"management", "admin"}:
        metadata_columns += [LibraryBookMetadata.series_name]
        if query.projection == "admin":
            metadata_columns.append(LibraryBookMetadata.series_index)
            row_query = row_query.join(
                Library, Library.id == LibraryBook.library_id
            ).add_columns(Library.name.label("library_name"))
    row_query = row_query.options(load_only(*metadata_columns, raiseload=True))
    if query.projection != "full":
        book_columns: list[InstrumentedAttribute[Any]] = [LibraryBook.id]
        if query.projection == "import-status":
            book_columns.append(LibraryBook.library_id)
        if query.projection in {"management", "admin"}:
            book_columns.append(LibraryBook.created_at)
        row_query = row_query.options(load_only(*book_columns, raiseload=True))
    # Indexed OFFSET still visits the skipped entries. When the page IDs
    # are already known, this is just a lookup of the current detail rows.
    if not complete_match_ids and (page_offset or candidates is not None):
        row_query = row_query.execution_options(sqlite_bulk_read=True)
    rows = db.execute(row_query).all()
    normalized_rows = [(row[0], row[1]) for row in rows]
    cover_paths = (
        {str(row[0].id): str(row[2]) for row in rows if row[2]}
        if query.projection != "import-status"
        else {}
    )
    total_pages = max(1, (total + page_size - 1) // page_size)
    return BookListResult(
        books=_project_books(
            db,
            context=context,
            user=user,
            rows=normalized_rows,
            cover_paths=cover_paths,
            library_names={row[0].id: row.library_name for row in rows}
            if query.projection == "admin"
            else {},
            projection=query.projection,
            reader_queries=reader_queries,
        ),
        total=total,
        page=page,
        page_size=page_size,
        total_pages=total_pages,
        progress_sort=query.sort == "progress",
    )
