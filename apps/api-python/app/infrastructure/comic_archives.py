"""Format-aware, read-only access to comic containers and nested volumes."""

from __future__ import annotations

import io
import logging
import lzma
import math
import re
import shutil
import stat
import zipfile
from contextlib import ExitStack
from dataclasses import dataclass, replace
from pathlib import Path
from typing import BinaryIO, Literal, Self, TypeAlias, cast
from xml.etree import ElementTree

import pyzipper  # type: ignore[import-untyped]

# rarfile has no published typing metadata; ComicArchive is the typed adapter boundary.
import rarfile  # type: ignore[import-not-found,import-untyped]
from py7zr.exceptions import ArchiveError as SevenZipError
from py7zr.exceptions import PasswordRequired

from app.contracts.comic_formats import COMIC_ARCHIVE_EXTENSIONS
from app.contracts.reader_safety_policy_generated import (
    READER_SAFETY_FORMATS,
    ReaderSafetyAction,
    ReaderSafetyDecision,
    ReaderSafetyDecisionContext,
    ReaderSafetyFormat,
    ReaderSafetyResourceRole,
    ReaderSafetyRuleId,
    evaluate_reader_safety,
    reader_safety_comic_page_mime_type,
    reader_safety_rule,
)
from app.core.exception_diagnostics import capture_exception, record_exception
from app.core.natural_sort import natural_sort_key
from app.infrastructure.archive_integrity import (
    UnsafeArchivePathError,
    normalize_archive_path,
)
from app.infrastructure.bounded_inspection import (
    ZipInspectionReader,
)
from app.infrastructure.comic_images import needs_portable_image, portable_comic_image
from app.infrastructure.seven_zip_comic import SevenZipComic
from app.modules.imports.application.comic_types import (
    ComicArchiveInspection,
    ComicInfoMetadata,
    ComicPageInspection,
)
from app.modules.imports.application.errors import (
    ComicArchiveBackendUnavailableError,
    ComicArchiveEncryptedError,
    ComicArchiveError,
    ComicArchiveInvalidError,
    ComicArchiveMultiVolumeError,
)

_NUMBER = r"(?P<value>\d+(?:\.\d+)?)"
_ORDINAL_PREFIX = chr(0x7B2C)
_RESOURCE_UNITS = "".join(
    chr(codepoint) for codepoint in (0x5377, 0x518C, 0x90E8, 0x96C6)
)
_STRUCTURED_RESOURCE_PATTERNS = (
    re.compile(rf"^{_NUMBER}$", re.IGNORECASE),
    re.compile(rf"^{_NUMBER}\s*(?:of|/)\s*\d+(?:\.\d+)?$", re.IGNORECASE),
    re.compile(rf"^(?:vol(?:ume)?\.?|book)\s*{_NUMBER}$", re.IGNORECASE),
    re.compile(
        rf"^{re.escape(_ORDINAL_PREFIX)}\s*{_NUMBER}\s*[{re.escape(_RESOURCE_UNITS)}]$",
        re.IGNORECASE,
    ),
)


def _comic_policy_error(
    rule_id: ReaderSafetyRuleId,
    message: str,
    error_type: type[ComicArchiveError] = ComicArchiveInvalidError,
    *,
    expected_action: ReaderSafetyAction | None = None,
    optional: bool = False,
) -> ComicArchiveError:
    decision = _comic_policy_decision(rule_id, optional=optional)
    if expected_action is not None and decision.action is not expected_action:
        raise RuntimeError(
            f"generated comic rule {rule_id.value} has an unexpected action"
        )
    if (
        decision.action
        not in {
            ReaderSafetyAction.BLOCK_RESOURCE,
            ReaderSafetyAction.REJECT_PUBLICATION,
        }
        or decision.error_code is None
        or decision.rule_id is None
    ):
        raise RuntimeError(f"generated comic rule {rule_id.value} is not a rejection")
    return error_type(
        message,
        code=decision.error_code.value,
        rule_id=decision.rule_id.value,
    )


