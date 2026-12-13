"""Persist revocable WiFi upload grants, separate from library data."""

import sqlalchemy as sa
from alembic import op

revision = "0065_wifi_session"
down_revision = "0064_transfer_files"
branch_labels = depends_on = None


def upgrade() -> None:
    op.create_table(
        "WifiSession",
        sa.Column("id", sa.String(191), primary_key=True),
        sa.Column("tokenHash", sa.String(64), unique=True, nullable=False),
        sa.Column(
            "actorId",
            sa.String(191),
            sa.ForeignKey("User.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "libraryId",
            sa.String(191),
            sa.ForeignKey("Library.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("directory", sa.Text, nullable=False),
        sa.Column("device", sa.Text),
        sa.Column("createdAt", sa.BigInteger, nullable=False),
        sa.Column("lastSeenAt", sa.BigInteger),
        sa.Column("endedAt", sa.BigInteger),
    )
    op.create_index(
        "WifiSession_actorId_endedAt_idx", "WifiSession", ["actorId", "endedAt"]
    )
    op.create_index("WifiSession_libraryId_idx", "WifiSession", ["libraryId"])
    op.add_column("DownloadTask", sa.Column("wifiSessionId", sa.String(191)))
    op.create_index("ix_DownloadTask_wifiSessionId", "DownloadTask", ["wifiSessionId"])


def downgrade() -> None:
    op.drop_index("ix_DownloadTask_wifiSessionId", table_name="DownloadTask")
    op.drop_column("DownloadTask", "wifiSessionId")
    op.drop_table("WifiSession")
