"""Keep confirmed provider identifiers with the book or edition they describe."""

import sqlalchemy as sa
from alembic import op

revision = "0070_external_entries"
down_revision = "0069_reader_preference_files"
branch_labels = depends_on = None

_TABLES = ("LibraryBookMetadata", "LibraryReadableResourceMetadata")


def upgrade() -> None:
    inspector = sa.inspect(op.get_bind())
    for table in _TABLES:
        if not any(c["name"] == "externalEntries" for c in inspector.get_columns(table)):
            op.add_column(
                table,
                sa.Column("externalEntries", sa.JSON(), nullable=False, server_default="[]"),
            )


def downgrade() -> None:
    for table in _TABLES:
        op.drop_column(table, "externalEntries")
