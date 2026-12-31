"""Translate immutable release-feed block maps to bounded reads of release assets."""

import json
import re
from collections.abc import Iterator, Sequence
from hashlib import sha256

from ..application.android import AndroidArtifact, AndroidRelease
from ..application.mobile import Block, MobilePart, PackageFile
from ..application.models import MAX_PACKAGE, ReleaseSummary, UpdateError

# The publisher cuts at 16–256 KiB, except for the final block.
MIN_BLOCK = 16 * 1024
MAX_BLOCK = 256 * 1024
MAX_MAP = (MAX_PACKAGE // MIN_BLOCK + 1) * 80


def published_files(
    entries: Iterator[tuple[ReleaseSummary, dict]],
    version: str,
    part: MobilePart,
    source: str,
) -> tuple[PackageFile, PackageFile | None]:
    target = old = None
    for summary, entry in entries:
        if part == "ipa":
            if "ios" not in entry:
                continue
            artifact = AndroidArtifact.model_validate(entry["ios"])
            filename = f"ermao-library-{summary.tag}-ios-unsigned.ipa"
        else:
            if "android" not in entry:
                continue
            release = AndroidRelease(version=summary.version, **entry["android"])
            artifact = release.artifact(part)
            filename = release.filename(part)
        maps = entry.get("mobileMaps", {})
        if not isinstance(maps, dict):
            raise TypeError("block map reference")
        digest = maps.get(part)
        if part in maps and (
            not isinstance(digest, str) or not re.fullmatch("[0-9a-f]{64}", digest)
        ):
            raise ValueError("block map digest")
        package = PackageFile(summary.version, filename, artifact, digest)
        if version in ("latest", summary.version) and target is None:
            target = package
        if source == artifact.sha256:
            old = package
        if target and (source == "full" or not target.map_digest or old):
            break
    if not target:
        raise UpdateError("MOBILE_RELEASE_UNAVAILABLE")
    return target, old


def parse_blocks(package: PackageFile, raw: bytes) -> tuple[Block, ...]:
    if sha256(raw).hexdigest() != package.map_digest:
        raise UpdateError("CHECKSUM_MISMATCH")
    rows = json.loads(raw)
    if not isinstance(rows, list):
        raise TypeError("invalid block map")
    blocks: list[Block] = []
    offset = 0
    for row in rows:
        if not isinstance(row, list) or len(row) != 2:
            raise ValueError("invalid block")
        size, digest = row
        if (
            type(size) is not int
            or not 0 < size <= MAX_BLOCK
            or (size < MIN_BLOCK and offset + size != package.artifact.size)
            or not isinstance(digest, str)
            or not re.fullmatch("[a-f0-9]{64}", digest)
        ):
            raise ValueError("invalid block fields")
        blocks.append(Block(offset, size, digest))
        offset += size
    if offset != package.artifact.size:
        raise ValueError("invalid block total")
    return tuple(blocks)


def read_windows(blocks: Sequence[Block]) -> Iterator[tuple[int, int]]:
    # Coalesce nearby upstream requests to avoid a round trip for every tiny gap.
    # The phone still receives only the missing blocks. Ends are exclusive.
    start = end = blocks[0].offset
    for block in blocks:
        if block.offset - end > 1024 * 1024:
            yield start, end
            start = block.offset
        end = block.offset + block.size
    yield start, end


def select_blocks(
    blocks: list[Block], chunks: Iterator[tuple[int, bytes]]
) -> Iterator[bytes]:
    index = 0
    buffered = bytearray()
    for position, chunk in chunks:
        while index < len(blocks):
            block = blocks[index]
            start = block.offset + len(buffered) - position
            if start >= len(chunk):
                break
            if start < 0:
                raise UpdateError("DOWNLOAD_INTERRUPTED")
            buffered.extend(chunk[start : start + block.size - len(buffered)])
            if len(buffered) != block.size:
                break
            yield bytes(buffered)
            buffered.clear()
            index += 1
        if index == len(blocks):
            return
    raise UpdateError("DOWNLOAD_INTERRUPTED")
