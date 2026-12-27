"""Separate opt-in synchronization of personal font and background files."""

import sqlalchemy as sa
from alembic import op

revision = "0069_reader_preference_files"
down_revision = "0068_reader_annotations"
branch_labels = depends_on = None


def upgrade() -> None:
    table = "ReaderPreferenceFileV6"
    if not sa.inspect(op.get_bind()).has_table(table):
        op.create_table(
            table,
            sa.Column(
                "userId",
                sa.String(191),
                sa.ForeignKey("User.id", ondelete="CASCADE", onupdate="CASCADE"),
                primary_key=True,
            ),
            sa.Column("assetId", sa.Text, primary_key=True),
            sa.Column("payload", sa.LargeBinary, nullable=False),
        )


def downgrade() -> None:
    op.drop_table("ReaderPreferenceFileV6")
