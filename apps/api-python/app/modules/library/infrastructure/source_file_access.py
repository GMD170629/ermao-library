"""Descriptor-relative file access anchored at a configured library root."""

import os
import stat
from collections.abc import Iterator
from contextlib import contextmanager
from pathlib import Path

from app.core.exception_diagnostics import capture_exception
from app.infrastructure.posix_files import posix
from app.modules.library.application.source_browser import SourceAccessError
from app.modules.library.domain.source_nodes import (
    SourceNodeRelativePath,
    parse_source_node_relative_path,
)


@contextmanager
def open_library_directory(
    root: Path, relative_path: str = "", *, probe: bool = False
) -> Iterator[int]:
    if relative_path and (
        "\\" in relative_path
        or not isinstance(
            parse_source_node_relative_path(relative_path), SourceNodeRelativePath
        )
    ):
        raise SourceAccessError("INVALID_RELATIVE_PATH")
    descriptors: list[int] = []
    try:
        try:
            directory = os.open(
                root, os.O_RDONLY | posix.O_DIRECTORY | posix.O_NOFOLLOW
            )
            descriptors.append(directory)
            for name in relative_path.split("/") if relative_path else ():
                directory = os.open(
                    name,
                    os.O_RDONLY | posix.O_DIRECTORY | posix.O_NOFOLLOW,
                    dir_fd=directory,
                )
                descriptors.append(directory)
        except FileNotFoundError as _caught_error:
            capture_exception(
                _caught_error, level="debug" if probe else None, persist=False
            )
            raise
        except OSError as error:
            capture_exception(error, level="debug" if probe else None, persist=False)
            raise SourceAccessError("SOURCE_UNAVAILABLE") from error
        yield directory
    finally:
        for descriptor in reversed(descriptors):
            os.close(descriptor)


@contextmanager
def open_library_file(
    root: Path, relative_path: str, *, probe: bool = False
) -> Iterator[int]:
    if "\\" in relative_path or not isinstance(
        parse_source_node_relative_path(relative_path), SourceNodeRelativePath
    ):
        raise SourceAccessError("INVALID_RELATIVE_PATH")
    parent, _, name = relative_path.rpartition("/")
    with open_library_directory(root, parent, probe=probe) as directory:
        try:
            descriptor = os.open(
                name,
                os.O_RDONLY | posix.O_NOFOLLOW | posix.O_NONBLOCK,
                dir_fd=directory,
            )
        except FileNotFoundError as _caught_error:
            capture_exception(
                _caught_error, level="debug" if probe else None, persist=False
            )
            raise
        except OSError as error:
            capture_exception(error, level="debug" if probe else None, persist=False)
            raise SourceAccessError("SOURCE_UNAVAILABLE") from error
        try:
            if not stat.S_ISREG(os.fstat(descriptor).st_mode):
                raise SourceAccessError("REGULAR_FILE_REQUIRED")
            yield descriptor
        finally:
            os.close(descriptor)
