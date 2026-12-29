"""Library original paths, descriptor opening and asset delivery versions."""

from __future__ import annotations

import logging
import os
from pathlib import Path
from typing import BinaryIO

from app.core.exception_diagnostics import capture_exception, record_exception


def safe_source_path(root_value: str, relative_value: str) -> Path | None:
    try:
        root = Path(root_value).expanduser().resolve(strict=True)
        candidate = root.joinpath(*Path(relative_value).parts)
        resolved = candidate.resolve(strict=True)
        resolved.relative_to(root)
    except (OSError, ValueError, RuntimeError) as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.media.infrastructure.original_file.safe_source_path.failed",
            error,
        )
        return None
    if resolved != candidate or not resolved.is_file():
        return None
    return resolved


def open_original(path: Path) -> BinaryIO:
    """Never follow a final symlink swapped in after root validation."""
    return open(
        path,
        "rb",
        opener=lambda name, flags: os.open(name, flags | getattr(os, "O_NOFOLLOW", 0)),
    )


def asset_version(stat: os.stat_result) -> str:
    return f"{stat.st_size}:{stat.st_mtime_ns // 1_000_000}"
