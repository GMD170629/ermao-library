"""Publisher names are metadata on readable resources, not Book facets."""

from datetime import datetime

from sqlalchemy import ColumnElement, and_, func, select, update

from app.models import Library
from app.models import LibraryBook as Book
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryReadableResource as Resource
from app.models import LibraryReadableResourceMetadata as Details
from app.models.common import db_timestamp
from app.modules.library.application.admin_metadata import (
    MetadataChanged,
    Publisher,
    PublisherResource,
    PublisherSelection,
)
from app.modules.library.application.metadata_ownership import manual_field_state
from app.modules.library.domain.facets import MetadataOrder
from app.modules.library.infrastructure.admin_scope import (
    AdminLibraryScope,
    shared_report,
)


class SqlAlchemyAdminPublishers(AdminLibraryScope):
    @staticmethod
    def _named() -> ColumnElement[bool]:
        return and_(Details.publisher.is_not(None), func.trim(Details.publisher) != "")

    def _scope(self, library_id: str | None) -> ColumnElement[bool]:
        return and_(self._readable_resources(library_id), self._named())

    @shared_report
    def publishers(
        self,
        library_id: str | None,
        search: str,
        order: MetadataOrder,
        offset: int,
        limit: int,
    ) -> tuple[tuple[Publisher, ...], int]:
        # Many imports have no publisher at all. Resolve the authorized book
        # only for matching, nonblank names, once per resource.
        matches = select(
            func.trim(Details.publisher).label("name"),
            Details.updated_at,
            self._metadata_book_id(library_id).label("book_id"),
        ).where(self._named())
        if search:
            matches = matches.where(
                Details.publisher.icontains(search, autoescape=True)
            )
        scoped = matches.cte().prefix_with("MATERIALIZED")
        name = scoped.c.name
        books = func.count(func.distinct(scoped.c.book_id))
        updated = func.max(scoped.c.updated_at)
        query = (
            select(
                name,
                books,
                func.count(),
                updated,
                func.count().over().label("total_count"),
            )
            .where(scoped.c.book_id.is_not(None))
            .group_by(name)
        )
        if order == "books":
            query = query.order_by(books.desc())
        elif order == "updated":
            query = query.order_by(updated.desc())
        rows = self.db.execute(query.order_by(name).limit(limit).offset(offset)).all()
        total = int(rows[0].total_count) if rows else 0
        if not rows and offset:
            total = int(
                self.db.scalar(
                    query.with_only_columns(func.count(func.distinct(name)))
                    .group_by(None)
                    .order_by(None)
                )
                or 0
            )
        return tuple(Publisher(*row[:-1]) for row in rows), total

    def resources(
        self, library_id: str | None, name: str, offset: int, limit: int
    ) -> tuple[tuple[PublisherResource, ...], int]:
        query = (
            select(
                Resource.id,
                Book.id,
                Metadata.title,
                Details.title,
                Library.name,
                Resource.format,
                Details.isbn,
                Details.updated_at,
            )
            .select_from(Details)
            .join(Resource, Resource.id == Details.resource_id)
            .join(Book, Book.id == Resource.book_id)
            .join(Library, Library.id == Book.library_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .where(self._scope(library_id), func.trim(Details.publisher) == name)
        )
        total = self.db.scalar(query.with_only_columns(func.count()))
        rows = self.db.execute(
            query.order_by(Metadata.title, Book.id, Details.resource_index, Resource.id)
            .limit(limit)
            .offset(offset)
        )
        return tuple(PublisherResource(*row) for row in rows.tuples()), int(total or 0)

    def replace(
        self,
        library_id: str | None,
        selection: tuple[PublisherSelection, ...],
        resource_id: str | None,
        name: str | None,
    ) -> int:
        expected = {item.name: (item.resources, item.updated_at) for item in selection}
        query = (
            select(
                Details.resource_id,
                func.trim(Details.publisher),
                Details.updated_at,
                Details.protected_fields,
                Details.generated_fields,
            )
            .select_from(Details)
            .join(Resource, Resource.id == Details.resource_id)
            .join(Book, Book.id == Resource.book_id)
            .where(
                self._scope(library_id),
                func.trim(Details.publisher).in_(expected.keys()),
            )
            .order_by(Details.resource_id)
        )
        if resource_id is not None:
            query = query.where(Resource.id == resource_id)
        observed: dict[str, tuple[int, datetime]] = {}
        now = db_timestamp()
        # Bound memory independently of the number of books. The application
        # rolls back all batches if a name, count or last edit has changed.
        after: str | None = None
        while True:
            batch = query if after is None else query.where(Details.resource_id > after)
            rows = self.db.execute(batch.limit(400)).all()
            if not rows:
                break
            changes = []
            for key, source, modified, protected, generated in rows:
                count, latest = observed.get(source, (0, modified))
                observed[source] = (count + 1, max(latest, modified))
                manual, remaining = manual_field_state(
                    protected, generated, ("publisher",)
                )
                changes.append(
                    {
                        "resource_id": key,
                        "publisher": name,
                        "protected_fields": manual,
                        "generated_fields": remaining,
                        "updated_at": now,
                    }
                )
            self.db.execute(update(Details), changes)
            if len(rows) < 400:
                break
            after = rows[-1].resource_id
        if observed != expected:
            raise MetadataChanged
        return sum(count for count, _ in observed.values())