def _comic_policy_decision(
    rule_id: ReaderSafetyRuleId,
    *,
    optional: bool,
) -> ReaderSafetyDecision:
    rule = reader_safety_rule(rule_id)
    role = (
        ReaderSafetyResourceRole.OPTIONAL_RESOURCE
        if optional
        else ReaderSafetyResourceRole.READING_ORDER
    )
    decisions = evaluate_reader_safety(
        ReaderSafetyDecisionContext(
            format=ReaderSafetyFormat.CBZ,
            resource_role=role,
            facts=(rule.trigger,),
            enforcement_available=True,
            can_isolate=False,
        )
    )
    decision = next((item for item in decisions if item.rule_id is rule_id), None)
    if decision is None:
        raise RuntimeError(f"generated comic rule {rule_id.value} is unavailable")
    return decision


def _comic_integrity_error(
    message: str,
    *,
    optional: bool,
) -> ComicArchiveInvalidError:
    decision = _comic_policy_decision(
        ReaderSafetyRuleId.COMIC_RESOURCE_INTEGRITY,
        optional=optional,
    )
    if decision.classification != "INTEGRITY" or decision.error_code is None:
        raise RuntimeError("generated comic integrity rule is inconsistent")
    expected_action = (
        ReaderSafetyAction.BLOCK_RESOURCE
        if optional
        else ReaderSafetyAction.REJECT_PUBLICATION
    )
    if decision.action is not expected_action:
        raise RuntimeError("generated comic integrity action is inconsistent")
    return ComicArchiveInvalidError(
        message,
        code=decision.error_code.value,
        rule_id=decision.rule_id.value if decision.rule_id is not None else None,
    )


def _comic_capability_error(
    message: str,
    error_type: type[ComicArchiveError] = ComicArchiveInvalidError,
) -> ComicArchiveError:
    return _comic_policy_error(
        ReaderSafetyRuleId.COMIC_PAGE_MIME,
        message,
        error_type,
        expected_action=ReaderSafetyAction.BLOCK_RESOURCE,
    )


def _title_from_file(path: Path) -> str:
    return re.sub(r"[_-]+", " ", path.stem).strip() or path.name


def _safe_entry_name(name: str) -> bool:
    try:
        normalize_archive_path(name)
    except UnsafeArchivePathError as _caught_error:
        # diagnostics-control-flow: Unsafe names are quarantined, never extracted; required entries are validated separately.
        capture_exception(_caught_error)
        return False
    return True


def _canonical_entry_name(name: str) -> str:
    return normalize_archive_path(name)


def _ignored_entry(name: str) -> bool:
    parts = _canonical_entry_name(name).split("/")
    last = parts[-1]
    return (
        "__MACOSX" in parts
        or last in {".DS_Store", "Thumbs.db"}
        or last.startswith("._")
        # Recognized text attachments are not comic pages. Unknown extensions
        # remain candidates for the client decoder, as before.
        or Path(last).suffix.casefold()
        == READER_SAFETY_FORMATS[ReaderSafetyFormat.TXT].extension
    )


def _is_comic_info(name: str) -> bool:
    return _canonical_entry_name(name).rsplit("/", 1)[-1].casefold() == "comicinfo.xml"


def _split_tags(value: str | None) -> list[str]:
    return [tag.strip() for tag in re.split(r"[,，;]", value or "") if tag.strip()]


def _first_text(xml: str, tag: str) -> str | None:
    match = re.search(
        rf"<(?:[\w]+:)?{re.escape(tag)}\b[^>]*>([\s\S]*?)</(?:[\w]+:)?{re.escape(tag)}>",
        xml,
        re.IGNORECASE,
    )
    if match is None:
        return None
    value = re.sub(r"<!\[CDATA\[([\s\S]*?)\]\]>", r"\1", match.group(1))
    value = re.sub(r"<[^>]+>", " ", value)
    try:
        value = ElementTree.fromstring(f"<x>{value}</x>").text or value
    except ElementTree.ParseError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "infrastructure.comic_archives._first_text.failed",
            error,
        )
    return re.sub(r"\s+", " ", value).strip() or None


def _parse_resource_index(value: object | None) -> float | None:
    normalized = str(value or "").strip()
    if not normalized:
        return None
    for pattern in _STRUCTURED_RESOURCE_PATTERNS:
        match = pattern.fullmatch(normalized)
        if match is None:
            continue
        parsed = float(match.group("value"))
        return parsed if math.isfinite(parsed) and parsed >= 0 else None
    return None


