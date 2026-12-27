"""One revisioned annotation per reader and resource, including deletion markers."""

import sqlalchemy as sa
from alembic import op

revision = "0068_reader_annotations"
down_revision = "0067_library_custom_fields"
branch_labels = depends_on = None


def upgrade() -> None:
    table = "ReaderAnnotationV5"
    if not sa.inspect(op.get_bind()).has_table(table):
        op.create_table(
            table,
            sa.Column(
                "userId",
                sa.String(191),
                sa.ForeignKey("User.id", ondelete="CASCADE", onupdate="CASCADE"),
                primary_key=True,
            ),
            sa.Column(
                "resourceId",
                sa.String(191),
                sa.ForeignKey(
                    "LibraryReadableResource.id", ondelete="CASCADE", onupdate="CASCADE"
                ),
                primary_key=True,
            ),
            sa.Column("annotationId", sa.Text, primary_key=True),
            sa.Column("revision", sa.Integer, nullable=False),
            sa.Column("mutationId", sa.Text, nullable=False),
            sa.Column("noteJson", sa.Text, nullable=True),
            sa.Column("locatorJson", sa.Text, nullable=True),
        )
    op.create_index(
        "ReaderAnnotationV5_owner_revision",
        table,
        ["userId", "resourceId", "revision"],
        unique=True,
        if_not_exists=True,
    )
    op.create_index(
        "ReaderAnnotationV5_resource", table, ["resourceId"], if_not_exists=True
    )


def downgrade() -> None:
    op.drop_table("ReaderAnnotationV5")
