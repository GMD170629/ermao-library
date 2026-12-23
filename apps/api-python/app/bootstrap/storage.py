"""Assemble system-directory statistics and direct directory cleanup."""

from functools import lru_cache
from pathlib import Path

from app.core.config import Settings
from app.modules.system.application.storage import StorageManagement
from app.modules.system.infrastructure.storage import FileSystemStorage


def storage_management(settings: Settings) -> StorageManagement:
    return _for_root(settings.resolved_storage_root)


@lru_cache(maxsize=1)
def _for_root(root: Path) -> StorageManagement:
    return StorageManagement(FileSystemStorage(root))