@dataclass(frozen=True, slots=True)
class ComicArchiveEntry:
    filename: str
    file_size: int
    checksum: int | None
    directory: bool
    compressed_size: int
    encrypted: bool
    unix_mode: int

    def is_dir(self) -> bool:
        return self.directory


@dataclass(frozen=True, slots=True)
class _ComicArchiveValidation:
    integrity_entries: frozenset[str]
    encrypted_entries: frozenset[str]
    quarantined_entries: frozenset[str]


ArchiveImplementation: TypeAlias = (
    zipfile.ZipFile | rarfile.RarFile | SevenZipComic | pyzipper.AESZipFile
)


class ComicArchiveStream:
    """Binary entry stream that translates RAR backend failures."""

    def __init__(self, source: BinaryIO) -> None:
        self._source = source

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *_exc: object) -> None:
        self.close()

    def close(self) -> None:
        self._source.close()

    def read(self, size: int = -1) -> bytes:
        try:
            return self._source.read(size)
        except rarfile.RarCannotExec as exc:
            capture_exception(exc, persist=False)
            raise ComicArchiveBackendUnavailableError(
                "系统缺少 RAR 解压器，请安装 unrar 或 unar"
            ) from exc
        except (rarfile.PasswordRequired, rarfile.RarWrongPassword) as exc:
            capture_exception(exc, persist=False)
            raise _comic_capability_error(
                "RAR 漫画压缩包需要密码",
                ComicArchiveEncryptedError,
            ) from exc
        except rarfile.Error as exc:
            capture_exception(exc, persist=False)
            raise _comic_integrity_error(
                "RAR 漫画压缩包条目校验失败",
                optional=True,
            ) from exc
        except RuntimeError as exc:
            capture_exception(exc)
            if "encrypt" in str(exc).casefold() or "password" in str(exc).casefold():
                raise _comic_capability_error(
                    "漫画压缩包需要密码",
                    ComicArchiveEncryptedError,
                ) from exc
            raise _comic_integrity_error(
                "漫画压缩包条目校验失败",
                optional=True,
            ) from exc
        except (zipfile.BadZipFile, pyzipper.BadZipFile) as exc:
            capture_exception(exc, persist=False)
            raise _comic_integrity_error(
                "漫画压缩包条目校验失败",
                optional=True,
            ) from exc


