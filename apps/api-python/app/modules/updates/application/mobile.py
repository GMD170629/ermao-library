"""Plan a byte-exact mobile update using only officially published artifacts."""

from collections.abc import Iterator
from dataclasses import dataclass
from hashlib import sha256
from typing import Literal, Protocol

from .android import AndroidArtifact, verified_chunks
from .models import UpdateError, UpdateModel, version_parts

MobilePart = Literal["base", "ocr", "translate", "ipa"]


class IosRelease(UpdateModel):
    version: str
    ipa: AndroidArtifact


@dataclass(frozen=True)
class PackageFile:
    version: str
    part: MobilePart
    artifact: AndroidArtifact
    map_digest: str | None


@dataclass(frozen=True)
class Block:
    offset: int
    size: int
    digest: str


class MobileSource(Protocol):
    def mobile_files(
        self, version: str, part: MobilePart, source: str
    ) -> tuple[PackageFile, PackageFile | None]: ...

    def mobile_blocks(self, package: PackageFile) -> tuple[Block, ...]: ...

    def mobile_chunks(
        self, package: PackageFile, blocks: list[Block]
    ) -> Iterator[bytes]: ...


class Piece(UpdateModel):
    # -1 consumes bytes from the payload, other offsets refer to the local file.
    offset: int
    size: int


class MobilePlan(UpdateModel):
    id: str
    sha256: str
    size: int
    pieces: list[Piece]

    @property
    def download_size(self) -> int:
        return sum(p.size for p in self.pieces if p.offset < 0)


@dataclass(frozen=True)
class MobileDelivery:
    plan: MobilePlan
    package: PackageFile
    missing: list[Block]

    def payload(self, source: MobileSource, start: int) -> Iterator[bytes]:
        if not 0 <= start < self.plan.download_size:
            raise UpdateError("INVALID_RANGE")
        if not self.missing:
            # Legacy feed without maps. Still verify the entire artifact on resume.
            chunks = source.mobile_chunks(self.package, [])
            for chunk in verified_chunks(self.package.artifact, chunks):
                if start < len(chunk):
                    yield chunk[start:]
                start = max(0, start - len(chunk))
            return

        index = 0
        while start >= self.missing[index].size:
            start -= self.missing[index].size
            index += 1
        # A range may start inside a block. Verify that entire block first.
        remaining = self.missing[index:]
        for block, data in zip(
            remaining, source.mobile_chunks(self.package, remaining), strict=True
        ):
            if len(data) != block.size or sha256(data).hexdigest() != block.digest:
                raise UpdateError("CHECKSUM_MISMATCH")
            yield data[start:]
            start = 0


class MobileUpdates:
    def __init__(self, source: MobileSource) -> None:
        self.source = source

    def latest_ios(self, actor_id: str) -> IosRelease:
        if not actor_id:
            raise UpdateError("UNAUTHORIZED")
        target, _ = self.source.mobile_files("latest", "ipa", "full")
        return IosRelease(version=target.version, ipa=target.artifact)

    def prepare(
        self, actor_id: str, version: str, part: MobilePart, source: str
    ) -> MobileDelivery:
        if not actor_id:
            raise UpdateError("UNAUTHORIZED")
        version_parts(version)
        target, old = self.source.mobile_files(version, part, source)
        pieces: list[Piece] = []
        missing: list[Block] = []
        if target.map_digest:
            local = {
                (b.digest, b.size): b.offset
                for b in (
                    self.source.mobile_blocks(old) if old and old.map_digest else ()
                )
            }
            for block in self.source.mobile_blocks(target):
                offset = local.get((block.digest, block.size), -1)
                if offset < 0:
                    missing.append(block)
                last = pieces[-1] if pieces else None
                if last and offset == (
                    -1 if last.offset < 0 else last.offset + last.size
                ):
                    pieces[-1] = Piece(offset=last.offset, size=last.size + block.size)
                else:
                    pieces.append(Piece(offset=offset, size=block.size))
        else:
            pieces.append(Piece(offset=-1, size=target.artifact.size))

        identity = f"{version}/{part}/{source}/{target.artifact.sha256}"
        digest = sha256(identity.encode())
        for piece in pieces:
            digest.update(f"/{piece.offset}:{piece.size}".encode())
        plan = MobilePlan(
            id=digest.hexdigest(),
            sha256=target.artifact.sha256,
            size=target.artifact.size,
            pieces=pieces,
        )
        return MobileDelivery(plan, target, missing)
