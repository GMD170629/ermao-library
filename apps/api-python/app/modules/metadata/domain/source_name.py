"""Interpret one publication name, never its parent directories."""

from __future__ import annotations

import re
from dataclasses import dataclass, replace
from typing import Literal

from app.contracts.publication_metadata import PublicationMetadata
from app.contracts.publication_titles import titles_from_local_source
from app.core.publication_date import validated_publication_date

_AUTHOR = re.compile(r"(?:作者|(?<![A-Za-z])author)\s*[:：]", re.IGNORECASE)
_BRACKETS = dict(zip("[［【(（《〈", "]］】)）》〉", strict=True))
_CLOSERS = frozenset(_BRACKETS.values())
_SEPARATORS = frozenset("-－–—_＿|｜")


@dataclass(frozen=True, slots=True)
class _NamePart:
    start: int
    text: str
    wrapped: bool = False


def _name_parts(name: str) -> list[_NamePart] | None:
    """Split only at top-level boundaries, validating every bracket group."""
    parts: list[_NamePart] = []
    start = 0
    index = 0
    while index < len(name):
        char = name[index]
        if char in _CLOSERS:
            return None
        if char in _SEPARATORS or char in _BRACKETS:
            if name[start:index].strip():
                parts.append(_NamePart(start, name[start:index]))
            if char in _BRACKETS:
                group_start = index
                stack = [(char, index)]
                index += 1
                while index < len(name) and stack:
                    current = name[index]
                    if current in _BRACKETS:
                        stack.append((current, index))
                    elif current in _CLOSERS:
                        opener, opening_index = stack.pop()
                        if (
                            _BRACKETS[opener] != current
                            or not name[opening_index + 1 : index].strip()
                        ):
                            return None
                    index += 1
                if stack:
                    return None
                parts.append(
                    _NamePart(group_start, name[group_start + 1 : index - 1], True)
                )
                start = index
                continue
            start = index + 1
        index += 1
    if name[start:].strip():
        parts.append(_NamePart(start, name[start:]))
    return parts


def _explicit_title_author(name: str, parts: list[_NamePart]) -> tuple[str, str] | None:
    for part in parts:
        marker = _AUTHOR.search(part.text)
        if marker is None:
            continue
        author = part.text[marker.end() :].strip()
        prefix = name[: part.start] + part.text[: marker.start()]
        title = prefix.strip().rstrip("".join(_SEPARATORS)).strip()
        if not title or not author:
            continue
        title_parts = _name_parts(title)
        if title_parts is None:
            continue
        if len(title_parts) == 1 and title_parts[0].wrapped:
            title = title_parts[0].text.strip()
        return title, author
    return None


_EXTENSIONS = frozenset(
    {
        "epub",
        "pdf",
        "txt",
        "fb2",
        "mobi",
        "azw",
        "azw3",
        "cbz",
        "cbr",
        "zip",
        "rar",
        "cb7",
        "7z",
        "mp3",
        "m4a",
        "m4b",
        "aac",
        "flac",
        "ogg",
        "opus",
        "wav",
        "wma",
        "aiff",
        "aif",
        "jpg",
        "jpeg",
        "png",
        "webp",
        "gif",
    }
)


_PLACEHOLDER = re.compile(r"\{(title|subtitle|publisher|year)\}")


def validate_filename_template(template: str) -> str:
    """Placeholders are delimited by literal text, never user regex syntax."""
    pieces = _PLACEHOLDER.split(template)
    literals, names = pieces[::2], pieces[1::2]
    if (
        not names
        or len(names) != len(set(names))
        or any("{" in text or "}" in text for text in literals)
        or any(not text for text in literals[1:-1])
    ):
        raise ValueError("INVALID_FILENAME_TEMPLATE")
    return template


def match_filename_template(
    name: str, template: str, *, is_directory: bool = False
) -> PublicationMetadata | None:
    """Match the entire stem. Internal separators split at the first occurrence."""
    stem = _source_title(name, is_directory=is_directory)
    parts = _PLACEHOLDER.split(validate_filename_template(template))
    if not stem.startswith(parts[0]) or not stem.endswith(parts[-1]):
        return None
    start = len(parts[0])
    values: dict[str, str] = {}
    for index in range(1, len(parts), 2):
        delimiter = parts[index + 1]
        end = (
            len(stem) - len(delimiter)
            if index + 2 == len(parts)
            else stem.find(delimiter, start)
        )
        if end <= start:
            return None
        value = stem[start:end].strip()
        if not value:
            return None
        values[parts[index]] = value
        start = end + len(delimiter)
    year = values.get("year")
    if year and (len(year) != 4 or not validated_publication_date(year)):
        return None
    return PublicationMetadata(
        title=values.get("title"),
        volume_title=values.get("title"),
        subtitle=values.get("subtitle"),
        publisher=values.get("publisher"),
        published_at=year,
    )


def metadata_from_source_name(
    name: str,
    *,
    is_directory: bool,
    target: Literal["book", "resource"] = "book",
    template: str | None = None,
) -> PublicationMetadata:
    """Interpret the anchor name only. Naming never determines Book placement."""
    raw = _source_title(name, is_directory=is_directory)
    if template:
        matched = match_filename_template(name, template, is_directory=is_directory)
        if matched:
            return replace(
                matched,
                title=matched.title or raw,
                volume_title=matched.volume_title or raw,
            )
        return PublicationMetadata(title=raw, volume_title=raw)
    parts = _name_parts(raw)
    explicit = _explicit_title_author(raw, parts) if parts else None
    title, author = explicit or (
        parts[0].text.strip() if parts else raw,
        parts[1].text.strip() if parts and len(parts) > 1 else None,
    )
    if parts is None:
        return PublicationMetadata(
            title=raw, volume_title=raw if target == "resource" else None
        )
    titles = titles_from_local_source(title)
    volume_title = titles.volume_title
    if target == "resource":
        # A volume keeps its literal name unless it explicitly names an author.
        volume_title, author = explicit or (raw, None)
    return PublicationMetadata(
        title=titles.work_title,
        volume_title=volume_title,
        volume_index=titles.volume_index,
        authors=(author,) if author else (),
    )


def _source_title(name: str, *, is_directory: bool) -> str:
    title = name.strip()
    if not is_directory and title.rpartition(".")[2].lower() in _EXTENSIONS:
        title = title.rpartition(".")[0].strip()
    return title