class ComicArchive:
    """A virtual path crosses an archive boundary at each `!/` separator."""

    def __init__(
        self, path: Path, *, source: BinaryIO | None = None, password: str | None = None
    ) -> None:
        self.path = path
        self._password = password
        self._children = ExitStack()
        self._child: tuple[str, ComicArchive] | None = None
        self._archive = self._open(path, source, password)
        self._canonical_entries: dict[str, list] = {}
        for info in self._archive.infolist():
            if _safe_entry_name(info.filename):
                self._canonical_entries.setdefault(
                    _canonical_entry_name(info.filename), []
                ).append(info)

    @staticmethod
    def _open(
        path: Path, source: BinaryIO | None, password: str | None
    ) -> ArchiveImplementation:
        if path.suffix.lower() in {".cb7", ".7z"}:
            try:
                return SevenZipComic(source if source is not None else path, password)
            except PasswordRequired as exc:
                capture_exception(exc, persist=False)
                raise _comic_capability_error(
                    "7z 漫画压缩包需要密码", ComicArchiveEncryptedError
                ) from exc
            except (SevenZipError, lzma.LZMAError, ValueError, EOFError) as exc:
                capture_exception(exc, persist=False)
                if password:
                    raise _comic_capability_error(
                        "无法解锁漫画压缩包", ComicArchiveEncryptedError
                    ) from exc
                raise _comic_policy_error(
                    ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE, "7z 漫画压缩包已损坏"
                ) from exc
        if path.suffix.lower() in {".cbr", ".rar"}:
            archive: rarfile.RarFile | None = None
            try:
                archive = rarfile.RarFile(source if source is not None else path)
                if archive.needs_password() and password:
                    archive.setpassword(password)
                elif archive.needs_password():
                    archive.close()
                    raise _comic_capability_error(
                        "RAR 漫画压缩包需要密码",
                        ComicArchiveEncryptedError,
                    )
                if len(archive.volumelist()) != 1:
                    archive.close()
                    raise _comic_policy_error(
                        ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE,
                        "暂不支持分卷 RAR 漫画压缩包",
                        ComicArchiveMultiVolumeError,
                    )
                if source is None:
                    rarfile.tool_setup()
                return archive
            except ComicArchiveError as _caught_error:
                capture_exception(_caught_error, persist=False)
                raise
            except (rarfile.PasswordRequired, rarfile.RarWrongPassword) as exc:
                capture_exception(exc, persist=False)
                raise _comic_capability_error(
                    "RAR 漫画压缩包需要密码",
                    ComicArchiveEncryptedError,
                ) from exc
            except rarfile.NeedFirstVolume as exc:
                capture_exception(exc, persist=False)
                raise _comic_policy_error(
                    ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE,
                    "暂不支持分卷 RAR 漫画压缩包",
                    ComicArchiveMultiVolumeError,
                ) from exc
            except rarfile.RarCannotExec as exc:
                capture_exception(exc)
                if archive is not None:
                    archive.close()
                raise ComicArchiveBackendUnavailableError(
                    "系统缺少 RAR 解压器，请安装 unrar 或 unar"
                ) from exc
            except rarfile.Error as exc:
                capture_exception(exc)
                if archive is not None:
                    archive.close()
                raise _comic_policy_error(
                    ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE,
                    "RAR 漫画压缩包已损坏或不受支持",
                ) from exc
        try:
            if password:
                encrypted_zip = pyzipper.AESZipFile(
                    source if source is not None else path
                )
                encrypted_zip.setpassword(password.encode("utf-8"))
                return encrypted_zip
            return zipfile.ZipFile(source if source is not None else path)
        except (zipfile.BadZipFile, pyzipper.BadZipFile) as exc:
            capture_exception(exc, persist=False)
            raise _comic_policy_error(
                ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE,
                "ZIP 漫画压缩包已损坏",
            ) from exc

    def __enter__(self) -> Self:
        return self

    def __exit__(self, *_exc: object) -> None:
        self.close()

    def close(self) -> None:
        self._children.close()
        self._archive.close()
        self._child = None
        self._password = None

    def infolist(self) -> list[ComicArchiveEntry]:
        # Directory facts only; local headers are checked when a member is opened.
        return [self._entry(info) for info in self._archive.infolist()]

    def _member(self, name: str) -> tuple[ComicArchive, str]:
        # Real filenames containing the separator still address their own entry.
        if "!/" not in name or _canonical_entry_name(name) in self._canonical_entries:
            return self, name
        prefix, _, child_path = name.partition("!/")
        if Path(prefix).suffix.lower() not in COMIC_ARCHIVE_EXTENSIONS:
            return self, name
        if self._child is None or self._child[0] != prefix:
            self._children.close()
            self._child = None
            child = self._children.enter_context(self._open_child(prefix))
            self._child = (prefix, child)
        return self._child[1]._member(child_path)

    def _open_child(self, name: str) -> ComicArchive:
        return ComicArchive(
            Path(name), source=io.BytesIO(self.read(name)), password=self._password
        )

    def getinfo(self, name: str) -> ComicArchiveEntry:
        archive, member = self._member(name)
        if archive is not self:
            return replace(archive.getinfo(member), filename=name)
        try:
            self._raise_if_ambiguous(name)
            return self._entry(self._archive.getinfo(name))
        except (KeyError, rarfile.NoRarEntry) as exc:
            capture_exception(exc, persist=False)
            raise KeyError(name) from exc

    def open(
        self, entry: str | ComicArchiveEntry, mode: Literal["r"] = "r"
    ) -> ComicArchiveStream:
        name = entry.filename if isinstance(entry, ComicArchiveEntry) else entry
        archive, member = self._member(name)
        if archive is not self:
            return archive.open(member, mode)
        try:
            self._raise_if_ambiguous(name)
            source = cast(BinaryIO, self._archive.open(name, mode))
            return ComicArchiveStream(source)
        except rarfile.RarCannotExec as exc:
            capture_exception(exc, persist=False)
            raise ComicArchiveBackendUnavailableError(
                "系统缺少 RAR 解压器，请安装 unrar 或 unar"
            ) from exc
        except (rarfile.PasswordRequired, rarfile.RarWrongPassword) as exc:
            capture_exception(exc, persist=False)
            raise _comic_capability_error(
                "RAR 漫画压缩包需要密码",
                ComicArchiveEncryptedError,
            ) from exc
        except rarfile.Error as exc:
            capture_exception(exc, persist=False)
            raise _comic_integrity_error(
                "漫画压缩包条目校验失败",
                optional=True,
            ) from exc
        except RuntimeError as exc:
            capture_exception(exc)
            if "encrypt" in str(exc).casefold() or "password" in str(exc).casefold():
                raise _comic_capability_error(
                    "漫画压缩包需要密码",
                    ComicArchiveEncryptedError,
                ) from exc
            raise _comic_integrity_error(
                "漫画压缩包条目校验失败",
                optional=True,
            ) from exc
        except (zipfile.BadZipFile, pyzipper.BadZipFile) as exc:
            capture_exception(exc, persist=False)
            raise _comic_integrity_error(
                "漫画压缩包条目校验失败",
                optional=True,
            ) from exc

    def read(self, entry: str | ComicArchiveEntry) -> bytes:
        with self.open(entry) as source:
            return source.read()

    def _raise_if_ambiguous(self, name: str) -> None:
        if not _safe_entry_name(name):
            raise _comic_policy_error(
                ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE,
                "漫画压缩包包含不安全路径",
                optional=True,
            )
        canonical_name = _canonical_entry_name(name)
        matches = self._canonical_entries.get(canonical_name, [])
        if len(matches) > 1:
            raise _comic_integrity_error(
                "漫画压缩包包含规范化重复路径",
                optional=True,
            )
        if any(
            stat.S_ISLNK(int(getattr(info, "external_attr", 0)) >> 16)
            for info in matches
        ):
            raise _comic_policy_error(
                ReaderSafetyRuleId.COMIC_ARCHIVE_STRUCTURE,
                "漫画压缩包包含符号链接",
                optional=True,
            )

    def _entry(
        self,
        info: zipfile.ZipInfo | rarfile.RarInfo,
    ) -> ComicArchiveEntry:
        flag_bits = int(getattr(info, "flag_bits", 0))
        external_attr = int(getattr(info, "external_attr", 0))
        return ComicArchiveEntry(
            filename=info.filename,
            file_size=int(info.file_size),
            checksum=int(info.CRC) if info.CRC is not None else None,
            directory=info.is_dir(),
            compressed_size=int(getattr(info, "compress_size", info.file_size)),
            encrypted=(
                bool(info.needs_password())
                if hasattr(info, "needs_password")
                else bool(flag_bits & 0x1)
            ),
            unix_mode=(external_attr >> 16) & 0xFFFF,
        )


