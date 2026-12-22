"""Shared custom metadata fields and Book-level values."""

import sqlalchemy as sa
from alembic import op

revision = "0067_library_custom_fields"
down_revision = "0066_mobile_login"
branch_labels = depends_on = None


def upgrade() -> None:
    tables = sa.inspect(op.get_bind()).get_table_names()
    if "LibraryCustomField" not in tables:
        op.create_table(
            "LibraryCustomField",
            sa.Column("id", sa.String(191), primary_key=True),
            sa.Column("name", sa.Text, nullable=False),
            sa.Column("normalizedName", sa.Text, nullable=False, unique=True),
            sa.Column("kind", sa.String(16), nullable=False),
            sa.Column("revision", sa.Integer, nullable=False),
            sa.CheckConstraint(
                sa.column("kind").in_(("TEXT", "NUMBER", "DATE", "BOOLEAN")),
                name="LibraryCustomField_kind_check",
            ),
        )
    if "LibraryBookFieldValue" not in tables:
        op.create_table(
            "LibraryBookFieldValue",
            sa.Column(
                "fieldId",
                sa.String(191),
                sa.ForeignKey(
                    "LibraryCustomField.id", ondelete="CASCADE", onupdate="CASCADE"
                ),
                primary_key=True,
            ),
            sa.Column(
                "bookId",
                sa.String(191),
                sa.ForeignKey("LibraryBook.id", ondelete="CASCADE", onupdate="CASCADE"),
                primary_key=True,
            ),
            sa.Column("value", sa.Text, nullable=False),
        )
    op.create_index(
        "LibraryBookFieldValue_bookId_idx",
        "LibraryBookFieldValue",
        ["bookId"],
        if_not_exists=True,
    )


def downgrade() -> None:
    op.drop_table("LibraryBookFieldValue")
    op.drop_table("LibraryCustomField")
