"""Shared catalog definitions with at most one value per Book and field."""

from sqlalchemy import CheckConstraint, ForeignKey, Index, Integer, String, Text, column
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base import Base
from app.models.common import cuid
from app.modules.library.domain.custom_fields import FieldKind


class LibraryCustomField(Base):
    __tablename__ = "LibraryCustomField"
    __table_args__ = (
        CheckConstraint(
            column("kind").in_(("TEXT", "NUMBER", "DATE", "BOOLEAN")),
            name="LibraryCustomField_kind_check",
        ),
    )

    id: Mapped[str] = mapped_column(String(191), primary_key=True, default=cuid)
    name: Mapped[str] = mapped_column(Text, nullable=False)
    normalized_name: Mapped[str] = mapped_column(
        "normalizedName", Text, nullable=False, unique=True
    )
    kind: Mapped[FieldKind] = mapped_column(String(16), nullable=False)
    revision: Mapped[int] = mapped_column(Integer, nullable=False, default=1)


class LibraryBookFieldValue(Base):
    __tablename__ = "LibraryBookFieldValue"
    __table_args__ = (Index("LibraryBookFieldValue_bookId_idx", "bookId"),)

    field_id: Mapped[str] = mapped_column(
        "fieldId",
        String(191),
        ForeignKey("LibraryCustomField.id", ondelete="CASCADE", onupdate="CASCADE"),
        primary_key=True,
    )
    book_id: Mapped[str] = mapped_column(
        "bookId",
        String(191),
        ForeignKey("LibraryBook.id", ondelete="CASCADE", onupdate="CASCADE"),
        primary_key=True,
    )
    value: Mapped[str] = mapped_column(Text, nullable=False)