def open_comic_archive(path: Path, *, password: str | None = None) -> ComicArchive:
    return ComicArchive(path, password=password)


def _readable_members(
    archive: ComicArchive, *, verify_password: bool
) -> list[ComicArchiveEntry]:
    entries = archive.infolist()
    validation = _validate_comic_entries(entries)
    result: list[ComicArchiveEntry] = []
    for entry in entries:
        name = entry.filename
        if entry.is_dir() or not _safe_entry_name(name) or _ignored_entry(name):
            continue
        canonical = _canonical_entry_name(name)
        if (
            canonical in validation.quarantined_entries
            or canonical in validation.integrity_entries
        ):
            continue
        if entry.encrypted and not _is_comic_info(name):
            if not archive._password:
                raise _comic_capability_error(
                    "漫画压缩包需要密码", ComicArchiveEncryptedError
                )
            if verify_password:
                # Check a protected member before reporting a successful unlock.
                # A later corrupt page remains a per-page failure.
                with archive.open(entry) as stream:
                    stream.read(1)
                verify_password = False
        if Path(name).suffix.lower() not in COMIC_ARCHIVE_EXTENSIONS:
            result.append(entry)
            continue
        try:
            with archive._open_child(name) as child:
                members = _readable_members(child, verify_password=verify_password)
                result.extend(
                    replace(member, filename=f"{name}!/{member.filename}")
                    for member in members
                )
        except ComicArchiveEncryptedError as error:
            capture_exception(error, persist=False)
            raise
        except (ComicArchiveError, OSError, ValueError) as error:
            # An unreadable subarchive must not remove other readable volumes.
            capture_exception(error)
    return result


