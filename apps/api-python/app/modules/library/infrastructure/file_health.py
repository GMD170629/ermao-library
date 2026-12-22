"""Read-only inspection of one catalogued file. No extraction or directory walk."""

import os
import stat
import zipfile
from collections.abc import Iterator
from contextlib import contextmanager
from pathlib import Path

from app.core.exception_diagnostics import capture_exception
from app.infrastructure.bounded_inspection import ZipInspectionReader
from app.modules.library.application.admin_health import IndexedFile
from app.modules.library.application.source_browser import SourceAccessError
from app.modules.library.domain.file_health import FileProblem, text_problem
from app.modules.library.domain.source_nodes import (
    SourceNodeRelativePath,
    parse_source_node_relative_path,
)
from app.modules.library.infrastructure.source_file_access import (
    open_library_directory,
    open_library_file,
)
from app.modules.library.infrastructure.source_paths import (
    resolve_existing_library_file,
)
from app.modules.publications.public import decode_txt_bytes

_TEXT_SAMPLE = 64 * 1024


def _reparse_point(path: Path) -> bool:
    attributes = getattr(path.lstat(), "st_file_attributes", None)
    return attributes is None or bool(attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT)


@contextmanager
def _open(root: Path, relative_path: str) -> Iterator[int]:
    if os.name != "nt":
        with open_library_file(root, relative_path, probe=True) as descriptor:
            yield descriptor
        return

    # Windows lacks dir_fd / O_NOFOLLOW. Reject junctions and symlinks
    # before using the same containment check as the detail adapter.
    if (
        "\\" in relative_path
        or ":" in relative_path
        or not isinstance(
            parse_source_node_relative_path(relative_path), SourceNodeRelativePath
        )
    ):
        raise SourceAccessError("INVALID_RELATIVE_PATH")
    current = root
    for part in ("", *relative_path.split("/")):
        current = current / part
        if _reparse_point(current):
            raise SourceAccessError("SOURCE_UNAVAILABLE")
    candidate = resolve_existing_library_file(str(root), relative_path)
    if candidate is None:
        raise SourceAccessError("SOURCE_UNAVAILABLE")
    with candidate.open("rb") as stream:
        yield stream.fileno()


def _root_available(root: Path) -> bool:
    # Empty mount points are indistinguishable from an offline volume.
    # Probe only one entry and never descend into it.
    try:
        if os.name == "nt":
            if _reparse_point(root):
                return False
            with os.scandir(root) as entries:
                return next(entries, None) is not None
        with open_library_directory(root, probe=True) as fd, os.scandir(fd) as entries:
            return next(entries, None) is not None
    except (SourceAccessError, OSError, ValueError) as error:
        capture_exception(error, level="debug")
        return False


def _inspect_content(fd: int, suffix: str, size: int) -> FileProblem | None:
    if size == 0:
        return "empty"
    if suffix in {".epub", ".cbz", ".zip"}:
        with ZipInspectionReader(os.dup(fd)) as archive:
            if archive.read(4) != b"PK\x03\x04" or not zipfile.is_zipfile(archive):
                return "archive"
    elif suffix == ".pdf":
        if b"%PDF-" not in os.read(fd, 1024):
            return "pdf"
        os.lseek(fd, max(0, size - 8192), os.SEEK_SET)
        if b"%%EOF" not in os.read(fd, 8192):
            return "pdf"
    elif suffix in {".mobi", ".azw3"}:
        # PalmDOC and Mobipocket use different Palm database signatures.
        if os.read(fd, 68)[60:68] not in {b"BOOKMOBI", b"TEXtREAd"}:
            return "mobi"
    elif suffix == ".txt":
        sample = os.read(fd, _TEXT_SAMPLE)
        complete = len(sample) == size
        decoded = decode_txt_bytes(sample, final=complete)
        return text_problem(decoded.text, complete=complete)
    return None


def inspect_file(file: IndexedFile) -> FileProblem | None:
    root = Path(file.root)
    try:
        root = root.expanduser()
        if not root.is_absolute():
            return "root"
        with _open(root, file.path) as fd:
            before = os.fstat(fd)
            finding = _inspect_content(fd, file.suffix, before.st_size)
            after = os.fstat(fd)
            if (after.st_size, after.st_mtime_ns) != (
                before.st_size,
                before.st_mtime_ns,
            ):
                return "changed"
            if finding:
                return finding
            if (file.size is not None and file.size != after.st_size) or (
                file.mtime_ns is not None and file.mtime_ns != after.st_mtime_ns
            ):
                return "changed"
    except FileNotFoundError as error:
        capture_exception(error, level="debug")
        return "missing" if _root_available(root) else "root"
    except (SourceAccessError, OSError, ValueError, RuntimeError) as error:
        capture_exception(error, level="debug")
        return "unavailable" if _root_available(root) else "root"
    return None
