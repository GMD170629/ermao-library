"""Web-approved mobile sign-in and installation-specific fnOS bindings."""

import sqlalchemy as sa
from alembic import op

revision = "0066_mobile_login"
down_revision = "0065_wifi_session"
branch_labels = depends_on = None


def upgrade() -> None:
    op.create_table(
        "LoginInvitation",
        sa.Column("id", sa.String(64), primary_key=True),
        sa.Column(
            "sessionId",
            sa.String(191),
            sa.ForeignKey("Session.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("server", sa.String(191), nullable=False),
        sa.Column("expiresAt", sa.BigInteger, nullable=False),
        sa.Column("state", sa.String(16), nullable=False),
        sa.Column("chosen", sa.String(64)),
        sa.Column("issued", sa.String(191)),
    )
    op.create_table(
        "LoginApplication",
        sa.Column("id", sa.String(64), primary_key=True),
        sa.Column(
            "invitationId",
            sa.String(64),
            sa.ForeignKey("LoginInvitation.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("device", sa.Text, nullable=False),
        sa.Column("challenge", sa.String(43), nullable=False),
        sa.Column("code", sa.String(6), nullable=False),
        sa.Column("state", sa.String(16), nullable=False),
        sa.UniqueConstraint("invitationId", "challenge"),
        sa.UniqueConstraint("invitationId", "code"),
    )
    op.create_table(
        "FnosBinding",
        sa.Column("id", sa.String(64), primary_key=True),
        sa.Column("server", sa.String(191), nullable=False),
        sa.Column("installation", sa.String(64), nullable=False),
        sa.Column("uid", sa.String(64), nullable=False),
        sa.Column("username", sa.Text, nullable=False),
        sa.Column(
            "userId",
            sa.String(191),
            sa.ForeignKey("User.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.UniqueConstraint("server", "installation", "uid"),
    )
    op.create_table(
        "FnosProofUse",
        sa.Column("nonce", sa.String(64), primary_key=True),
        sa.Column("expiresAt", sa.BigInteger, nullable=False),
    )
    for table, name, column in (
        ("LoginInvitation", "LoginInvitation_session_idx", "sessionId"),
        ("LoginInvitation", "LoginInvitation_expires_idx", "expiresAt"),
        ("FnosBinding", "FnosBinding_user_idx", "userId"),
        ("FnosProofUse", "FnosProofUse_expires_idx", "expiresAt"),
    ):
        op.create_index(name, table, [column])


def downgrade() -> None:
    for name in ("FnosProofUse", "FnosBinding", "LoginApplication", "LoginInvitation"):
        op.drop_table(name)
