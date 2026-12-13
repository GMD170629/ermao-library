"""Rename the login identifier without rewriting existing values."""

from alembic import op

revision = "0063_login_account"
down_revision = "0062_title_page"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.alter_column("User", "email", new_column_name="account")


def downgrade() -> None:
    op.alter_column("User", "account", new_column_name="email")
