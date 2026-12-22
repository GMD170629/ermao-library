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
    union_all,
)

from app.core.authorization import resource_visibility_predicate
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
from app.modules.library.infrastructure.admin_scope import AdminLibraryScope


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
    # Book is already scoped. Disabled resources must not supply content or
    # contribute errors. An unknown page count or duration is not zero.
    enabled = select(Resource.id).where(
        Resource.book_id == Book.id, Resource.enablement_state == "ENABLED"
    )
    ready = enabled.where(Resource.import_state == "READY")
    measured = ready.join(Details, Details.resource_id == Resource.id)
    content = exists(
        select(Asset.id).where(
            Asset.resource_id == Resource.id,
            Asset.import_state == "READY",
            Asset.role.in_(("PRIMARY", "PAGE", "TRACK")),
        )
    )
    return {
        "unreadable": book_problems()["unreadable"],
        "failed": exists(
            enabled.where(or_(Resource.import_state == "FAILED", failed_asset()))
        ),
        "empty": exists(ready.where(~content)),
        "pages": exists(measured.where(Details.page_count <= 0)),
        "audio": exists(
            measured.where(or_(Details.track_count <= 0, Details.duration_ms <= 0))
        ),
    }


class SqlAlchemyAdminHealth(AdminLibraryScope):
    def incomplete(self, query: HealthQuery, field: MissingField) -> HealthReport:
        return self._report(query, field, _missing_fields())

    def quality(self, query: HealthQuery, issue: QualityIssue) -> HealthReport:
        return self._report(query, issue, _quality_issues())

    def _report(
        self,
        query: HealthQuery,
        issue: MissingField | QualityIssue,
        flags: dict[BookProblem, ColumnElement[bool]],
    ) -> HealthReport:
        # One record per visible Book even when several files failed.
        scope = self._books(query.library_id)
        if query.search:
            scope = and_(scope, _book_search(query.search))
        facts = (
            select(Book.id, *(flag.label(key) for key, flag in flags.items()))
            .select_from(Book)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(scope)
            .subquery()
        )
        any_issue = or_(*(facts.c[key] for key in flags))
        counts = self.db.execute(
            select(
                func.count().filter(any_issue),
                *(func.count().filter(facts.c[key]) for key in flags),
            ).select_from(facts)
        ).one()
        affected = int(counts[0])
        totals = {key: int(counts[i]) for i, key in enumerate(flags, 1)}
        total = affected if issue == "all" else totals[issue]
        items: tuple[HealthBook, ...] = ()
        if total > query.offset:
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
                    Book.id,
                    Metadata.title,
                    Metadata.author,
                    Library.name,
                    *(page.c[key] for key in flags),
                )
                .select_from(page)
                .join(Book, Book.id == page.c.id)
                .join(Library, Library.id == Book.library_id)
                .outerjoin(Metadata, Metadata.book_id == Book.id)
                .order_by(Book.id)
            )
            items = tuple(
                HealthBook(
                    row.id,
                    row.title or "",
                    row.author,
                    row.name,
                    tuple(key for i, key in enumerate(flags, 4) if row[i]),
                )
                for row in rows
            )
        return HealthReport(
            items,
            tuple(HealthCount(key, value) for key, value in totals.items()),
            affected,
            total,
        )

    def duplicates(
        self, query: HealthQuery, match: DuplicateMatch, group: str | None
    ) -> tuple[tuple[DuplicateGroup, ...], bool]:
        hit = _book_search(query.search) if query.search else literal(True)
        key: ColumnElement[str]
        if match == "isbn":
            isbn = func.upper(
                func.replace(func.replace(Details.isbn, "-", ""), " ", "")
            )
            isbn_term = query.search.replace("-", "").replace(" ", "").upper()
            if isbn_term:
                hit = or_(
                    hit,
                    isbn.contains(isbn_term, autoescape=True),
                )
            # Multiple formats or resources of the same book contribute once.
            members = (
                select(
                    Book.id, isbn.label("isbn"), case((hit, 1), else_=0).label("hit")
                )
                .select_from(Details)
                .join(Resource, Resource.id == Details.resource_id)
                .join(Book, Book.id == Resource.book_id)
                .outerjoin(Metadata, Metadata.book_id == Book.id)
                .where(
                    self._books(query.library_id),
                    resource_visibility_predicate(self.context),
                    Details.isbn.is_not(None),
                    isbn.regexp_match(r"^(?:[0-9]{9}[0-9X]|97[89][0-9]{10})$"),
                    isbn != "0000000000",
                )
                .distinct()
                .subquery()
            )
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
        volumes = (
            select(
                literal("volumes").label("source"),
                Book.id.label("book_id"),
                Metadata.title.label("name"),
                Library.name.label("library_name"),
                volume.label("number"),
            )
            .select_from(Book)
            .join(Library, Library.id == Book.library_id)
            .join(Resource, Resource.book_id == Book.id)
            .join(Details, Details.resource_id == Resource.id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(
                self._books(query.library_id),
                Library.organization_mode == "VOLUMES",
                resource_visibility_predicate(self.context),
                Details.resource_index.between(1, 2_147_483_647),
                Details.resource_index == volume,
            )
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
        visible = exists(
            select(Resource.id)
            .join(Book, Book.id == Resource.book_id)
            .where(Resource.id == Asset.resource_id, self._books(library_id))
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
