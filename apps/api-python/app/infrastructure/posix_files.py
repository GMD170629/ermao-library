"""POSIX-only operations used by descriptor-based file access."""

import os
import sys
from typing import Protocol, cast

if sys.platform == "win32":
    # Windows typeshed omits these members. Keep the original os module so
    # unsupported calls still fail and no file protection flags are dropped.
    class _Volume(Protocol):
        f_blocks: int
        f_bavail: int
        f_frsize: int
        f_flag: int

    class _PosixFiles(Protocol):
        O_DIRECTORY: int
        O_NOFOLLOW: int
        O_NONBLOCK: int
        ST_RDONLY: int

        def fstatvfs(self, fd: int, /) -> _Volume: ...
        def fchown(self, fd: int, uid: int, gid: int, /) -> None: ...
        def fchmod(self, fd: int, mode: int, /) -> None: ...

    posix = cast(_PosixFiles, os)
else:
    posix = os
