"""Read a title page in display order with a stable book identity tie-break."""

import sqlalchemy as sa
from alembic import op

revision = "0062_title_page"
down_revision = "0061_search_date_cover"
branch_labels = None
depends_on = None

INDEX = "LibraryBookMetadata_title_page_idx"
TABLE = "LibraryBookMetadata"


def upgrade() -> None:
    if INDEX not in {index["name"] for index in sa.inspect(op.get_bind()).get_indexes(TABLE)}:
        op.create_index(INDEX, TABLE, ["title", "bookId"])


def downgrade() -> None:
    op.drop_index(INDEX, table_name=TABLE)
