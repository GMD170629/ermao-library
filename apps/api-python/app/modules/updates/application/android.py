"""Authenticated, read-only delivery of published Android client packages."""

from collections.abc import Iterator
from hashlib import sha256
from typing import Literal, Protocol

from pydantic import Field

from .models import MAX_PACKAGE, UpdateError, UpdateModel, version_parts

AndroidPart = Literal["base", "ocr", "translate"]


class AndroidArtifact(UpdateModel):
    size: int = Field(strict=True, gt=0, le=MAX_PACKAGE)
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")


class AndroidRelease(UpdateModel):
    version: str
    code: int = Field(strict=True, gt=0, le=2_100_000_000)
    base: AndroidArtifact
    ocr: AndroidArtifact
    translate: AndroidArtifact

    def artifact(self, part: AndroidPart) -> AndroidArtifact:
        return {"base": self.base, "ocr": self.ocr, "translate": self.translate}[part]

    def filename(self, part: AndroidPart) -> str:
        suffix = "" if part == "base" else f"-{part}-{self.code}"
        return f"ermao-library-v{self.version}-android{suffix}.apk"


class AndroidSource(Protocol):
    def android_release(self, version: str) -> AndroidRelease | None: ...

    def android_chunks(
        self, release: AndroidRelease, part: AndroidPart
    ) -> Iterator[bytes]: ...


class AndroidUpdates:
    def __init__(self, source: AndroidSource) -> None:
        self.source = source

    def release(self, actor_id: str, version: str) -> AndroidRelease:
        if not actor_id:
            raise UpdateError("UNAUTHORIZED")
        if version != "latest":
            version_parts(version)
        release = self.source.android_release(version)
        if release is None:
            raise UpdateError("ANDROID_RELEASE_UNAVAILABLE")
        return release

    def download(
        self, actor_id: str, version: str, part: AndroidPart
    ) -> tuple[int, Iterator[bytes]]:
        if version == "latest":
            raise UpdateError("ANDROID_RELEASE_UNAVAILABLE")
        release = self.release(actor_id, version)
        return release.artifact(part).size, self._verified(release, part)

    def _verified(self, release: AndroidRelease, part: AndroidPart) -> Iterator[bytes]:
        artifact = release.artifact(part)
        digest = sha256()
        total = 0
        # Hold the last chunk until both length and digest match. A transfer
        # failure must never look like a complete HTTP 200 with Content-Length.
        last = b""
        for chunk in self.source.android_chunks(release, part):
            total += len(chunk)
            if total > artifact.size:
                raise UpdateError("SIZE_LIMIT")
            digest.update(chunk)
            if total < artifact.size:
                yield chunk
            else:
                last = chunk
        if total != artifact.size or digest.hexdigest() != artifact.sha256:
            raise UpdateError("CHECKSUM_MISMATCH")
        yield last
