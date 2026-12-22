"""Composition root for Backup application use cases."""

from dataclasses import dataclass

from sqlalchemy.orm import Session

from app.bootstrap.imports import get_library_root_resolver
from app.core.config import Settings
from app.modules.backup.application.operations import (
    CreateBackup,
    DeleteBackup,
    GetBackup,
    GetBackupDownload,
    ListBackups,
    RestoreBackup,
    UploadBackup,
)
from app.modules.backup.application.preview import PreviewMigration
from app.modules.backup.infrastructure.archive_store import FileSystemBackupArchiveStore
from app.modules.backup.infrastructure.migration import ArchiveMigrationReader


@dataclass(frozen=True, slots=True)
class BackupUseCases:
    upload: UploadBackup
    create: CreateBackup
    list: ListBackups
    get: GetBackup
    delete: DeleteBackup
    restore: RestoreBackup
    preview: PreviewMigration
    download: GetBackupDownload


def build_backup_use_cases(db: Session, settings: Settings) -> BackupUseCases:
    archive_store = FileSystemBackupArchiveStore(db, settings)
    return BackupUseCases(
        upload=UploadBackup(archive_store),
        create=CreateBackup(archive_store),
        list=ListBackups(archive_store),
        get=GetBackup(archive_store),
        delete=DeleteBackup(archive_store),
        restore=RestoreBackup(archive_store),
        preview=PreviewMigration(
            ArchiveMigrationReader(db, settings, get_library_root_resolver())
        ),
        download=GetBackupDownload(archive_store),
    )
