"""Book comparison and file inventory over the existing Book/Resource/Asset tree."""

from collections import defaultdict

from sqlalchemy import ColumnElement, case, func, or_, select
from sqlalchemy.orm import aliased

from app.core.authorization import (
    asset_visibility_predicate,
    resource_visibility_predicate,
)
from app.models import (
    Library,
)
from app.models import (
    LibraryBook as Book,
)
from app.models import (
    LibraryBookMetadata as Metadata,
)
from app.models import (
    LibraryReadableResource as Resource,
)
from app.models import (
    LibraryReadableResourceMetadata as ResourceMetadata,
)
from app.models import (
    LibraryResourceAsset as Asset,
)
from app.models import (
    LibrarySourceNode as Node,
)
from app.modules.library.application.admin_catalog import (
    CatalogAsset,
    CatalogResource,
    Edition,
    EditionGroup,
    EditionResource,
    ResourceQuery,
)
from app.modules.library.domain.authors import UNKNOWN_AUTHOR_PLACEHOLDER
from app.modules.library.infrastructure.admin_predicates import failed_asset, title_key
from app.modules.library.infrastructure.admin_scope import AdminLibraryScope


class SqlAlchemyAdminCatalog(AdminLibraryScope):
    def groups(
        self, library_id: str | None, search: str, offset: int, limit: int
    ) -> tuple[EditionGroup, ...]:
        key = title_key()
        author = func.nullif(
            func.nullif(func.trim(Metadata.author), ""), UNKNOWN_AUTHOR_PLACEHOLDER
        )
        query = (
            select(
                key.label("key"),
                func.min(Metadata.title).label("title"),
                func.count().label("books"),
                func.count(func.distinct(Book.library_id)).label("libraries"),
                func.min(author).label("author"),
                func.count(func.distinct(author)).label("authors"),
            )
            .select_from(Book)
            .join(Metadata, Metadata.book_id == Book.id)
            .where(self._books(library_id), key != "")
            .group_by(key)
            .having(func.count() > 1)
        )
        if search:
            # Match any member without hiding the other editions in this group.
            match = or_(
                Metadata.title.icontains(search, autoescape=True),
                Metadata.author.icontains(search, autoescape=True),
            )
            query = query.having(func.max(case((match, 1), else_=0)) == 1)
        return tuple(
            EditionGroup(
                row.key, row.title, row.books, row.libraries, row.author, row.authors
            )
            for row in self.db.execute(
                query.order_by(func.count().desc(), key).limit(limit).offset(offset)
            )
        )

    def editions(
        self,
        library_id: str | None,
        key: str | None,
        ids: tuple[str, ...],
        offset: int,
        limit: int,
    ) -> tuple[Edition, ...]:
        query = (
            select(
                Book.id,
                Metadata.title,
                Metadata.author,
                Library.name,
                Node.relative_path,
                Metadata.series_name,
                Metadata.series_index,
                Book.created_at,
            )
            .select_from(Book)
            .join(Library, Library.id == Book.library_id)
            .join(Node, Node.id == Book.source_node_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(self._books(library_id))
        )
        if key:
            query = query.where(title_key() == key).order_by(
                Metadata.author, Library.sort_order, Book.id
            )
        else:
            query = query.where(Book.id.in_(ids)).order_by(
                case({value: i for i, value in enumerate(ids)}, value=Book.id)
            )
        books = self.db.execute(query.limit(limit).offset(offset)).all()
        if not books:
            return ()
        # One bounded query for the first three readable resources per visible
        # page member. Never treat a multi-volume book as multiple editions.
        ranked = (
            select(
                Resource.id,
                Resource.book_id,
                Resource.format,
                func.count().over(partition_by=Resource.book_id).label("ready"),
                func.row_number()
                .over(
                    partition_by=Resource.book_id,
                    order_by=(
                        ResourceMetadata.resource_index.asc().nulls_last(),
                        Resource.id,
                    ),
                )
                .label("position"),
            )
            .outerjoin(ResourceMetadata, ResourceMetadata.resource_id == Resource.id)
            .where(
                Resource.book_id.in_([row.id for row in books[: limit - 1]]),
                resource_visibility_predicate(self.context),
            )
            .subquery()
        )
        preview = self.db.execute(
            select(
                ranked.c.book_id,
                ranked.c.ready,
                ranked.c.format,
                ResourceMetadata.title,
                ResourceMetadata.publisher,
                ResourceMetadata.isbn,
                ResourceMetadata.published_partial,
                ResourceMetadata.published_at,
                ResourceMetadata.language,
                ResourceMetadata.page_count,
            )
            .select_from(ranked)
            .outerjoin(ResourceMetadata, ResourceMetadata.resource_id == ranked.c.id)
            .where(ranked.c.position <= 3)
            .order_by(ranked.c.book_id, ranked.c.position)
        )
        resources: dict[str, list[EditionResource]] = defaultdict(list)
        ready: dict[str, int] = {}
        for item in preview:
            ready[item.book_id] = item.ready
            date = (
                item.published_at.date().isoformat()
                if item.published_at
                else item.published_partial
            )
            resources[item.book_id].append(
                EditionResource(
                    item.title,
                    item.format,
                    item.publisher,
                    item.isbn,
                    date,
                    item.language,
                    item.page_count,
                )
            )
        return tuple(
            Edition(
                row.id,
                row.title or "",
                row.author,
                row.name,
                row.relative_path,
                row.series_name,
                row.series_index,
                row.created_at,
                ready.get(row.id, 0),
                tuple(resources[row.id]),
            )
            for row in books
        )

    def _resource_scope(
        self, library_id: str | None, book_id: str | None, source_node_id: str | None
    ) -> ColumnElement[bool]:
        scope = self._books(library_id)
        if book_id:
            scope &= Resource.book_id == book_id
        if source_node_id:
            scope &= Resource.id.in_(
                select(Asset.resource_id).where(
                    Asset.source_node_id == source_node_id,
                    Asset.import_state == "READY",
                )
            )
        return scope

    def formats(
        self,
        library_id: str | None,
        book_id: str | None,
        source_node_id: str | None = None,
    ) -> tuple[str, ...]:
        query = (
            select(Resource.format)
            .join(Book, Book.id == Resource.book_id)
            .where(self._resource_scope(library_id, book_id, source_node_id))
            .distinct()
            .order_by(Resource.format)
        )
        return tuple(self.db.scalars(query))

    def resources(
        self, query: ResourceQuery, offset: int, limit: int
    ) -> tuple[CatalogResource, ...]:
        page = (
            select(Resource.id)
            .join(Book, Book.id == Resource.book_id)
            .where(
                self._resource_scope(
                    query.library_id, query.book_id, query.source_node_id
                )
            )
        )
        if query.order == "path":
            page = page.join(Node, Node.id == Resource.source_node_id)
        if query.format:
            page = page.where(Resource.format == query.format)
        if query.state == "readable":
            page = page.where(resource_visibility_predicate(self.context))
        elif query.state == "disabled":
            page = page.where(Resource.enablement_state == "DISABLED")
        elif query.state != "all":
            page = page.where(Resource.enablement_state == "ENABLED")
            failed_file = failed_asset()
            if query.state == "failed":
                page = page.where(or_(Resource.import_state == "FAILED", failed_file))
            else:
                page = page.where(
                    Resource.import_state == query.state.upper(), ~failed_file
                )
        term = query.search.strip()
        file_node = aliased(Node)
        if term:
            # Match each searchable column on its own table. The scoped
            # resource query still decides which matching IDs may be returned.
            paths = (
                select(file_node.id)
                .where(
                    file_node.library_id.in_(self._libraries(query.library_id)),
                    file_node.relative_path.icontains(term, autoescape=True),
                )
                .cte()
                .prefix_with("MATERIALIZED")
            )
            files = select(Asset.resource_id).join(
                paths, paths.c.id == Asset.source_node_id
            )
            books = select(Metadata.book_id).where(
                Metadata.title.icontains(term, autoescape=True)
            )
            details = select(ResourceMetadata.resource_id).where(
                or_(
                    ResourceMetadata.title.icontains(term, autoescape=True),
                    ResourceMetadata.isbn.icontains(term, autoescape=True),
                )
            )
            page = page.where(
                or_(
                    Resource.source_node_id.in_(select(paths.c.id)),
                    Resource.id.in_(files),
                    Resource.book_id.in_(books),
                    Resource.id.in_(details),
                )
            )
        if query.order == "largest":
            size = (
                select(func.sum(file_node.observed_size_bytes))
                .select_from(Asset)
                .join(file_node, file_node.id == Asset.source_node_id)
                .where(Asset.resource_id == Resource.id)
                .scalar_subquery()
            )
            page = page.order_by(size.desc())
        elif query.order == "path":
            page = page.order_by(Node.relative_path)
        else:
            page = page.order_by(Resource.created_at.desc())
        ids = tuple(
            self.db.scalars(page.order_by(Resource.id).offset(offset).limit(limit))
        )
        if not ids:
            return ()
        stats = (
            select(
                Asset.resource_id,
                func.count().label("files"),
                func.count().filter(Asset.import_state == "FAILED").label("failed"),
                func.sum(Node.observed_size_bytes).label("size_bytes"),
            )
            .join(Node, Node.id == Asset.source_node_id)
            .where(Asset.resource_id.in_(ids))
            .group_by(Asset.resource_id)
            .subquery()
        )
        rows = self.db.execute(
            select(
                Resource.id,
                Resource.book_id,
                Metadata.title.label("book_title"),
                Library.name,
                ResourceMetadata.title,
                Resource.format,
                Node.relative_path,
                Resource.enablement_state,
                Resource.import_state,
                stats.c.files,
                stats.c.failed,
                stats.c.size_bytes,
            )
            .select_from(Resource)
            .join(Book, Book.id == Resource.book_id)
            .join(Library, Library.id == Resource.library_id)
            .join(Node, Node.id == Resource.source_node_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .outerjoin(ResourceMetadata, ResourceMetadata.resource_id == Resource.id)
            .outerjoin(stats, stats.c.resource_id == Resource.id)
            .where(Resource.id.in_(ids), self._books(query.library_id))
        )
        items = {
            row.id: CatalogResource(
                row.id,
                row.book_id,
                row.book_title,
                row.name,
                row.title,
                row.format,
                row.relative_path,
                row.enablement_state == "ENABLED",
                row.import_state,
                row.files or 0,
                row.failed or 0,
                row.size_bytes,
            )
            for row in rows
        }
        return tuple(items[key] for key in ids if key in items)

    def assets(
        self, resource_id: str, offset: int, limit: int
    ) -> tuple[CatalogAsset, ...]:
        rows = self.db.execute(
            select(
                Asset.id,
                Node.relative_path,
                Node.observed_size_bytes,
                Asset.role,
                Asset.import_state,
                asset_visibility_predicate(self.context).label("can_download"),
            )
            .select_from(Asset)
            .join(Resource, Resource.id == Asset.resource_id)
            .join(Book, Book.id == Resource.book_id)
            .join(Node, Node.id == Asset.source_node_id)
            .where(self._books(None), Resource.id == resource_id)
            .order_by(Asset.sequence_index, Asset.sort_key, Asset.id)
            .offset(offset)
            .limit(limit)
        )
        return tuple(
            CatalogAsset(
                row.id,
                row.relative_path,
                row.observed_size_bytes,
                row.role,
                row.import_state,
                row.can_download,
            )
            for row in rows
        )
