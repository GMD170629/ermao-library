"""In-memory 7z member reads for the comic archive adapter."""

from __future__ import annotations

import io
import lzma
import stat
import zipfile
from pathlib import Path
from typing import BinaryIO, Literal

import py7zr
from py7zr.exceptions import ArchiveError, PasswordRequired
from py7zr.io import BytesIOFactory

from app.core.exception_diagnostics import capture_exception


class SevenZipComic:
    """Expose 7z directory facts without unpacking pages into the library."""

    def __init__(self, source: Path | BinaryIO, password: str | None) -> None:
        self._archive = py7zr.SevenZipFile(source, mode="r", password=password)
        try:
            if self._archive.needs_password() and not password:
                raise PasswordRequired("Encrypted 7z")
            self._entries = [
                self._entry(item)
                for item in self._archive.list()
                if item.is_file or item.is_directory or item.is_symlink
            ]
            self._index = {item.filename: item for item in self._entries}
        except Exception as error:
            capture_exception(error, persist=False)
            self._archive.close()
            raise

    @staticmethod
    def _entry(item: py7zr.FileInfo) -> zipfile.ZipInfo:
        name = item.filename
        if item.is_directory and not name.endswith("/"):
            name += "/"
        info = zipfile.ZipInfo(name)
        info.file_size = item.uncompressed
        info.compress_size = item.compressed or 0
        info.external_attr = (stat.S_IFLNK if item.is_symlink else stat.S_IFREG) << 16
        info.CRC = item.crc32 or 0
        return info

    def infolist(self) -> list[zipfile.ZipInfo]:
        return self._entries

    def getinfo(self, name: str) -> zipfile.ZipInfo:
        return self._index[name]

    def open(self, name: str, mode: Literal["r"] = "r") -> io.BytesIO:
        info = self.getinfo(name)
        # One selected member. A solid block may require decoding earlier bytes,
        # but those preceding pages are never written or retained.
        factory = BytesIOFactory(info.file_size)
        try:
            self._archive.reset()
            self._archive.extract(targets=[name], factory=factory)
            (product,) = factory.products.values()
            if product.size() != info.file_size:
                raise zipfile.BadZipFile("7z member size mismatch")
            product.seek(0)
            return io.BytesIO(product.read())
        except (ArchiveError, lzma.LZMAError, ValueError, EOFError) as error:
            capture_exception(error, persist=False)
            raise zipfile.BadZipFile("Unable to decode 7z member") from error

    def close(self) -> None:
        self._archive.close()
