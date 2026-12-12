"""Extend LibraryReadableResourceMetadata without rewriting historical values."""

import sqlalchemy as sa
from alembic import op

revision = "0059_publication_details"
down_revision = "0058_search_candidate_covers"
branch_labels = None
depends_on = None

_TABLE = "LibraryReadableResourceMetadata"
_COLUMNS = ('subtitle', 'publishedPartial')


def upgrade() -> None:
    present = {c["name"] for c in sa.inspect(op.get_bind()).get_columns(_TABLE)}
    for name in _COLUMNS:
        if name not in present:
            op.add_column(_TABLE, sa.Column(name, sa.Text(), nullable=True))


def downgrade() -> None:
    for name in reversed(_COLUMNS):
        op.drop_column(_TABLE, name)
