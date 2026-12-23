"""Scoped, paged projections over books, series and file identities."""

from collections import defaultdict

from sqlalchemy import (
    ColumnElement,
    Integer,
    and_,
    case,
    cast,
    exists,
    func,
    literal,
    or_,
    select,
    true,
    union_all,
)
from sqlalchemy.sql.selectable import CTE

from app.models import Library, LibraryBookFacet, LibraryFacet
from app.models import LibraryBook as Book
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryReadableResource as Resource
from app.models import LibraryReadableResourceMetadata as Details
from app.models import LibraryResourceAsset as Asset
from app.models import LibrarySourceNode as Node
from app.modules.library.application.admin_health import (
    COMPARISON_SIZE,
    BookProblem,
    DuplicateGroup,
    DuplicateMatch,
    DuplicateMember,
    GapSource,
    HealthBook,
    HealthCount,
    HealthQuery,
    HealthReport,
    IndexedFile,
    MissingField,
    QualityIssue,
    VolumeGap,
)
from app.modules.library.infrastructure.admin_predicates import (
    book_problems,
    failed_asset,
    title_key,
)
from app.modules.library.infrastructure.admin_scope import (
    AdminLibraryScope,
    shared_report,
)


def _book_search(term: str) -> ColumnElement[bool]:
    return or_(
        Metadata.title.icontains(term, autoescape=True),
        Metadata.author.icontains(term, autoescape=True),
    )


def _missing_fields() -> dict[BookProblem, ColumnElement[bool]]:
    problems = book_problems()
    tag = exists(
        select(LibraryBookFacet.book_id)
        .join(LibraryFacet, LibraryFacet.id == LibraryBookFacet.facet_id)
        .where(LibraryBookFacet.book_id == Book.id, LibraryFacet.kind == "TAG")
    )
    return {
        "title": func.coalesce(title_key(), "") == "",
        "author": problems["author"],
        "cover": problems["cover"],
        "description": func.trim(func.coalesce(Metadata.description, ""), " \t\r\n")
        == "",
        "tags": ~tag,
        "seriesIndex": and_(
            func.trim(func.coalesce(Metadata.series_name, "")) != "",
            Metadata.series_index.is_(None),
        ),
    }


def _quality_issues() -> dict[BookProblem, ColumnElement[bool]]:
    # The outer join includes enabled resources only. A pending resource does
    # not have usable content yet, and unknown measurements do not mean zero.
    ready = Resource.import_state == "READY"
    content = exists(
        select(Asset.id).where(
            Asset.resource_id == Resource.id,
            Asset.import_state == "READY",
            Asset.role.in_(("PRIMARY", "PAGE", "TRACK")),
        )
    )
    return {
        "unreadable": func.count().filter(ready) == 0,
        "failed": func.count().filter(
            or_(Resource.import_state == "FAILED", failed_asset())
        )
        > 0,
        "empty": func.count().filter(ready, ~content) > 0,
        "pages": func.count().filter(ready, Details.page_count <= 0) > 0,
        "audio": func.count().filter(
            ready, or_(Details.track_count <= 0, Details.duration_ms <= 0)
        )
        > 0,
    }