def inspect_comic_archive(
    path: Path,
    original_name: str | None = None,
    *,
    include_cover: bool = True,
    read_rar_metadata: bool = False,
    password: str | None = None,
    verify_password: bool = False,
) -> ComicArchiveInspection:
    fmt = path.suffix.lower().removeprefix(".")
    with (
        ZipInspectionReader(path) as source,
        ComicArchive(path, source=source, password=password) as archive,
    ):
        entries = _readable_members(archive, verify_password=verify_password)
        validation = _validate_comic_entries(entries)
        images = [
            info
            for info in entries
            if not _is_comic_info(info.filename)
            and _canonical_entry_name(info.filename) not in validation.integrity_entries
        ]
        if not images:
            raise _comic_integrity_error(
                "漫画压缩包没有可读取的完整页面", optional=False
            )
        images.sort(key=lambda item: natural_sort_key(item.filename))
        # Index declared pages without touching their payload. Resource integrity
        # and decoder failures belong to on-demand reading, preserving page numbers.
        comic_info_entry = next(
            (
                info
                for info in sorted(
                    entries,
                    key=lambda item: (
                        item.filename.count("!/"),
                        natural_sort_key(item.filename),
                    ),
                )
                if _is_comic_info(info.filename)
                and _canonical_entry_name(info.filename)
                not in validation.quarantined_entries
                and _canonical_entry_name(info.filename)
                not in validation.integrity_entries
            ),
            None,
        )
        comic_info: ComicInfoMetadata | None = None
        # Import only needs the RAR directory. An open reader can also use the
        # optional direction declaration without extracting any page images.
        if comic_info_entry is not None and (
            read_rar_metadata or not isinstance(archive._archive, rarfile.RarFile)
        ):
            try:
                comic_info = parse_comic_info(
                    archive.read(comic_info_entry).decode("utf-8", "replace")
                )
            except (ComicArchiveError, OSError, UnicodeError) as error:
                # ComicInfo is optional metadata; a bad copy must not hide
                # otherwise readable pages.
                capture_exception(error, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "infrastructure.comic_archives.inspect_comic_archive.failed",
                    error,
                )
                comic_info = None
        pages: list[ComicPageInspection] = [
            {
                "index": index + 1,
                # Nested member names also identify the entry points in the comic TOC.
                "title": info.filename
                if "!/" in info.filename
                else f"第 {index + 1} 页",
                "entryPath": info.filename,
                "mediaType": _comic_page_mime_type(info.filename)
                or "application/octet-stream",
                "size": info.file_size,
            }
            for index, info in enumerate(images)
        ]
        cover_index = (comic_info or {}).get("coverImageIndex")
        cover = (
            pages[cover_index]
            if isinstance(cover_index, int) and 0 <= cover_index < len(pages)
            else next(
                (
                    page
                    for page in pages
                    if re.search(
                        r"(cover|folder|front|封面)",
                        Path(page["entryPath"]).name,
                        re.IGNORECASE,
                    )
                ),
                pages[0],
            )
        )
        image_formats = sorted(
            {Path(page["entryPath"]).suffix.lower().lstrip(".") for page in pages}
        )
        raw_metadata: dict[str, object] = {
            "hasComicInfo": comic_info is not None,
            "pageCount": len(pages),
            "imageFormats": image_formats,
            "coverEntryPath": cover["entryPath"],
        }
        if comic_info:
            raw_metadata["comicInfo"] = comic_info.get("raw") or {}
        cover_content = None
        # RAR backends may unpack preceding solid blocks even for one member.
        if include_cover and not isinstance(archive._archive, rarfile.RarFile):
            cover_entry = next(
                info for info in images if info.filename == cover["entryPath"]
            )
            try:
                with archive.open(cover_entry) as stream:
                    cover_content = stream.read()
                    if needs_portable_image(cover["mediaType"]):
                        cover_content = portable_comic_image(cover_content)
            except (ComicArchiveError, OSError, ValueError) as error:
                capture_exception(error, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "infrastructure.comic_archives.inspect_comic_archive.failed",
                    error,
                )
        return {
            "coverContent": cover_content,
            "title": (comic_info or {}).get("title")
            or _title_from_file(Path(original_name or path.name)),
            "author": (comic_info or {}).get("writer")
            or (comic_info or {}).get("penciller")
            or "未知作者",
            "description": (comic_info or {}).get("summary"),
            "format": fmt,
            "pageCount": len(pages),
            "coverEntryPath": cover["entryPath"],
            "pages": pages,
            "comicInfo": comic_info,
            "rawMetadata": raw_metadata,
        }


