"""Acquisition and file handoff."""

import sqlalchemy as sa
from alembic import op

revision = "0064_transfer_files"
down_revision = "0063_login_account"
branch_labels = depends_on = None


def upgrade() -> None:
    op.add_column(
        "SourceSearchRecord", sa.Column("remoteVersion", sa.Text, nullable=True)
    )
    op.add_column(
        "SourceSearchRecord",
        sa.Column("remoteUpdatedAt", sa.BigInteger(), nullable=True),
    )
    op.add_column(
        "SourceSearchRecord", sa.Column("lastSeenAt", sa.BigInteger(), nullable=True)
    )
    with op.batch_alter_table("DownloadTask") as batch:
        batch.add_column(sa.Column("actorId", sa.String(191), nullable=True))
        batch.add_column(
            sa.Column(
                "libraryId",
                sa.String(191),
                sa.ForeignKey(
                    "Library.id",
                    name="fk_transfer_library",
                    ondelete="SET NULL",
                    onupdate="CASCADE",
                ),
                nullable=True,
            )
        )
        batch.add_column(sa.Column("targetDirectory", sa.Text, nullable=True))
        batch.add_column(
            sa.Column("origin", sa.String(191), server_default="LEGACY", nullable=False)
        )
        batch.add_column(sa.Column("totalBytes", sa.Integer, nullable=True))
        batch.add_column(
            sa.Column(
                "transferredBytes", sa.Integer, server_default="0", nullable=False
            )
        )
        batch.add_column(sa.Column("resumeData", sa.JSON, nullable=True))
        batch.add_column(sa.Column("requestId", sa.String(191), nullable=True))
        batch.add_column(sa.Column("errorCode", sa.String(191), nullable=True))
        batch.add_column(sa.Column("startedAt", sa.BigInteger(), nullable=True))
        batch.add_column(sa.Column("completedAt", sa.BigInteger(), nullable=True))
    op.create_index(
        "DownloadTask_actorId_requestId_idx",
        "DownloadTask",
        ["actorId", "requestId"],
        unique=True,
    )
    op.create_index(
        "DownloadTask_libraryId_idx", "DownloadTask", ["libraryId"], unique=False
    )
    op.create_index(
        "DownloadTask_actorId_createdAt_idx",
        "DownloadTask",
        ["actorId", "createdAt"],
        unique=False,
    )
    op.create_table(
        "TransferFile",
        sa.Column("id", sa.String(191), primary_key=True),
        sa.Column(
            "taskId",
            sa.String(191),
            sa.ForeignKey("DownloadTask.id", ondelete="CASCADE", onupdate="CASCADE"),
            nullable=False,
        ),
        sa.Column("relativePath", sa.Text, nullable=False),
        sa.Column("publishedPath", sa.Text, nullable=True),
        sa.Column("sizeBytes", sa.Integer, nullable=True),
        sa.Column("status", sa.String(191), nullable=False),
        sa.Column("stagingPath", sa.Text, nullable=True),
        sa.Column("publicationProof", sa.JSON, nullable=True),
        sa.Column("errorCode", sa.String(191), nullable=True),
        sa.Column("errorMessage", sa.Text, nullable=True),
        sa.Column("publishedAt", sa.BigInteger(), nullable=True),
        sa.Column("createdAt", sa.BigInteger(), nullable=False),
        sa.Column("updatedAt", sa.BigInteger(), nullable=False),
    )
    op.create_index("TransferFile_taskId_idx", "TransferFile", ["taskId"], unique=False)
    op.create_table(
        "TransferImportLink",
        sa.Column("id", sa.String(191), primary_key=True),
        sa.Column(
            "transferFileId",
            sa.String(191),
            sa.ForeignKey("TransferFile.id", ondelete="CASCADE", onupdate="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "importTaskId",
            sa.String(191),
            sa.ForeignKey(
                "LibraryImportTask.id", ondelete="CASCADE", onupdate="CASCADE"
            ),
            nullable=False,
        ),
        sa.Column("requestId", sa.String(191), nullable=False),
        sa.Column("createdAt", sa.BigInteger(), nullable=False),
    )
    op.create_index(
        "TransferImportLink_transferFileId_importTaskId_idx",
        "TransferImportLink",
        ["transferFileId", "importTaskId"],
        unique=True,
    )
    op.create_index(
        "TransferImportLink_importTaskId_idx",
        "TransferImportLink",
        ["importTaskId"],
        unique=False,
    )
    op.create_index(
        "TransferImportLink_requestId_idx",
        "TransferImportLink",
        ["requestId"],
        unique=False,
    )


def downgrade() -> None:
    op.drop_index("TransferImportLink_requestId_idx", table_name="TransferImportLink")
    op.drop_index(
        "TransferImportLink_importTaskId_idx", table_name="TransferImportLink"
    )
    op.drop_index(
        "TransferImportLink_transferFileId_importTaskId_idx",
        table_name="TransferImportLink",
    )
    op.drop_table("TransferImportLink")
    op.drop_index("TransferFile_taskId_idx", table_name="TransferFile")
    op.drop_table("TransferFile")
    op.drop_index("DownloadTask_actorId_createdAt_idx", table_name="DownloadTask")
    op.drop_index("DownloadTask_libraryId_idx", table_name="DownloadTask")
    op.drop_index("DownloadTask_actorId_requestId_idx", table_name="DownloadTask")
    with op.batch_alter_table("DownloadTask") as batch:
        batch.drop_constraint("fk_transfer_library", type_="foreignkey")
        batch.drop_column("completedAt")
        batch.drop_column("startedAt")
        batch.drop_column("errorCode")
        batch.drop_column("requestId")
        batch.drop_column("resumeData")
        batch.drop_column("transferredBytes")
        batch.drop_column("totalBytes")
        batch.drop_column("origin")
        batch.drop_column("targetDirectory")
        batch.drop_column("libraryId")
        batch.drop_column("actorId")
    op.drop_column("SourceSearchRecord", "lastSeenAt")
    op.drop_column("SourceSearchRecord", "remoteUpdatedAt")
    op.drop_column("SourceSearchRecord", "remoteVersion")