class SqlAlchemyAdminHealth(AdminLibraryScope):
    @shared_report
    def incomplete(self, query: HealthQuery, field: MissingField) -> HealthReport:
        flags = _missing_fields()
        statement = (
            select(Book.id, *(flag.label(key) for key, flag in flags.items()))
            .select_from(Book)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(self._books(query.library_id))
        )
        if query.search:
            statement = statement.where(_book_search(query.search))
        return self._report(query, field, tuple(flags), statement.cte())

    @shared_report
    def quality(self, query: HealthQuery, issue: QualityIssue) -> HealthReport:
        flags = _quality_issues()
        statement = (
            select(Book.id, *(flag.label(key) for key, flag in flags.items()))
            .select_from(Book)
            .outerjoin(
                Resource,
                and_(
                    Resource.book_id == Book.id, Resource.enablement_state == "ENABLED"
                ),
            )
            .outerjoin(Details, Details.resource_id == Resource.id)
            .where(self._books(query.library_id))
            .group_by(Book.id)
        )
        if query.search:
            statement = statement.outerjoin(
                Metadata, Metadata.book_id == Book.id
            ).where(_book_search(query.search))
        return self._report(query, issue, tuple(flags), statement.cte())

    def _report(
        self,
        query: HealthQuery,
        issue: MissingField | QualityIssue,
        keys: tuple[BookProblem, ...],
        facts: CTE,
    ) -> HealthReport:
        # Keep only IDs and flags in the shared projection. Compute them once
        # for both totals and the selected page, including an empty last page.
        facts = facts.prefix_with("MATERIALIZED")
        any_issue = or_(*(facts.c[key] for key in keys))
        counts = (
            select(
                func.count().filter(any_issue).label("affected"),
                *(
                    func.count().filter(facts.c[key]).label(f"total_{key}")
                    for key in keys
                ),
            )
            .select_from(facts)
            .subquery()
        )
        page = (
            select(facts)
            .where(any_issue if issue == "all" else facts.c[issue])
            .order_by(facts.c.id)
            .offset(query.offset)
            .limit(query.size)
            .subquery()
        )
        rows = self.db.execute(
            select(
                page.c.id,
                Metadata.title,
                Metadata.author,
                Library.name,
                *(page.c[key].label(f"issue_{key}") for key in keys),
                counts,
            )
            .select_from(counts)
            .outerjoin(page, true())
            .outerjoin(Book, Book.id == page.c.id)
            .outerjoin(Library, Library.id == Book.library_id)
            .outerjoin(Metadata, Metadata.book_id == page.c.id)
            .order_by(page.c.id)
        ).all()
        summary = rows[0]._mapping
        affected = int(summary["affected"])
        totals = {key: int(summary[f"total_{key}"]) for key in keys}
        items = tuple(
            HealthBook(
                row.id,
                row.title or "",
                row.author,
                row.name,
                tuple(key for key in keys if row._mapping[f"issue_{key}"]),
            )
            for row in rows
            if row.id is not None
        )
        return HealthReport(
            items,
            tuple(HealthCount(key, value) for key, value in totals.items()),
            affected,
            affected if issue == "all" else totals[issue],
        )

    @shared_report
    def duplicates(
        self, query: HealthQuery, match: DuplicateMatch, group: str | None
    ) -> tuple[tuple[DuplicateGroup, ...], bool]:
        hit = _book_search(query.search) if query.search else literal(True)
        key: ColumnElement[str]
        if match == "isbn":
            isbn = func.upper(
                func.replace(func.replace(Details.isbn, "-", ""), " ", "")
            )
            known = (
                select(
                    self._metadata_book_id(query.library_id).label("id"),
                    isbn.label("isbn"),
                )
                .where(
                    Details.isbn.is_not(None),
                    isbn.regexp_match(r"^(?:[0-9]{9}[0-9X]|97[89][0-9]{10})$"),
                    isbn != "0000000000",
                )
                .cte()
                .prefix_with("MATERIALIZED")
            )
            isbn_term = query.search.replace("-", "").replace(" ", "").upper()
            if isbn_term:
                hit = or_(hit, known.c.isbn.contains(isbn_term, autoescape=True))
            # Multiple formats or resources of the same book contribute once.
            records = select(
                known.c.id, known.c.isbn, case((hit, 1), else_=0).label("hit")
            ).where(known.c.id.is_not(None))
            if query.search:
                records = records.outerjoin(Metadata, Metadata.book_id == known.c.id)
            members = records.distinct().subquery()
            partition = [members.c.isbn]
            key = members.c.isbn
        else:
            members = (
                select(
                    Book.id,
                    title_key().label("title"),
                    func.lower(func.trim(Metadata.author)).label("author"),
                    Metadata.series_index,
                    case((hit, 1), else_=0).label("hit"),
                )
                .join(Metadata, Metadata.book_id == Book.id)
                .where(
                    self._books(query.library_id),
                    title_key() != "",
                    ~book_problems()["author"],
                )
                .subquery()
            )
            partition = [members.c.title, members.c.author, members.c.series_index]
            key = func.min(members.c.id).over(partition_by=partition)
        # Search after grouping: a matching member must retain every partner.
        ranked = select(
            members.c.id,
            key.label("key"),
            func.row_number()
            .over(partition_by=partition, order_by=members.c.id)
            .label("position"),
            func.count().over(partition_by=partition).label("books"),
            func.max(members.c.hit).over(partition_by=partition).label("matched"),
        ).subquery()
        candidates = select(ranked).where(ranked.c.books >= 2, ranked.c.matched == 1)
        if group:
            page = candidates.where(
                ranked.c.key == group,
                or_(
                    ranked.c.position == 1,
                    ranked.c.position.between(
                        query.offset + 2, query.offset + 1 + query.size
                    ),
                ),
            ).subquery()
        else:
            previews = (
                candidates.where(ranked.c.position <= COMPARISON_SIZE)
                .add_columns(
                    func.dense_rank()
                    .over(order_by=(ranked.c.books.desc(), ranked.c.key))
                    .label("ordinal")
                )
                .subquery()
            )
            page = (
                select(previews)
                .where(
                    previews.c.ordinal.between(
                        query.offset + 1, query.offset + query.size + 1
                    )
                )
                .subquery()
            )
        rows = self.db.execute(
            select(
                page.c.key,
                page.c.books,
                Book.id,
                Metadata.title,
                Metadata.author,
                Library.name,
                Node.relative_path,
            )
            .select_from(page)
            .join(Book, Book.id == page.c.id)
            .join(Library, Library.id == Book.library_id)
            .join(Node, Node.id == Book.source_node_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .order_by(page.c.books.desc(), page.c.key, page.c.position)
        )
        grouped: dict[str, list[DuplicateMember]] = defaultdict(list)
        sizes: dict[str, int] = {}
        for row in rows:
            sizes[row.key] = row.books
            grouped[row.key].append(
                DuplicateMember(
                    row.id, row.title or "", row.author, row.name, row.relative_path
                )
            )
        if group:
            more = sizes.get(group, 0) > query.offset + 1 + query.size
        else:
            more = len(grouped) > query.size
        return tuple(
            DuplicateGroup(key, sizes[key], tuple(preview))
            for key, preview in list(grouped.items())[: query.size]
            if len(preview) > 1
        ), more

    @shared_report
    def gaps(self, query: HealthQuery, source: GapSource) -> tuple[VolumeGap, ...]:
        # Never infer leading/trailing volumes, fractional specials or an
        # unknown sequence. Keep the gap as two endpoints even for huge jumps.
        number = cast(Metadata.series_index, Integer)
        series = (
            select(
                literal("series").label("source"),
                literal(None).label("book_id"),
                func.trim(Metadata.series_name).label("name"),
                literal(None).label("library_name"),
                number.label("number"),
            )
            .select_from(Book)
            .join(Metadata, Metadata.book_id == Book.id)
            .where(
                self._books(query.library_id),
                func.trim(Metadata.series_name) != "",
                Metadata.series_index.between(1, 2_147_483_647),
                Metadata.series_index == number,
            )
        )
        volume = cast(Details.resource_index, Integer)
        numbered = (
            select(
                self._metadata_book_id(query.library_id).label("book_id"),
                volume.label("number"),
            )
            .where(
                Details.resource_index.between(1, 2_147_483_647),
                Details.resource_index == volume,
            )
            .cte()
            .prefix_with("MATERIALIZED")
        )
        volumes = (
            select(
                literal("volumes").label("source"),
                numbered.c.book_id,
                Metadata.title.label("name"),
                Library.name.label("library_name"),
                numbered.c.number,
            )
            .select_from(numbered)
            .join(Book, Book.id == numbered.c.book_id)
            .join(Library, Library.id == Book.library_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(Library.organization_mode == "VOLUMES")
        )
        if query.search:
            series = series.where(
                Metadata.series_name.icontains(query.search, autoescape=True)
            )
            volumes = volumes.where(
                Metadata.title.icontains(query.search, autoescape=True)
            )
        if source == "series":
            sequence = series.subquery()
        elif source == "volumes":
            sequence = volumes.subquery()
        else:
            sequence = union_all(series, volumes).subquery()
        previous = func.lag(sequence.c.number).over(
            partition_by=(
                sequence.c.source,
                func.coalesce(sequence.c.book_id, func.lower(sequence.c.name)),
            ),
            order_by=(sequence.c.number, sequence.c.name),
        )
        ordered = select(sequence, previous.label("previous")).subquery()
        rows = self.db.execute(
            select(ordered)
            .where(ordered.c.number > ordered.c.previous + 1)
            .order_by(
                ordered.c.name, ordered.c.source, ordered.c.book_id, ordered.c.number
            )
            .offset(query.offset)
            .limit(query.size + 1)
        )
        return tuple(
            VolumeGap(
                row.source,
                row.book_id,
                row.name or "",
                row.library_name,
                row.previous,
                row.number,
            )
            for row in rows
        )

    def files(
        self, library_id: str | None, after: str | None, limit: int
    ) -> tuple[tuple[IndexedFile, ...], int | None]:
        # Walk the sourceNodeId index. An asset may be referenced from multiple
        # resources. Select just one visible owner per physical source node.
        # Resolve one resource by id before testing book visibility. A join
        # inside one EXISTS can scan the visible library for every asset.
        visible_book = exists(
            select(Book.id).where(Book.id == Resource.book_id, self._books(library_id))
        )
        visible = exists(
            select(Resource.id).where(Resource.id == Asset.resource_id, visible_book)
        )
        nodes = select(
            Asset.source_node_id, func.min(Asset.resource_id).label("owner")
        ).where(visible)
        total = None
        if after:
            nodes = nodes.where(Asset.source_node_id > after)
        else:
            total = self.db.scalar(
                nodes.with_only_columns(func.count(func.distinct(Asset.source_node_id)))
            )
        page = (
            nodes.group_by(Asset.source_node_id)
            .order_by(Asset.source_node_id)
            .limit(limit)
            .subquery()
        )
        rows = self.db.execute(
            select(
                Node.id,
                Library.root_path,
                Node.relative_path,
                Metadata.title,
                Library.name,
                Resource.book_id,
                Node.observed_size_bytes,
                Node.observed_mtime_ns,
            )
            .select_from(page)
            .join(Node, Node.id == page.c.source_node_id)
            .join(Library, Library.id == Node.library_id)
            .join(Resource, Resource.id == page.c.owner)
            .outerjoin(Metadata, Metadata.book_id == Resource.book_id)
            .order_by(Node.id)
        )
        return tuple(
            IndexedFile(
                row.id,
                row.root_path,
                row.relative_path,
                row.title or "",
                row.name,
                row.book_id,
                row.observed_size_bytes,
                row.observed_mtime_ns,
            )
            for row in rows
        ), total