def _comic_page_mime_type(filename: str) -> str | None:
    return reader_safety_comic_page_mime_type(Path(filename).suffix)


def _validate_comic_entries(
    entries: list[ComicArchiveEntry],
) -> _ComicArchiveValidation:
    """Classify entry integrity, encryption and path findings."""

    names: set[str] = set()
    integrity_entries: set[str] = set()
    encrypted_entries: set[str] = set()
    quarantined_entries: set[str] = set()
    for entry in entries:
        try:
            canonical_name = _canonical_entry_name(entry.filename)
        except UnsafeArchivePathError as _caught_error:
            # No member is extracted. Unaddressable entries are isolated.
            # diagnostics-control-flow: Unused unsafe archive members are quarantined.
            capture_exception(_caught_error)
            continue
        if canonical_name in names:
            integrity_entries.add(canonical_name)
        names.add(canonical_name)
        if entry.encrypted:
            encrypted_entries.add(canonical_name)
        if entry.unix_mode and stat.S_ISLNK(entry.unix_mode):
            quarantined_entries.add(canonical_name)
    return _ComicArchiveValidation(
        integrity_entries=frozenset(integrity_entries),
        encrypted_entries=frozenset(encrypted_entries),
        quarantined_entries=frozenset(quarantined_entries),
    )


def extract_comic_cover(
    storage_root: Path,
    source_path: Path,
    book_id: str,
    resource_id: str,
    asset_id: str,
    entry_name: str,
) -> str:
    extension = Path(entry_name).suffix.lower() or ".jpg"
    target = (
        storage_root / "books" / book_id / resource_id / asset_id / f"cover{extension}"
    )
    temporary = target.with_suffix(f"{target.suffix}.part")
    try:
        with open_comic_archive(source_path) as archive:
            info = archive.getinfo(entry_name)
            target.parent.mkdir(parents=True, exist_ok=True)
            with (
                archive.open(info, "r") as source,
                temporary.open("wb") as destination,
            ):
                shutil.copyfileobj(source, destination, length=1024 * 1024)
        temporary.replace(target)
    except Exception as _caught_error:
        capture_exception(_caught_error)
        temporary.unlink(missing_ok=True)
        raise
    return str(target)


def parse_comic_info(xml: str) -> ComicInfoMetadata:
    raw: dict[str, str] = {}
    for tag in [
        "Title",
        "Series",
        "Volume",
        "Number",
        "Summary",
        "Writer",
        "Penciller",
        "Manga",
        "ReadingDirection",
        "PageProgressionDirection",
        "Publisher",
        "Genre",
        "Tags",
    ]:
        value = _first_text(xml, tag)
        if value:
            raw[tag] = value
    resource_index = _parse_resource_index(raw.get("Volume"))
    if resource_index is None:
        resource_index = _parse_resource_index(raw.get("Number"))
    cover_match = re.search(
        r"<Page\b[^>]*(?:Type|type)=['\"](?:FrontCover|Cover)['\"][^>]*(?:Image|image)=['\"](\d+)['\"]",
        xml,
        re.IGNORECASE,
    )
    return {
        "title": raw.get("Title"),
        "series": raw.get("Series"),
        "volume": resource_index,
        "summary": raw.get("Summary"),
        "writer": raw.get("Writer"),
        "penciller": raw.get("Penciller"),
        "publisher": raw.get("Publisher"),
        "tags": _split_tags(raw.get("Tags") or raw.get("Genre")),
        "coverImageIndex": int(cover_match.group(1)) if cover_match else None,
        "raw": raw,
    }
