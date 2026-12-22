"""Persist custom fields with scoped book reads and version-checked writes."""

from sqlalchemy import Select, and_, delete, func, or_, select, update
from sqlalchemy.dialects.sqlite import insert
from sqlalchemy.orm import aliased

from app.models import Library
from app.models import LibraryBook as Book
from app.models import LibraryBookFieldValue as Value
from app.models import LibraryBookMetadata as Metadata
from app.models import LibraryCustomField as Field
from app.modules.library.application.admin_metadata import (
    CustomField,
    FieldBook,
    FieldFilter,
    FieldNameTaken,
    MetadataChanged,
)
from app.modules.library.domain.custom_fields import FieldKind, FieldName
from app.modules.library.infrastructure.admin_scope import AdminLibraryScope


class SqlAlchemyCustomFields(AdminLibraryScope):
    def _fields(self) -> Select[tuple[str, str, FieldKind, int, int]]:
        filled = (
            select(func.count())
            .select_from(Value)
            .join(Book, Book.id == Value.book_id)
            .where(Value.field_id == Field.id, self._books(None))
            .correlate(Field)
            .scalar_subquery()
        )
        return select(Field.id, Field.name, Field.kind, Field.revision, filled)

    def fields(
        self, search: str, offset: int, limit: int
    ) -> tuple[tuple[CustomField, ...], int]:
        query = self._fields()
        count = select(func.count()).select_from(Field)
        if search:
            match = Field.name.icontains(search, autoescape=True)
            query, count = query.where(match), count.where(match)
        rows = self.db.execute(
            query.order_by(Field.normalized_name).offset(offset).limit(limit)
        )
        return tuple(CustomField(*row) for row in rows.tuples()), int(
            self.db.scalar(count) or 0
        )

    def field(self, field_id: str) -> CustomField | None:
        row = (
            self.db.execute(self._fields().where(Field.id == field_id))
            .tuples()
            .one_or_none()
        )
        return CustomField(*row) if row else None

    def books(
        self,
        field_id: str,
        library_id: str | None,
        search: str,
        value_search: str,
        status: FieldFilter,
        offset: int,
        limit: int,
    ) -> tuple[tuple[FieldBook, ...], int]:
        query = (
            select(
                Book.id,
                func.coalesce(Metadata.title, ""),
                Metadata.author,
                Library.name,
                Value.value,
            )
            .select_from(Book)
            .join(Library, Library.id == Book.library_id)
            .outerjoin(Metadata, Metadata.book_id == Book.id)
            .outerjoin(
                Value, and_(Value.field_id == field_id, Value.book_id == Book.id)
            )
            .where(self._books(library_id))
        )
        if status == "filled":
            query = query.where(Value.value.is_not(None))
        elif status == "empty":
            query = query.where(Value.value.is_(None))
        elif status in ("true", "false"):
            query = query.where(Value.value == status)
        if search:
            query = query.where(
                or_(
                    Metadata.title.icontains(search, autoescape=True),
                    Metadata.author.icontains(search, autoescape=True),
                    Value.value.icontains(value_search, autoescape=True),
                )
            )
        total = self.db.scalar(query.with_only_columns(func.count()))
        rows = self.db.execute(
            query.order_by(Metadata.title, Book.id).offset(offset).limit(limit)
        )
        return tuple(FieldBook(*row) for row in rows.tuples()), int(total or 0)

    def create(self, name: FieldName, kind: FieldKind) -> str:
        created = self.db.scalar(
            insert(Field)
            .values(name=name.label, normalized_name=name.key, kind=kind)
            .on_conflict_do_nothing(index_elements=[Field.normalized_name])
            .returning(Field.id)
        )
        if created is None:
            raise FieldNameTaken
        return created

    def rename(self, field_id: str, revision: int, name: FieldName) -> None:
        other = aliased(Field)
        duplicate = (
            select(other.id)
            .where(other.normalized_name == name.key, other.id != field_id)
            .exists()
        )
        changed = self.db.scalar(
            update(Field)
            .where(Field.id == field_id, Field.revision == revision, ~duplicate)
            .values(
                name=name.label, normalized_name=name.key, revision=Field.revision + 1
            )
            .returning(Field.id)
            .execution_options(synchronize_session=False)
        )
        if changed is None:
            if self.db.scalar(select(duplicate)):
                raise FieldNameTaken
            raise MetadataChanged

    def remove(self, field_id: str, revision: int, filled: int) -> None:
        # Even an administrator must never cascade to values missing from the preview.
        count = (
            select(func.count()).select_from(Value).where(Value.field_id == field_id)
        )
        outside = (
            select(Value.book_id)
            .join(Book, Book.id == Value.book_id)
            .where(Value.field_id == field_id, ~self._books(None))
        )
        deleted = self.db.scalar(
            delete(Field)
            .where(
                Field.id == field_id,
                Field.revision == revision,
                count.scalar_subquery() == filled,
                ~outside.exists(),
            )
            .returning(Field.id)
            .execution_options(synchronize_session=False)
        )
        if deleted is None:
            raise MetadataChanged

    def reserve(self, field_id: str, revision: int) -> FieldKind:
        kind = self.db.scalar(
            update(Field)
            .where(Field.id == field_id, Field.revision == revision)
            .values(revision=Field.revision + 1)
            .returning(Field.kind)
        )
        if kind is None:
            raise MetadataChanged
        return kind

    def save_values(
        self,
        field_id: str,
        book_ids: tuple[str, ...],
        value: str | None,
    ) -> None:
        count = self.db.scalar(
            select(func.count())
            .select_from(Book)
            .where(self._books(None), Book.id.in_(book_ids))
        )
        if count != len(book_ids):
            raise MetadataChanged
        if value is None:
            self.db.execute(
                delete(Value).where(
                    Value.field_id == field_id, Value.book_id.in_(book_ids)
                )
            )
        else:
            statement = insert(Value)
            self.db.execute(
                statement.on_conflict_do_update(
                    index_elements=[Value.field_id, Value.book_id],
                    set_={Value.value: statement.excluded.value},
                ),
                [
                    {"field_id": field_id, "book_id": book_id, "value": value}
                    for book_id in book_ids
                ],
            )
