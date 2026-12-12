"""Read authorized candidate dates without a second book lookup."""

import sqlalchemy as sa
from alembic import op

revision = "0061_search_date_cover"
down_revision = "0060_filename_template"
branch_labels = None
depends_on = None

INDEX = "LibraryBook_identity_scope_cover_idx"
SCOPE = ["id", "visibilityState", "libraryId"]


def _replace(columns: list[str]) -> None:
    indexes = sa.inspect(op.get_bind()).get_indexes("LibraryBook")
    existing = next((index for index in indexes if index["name"] == INDEX), None)
    if existing is not None:
        if existing["column_names"] == columns:
            return
        op.drop_index(INDEX, table_name="LibraryBook")
    op.create_index(INDEX, "LibraryBook", columns)


def upgrade() -> None:
    _replace([*SCOPE, "createdAt", "updatedAt"])


def downgrade() -> None:
    _replace(SCOPE)
