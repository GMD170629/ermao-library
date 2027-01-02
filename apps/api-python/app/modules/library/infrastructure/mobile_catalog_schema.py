"""Durable high-water index. No foreign keys, since deletions must survive the source."""

from sqlalchemy import Integer, String, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.db.base import Base


class MobileCatalogChange(Base):
    __tablename__ = "MobileCatalogChange"
    __table_args__ = (
        UniqueConstraint(
            "kind", "entityId", "libraryId", "audience", name="uq_mobile_catalog_key"
        ),
        {"sqlite_autoincrement": True},
    )

    sequence: Mapped[int] = mapped_column(Integer, primary_key=True)
    kind: Mapped[str] = mapped_column(String(16))
    entity_id: Mapped[str] = mapped_column("entityId", String(191))
    library_id: Mapped[str] = mapped_column("libraryId", String(191))
    audience: Mapped[str] = mapped_column(String(191))
