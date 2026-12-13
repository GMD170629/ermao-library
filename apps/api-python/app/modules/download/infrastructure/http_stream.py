"""Cancellable, validator-bound HTTP file acquisition."""

from __future__ import annotations

import asyncio
import os
import re
from collections.abc import Callable
from pathlib import Path
from time import monotonic
from urllib.parse import urlparse

import httpx

from app.bootstrap.outbound_http import httpx_proxy
from app.modules.download.infrastructure.transfers import Interrupted
from app.modules.system.public import NetworkProxy


class RoutedTransport(httpx.AsyncBaseTransport):
    def __init__(self, snapshot: NetworkProxy):
        self.direct = httpx.AsyncHTTPTransport(trust_env=False)
        proxy = httpx_proxy(snapshot)
        self.proxied = (
            httpx.AsyncHTTPTransport(proxy=proxy, trust_env=False) if proxy else None
        )
        self.rules = snapshot.rules_for

    async def handle_async_request(self, request: httpx.Request) -> httpx.Response:
        route = (
            self.proxied
            if self.proxied and self.rules(request.url.host)
            else self.direct
        )
        return await route.handle_async_request(request)

    async def aclose(self) -> None:
        await self.direct.aclose()
        if self.proxied:
            await self.proxied.aclose()


class Receiver:
    def __init__(
        self,
        snapshot: NetworkProxy,
        path: Path,
        validator: str | None,
        opened: Callable[[httpx.Response, str | None, int | None], None],
        checkpoint: Callable[[int], None],
        running: Callable[[], bool],
    ):
        self.path = path
        self.snapshot = snapshot
        self.validator = validator
        self.opened = opened
        self.checkpoint = checkpoint
        self.running = running

    async def receive(self, url: str) -> int:
        if urlparse(url).scheme not in ("http", "https"):
            raise ValueError("INVALID_DOWNLOAD_URL")
        async with httpx.AsyncClient(
            transport=RoutedTransport(self.snapshot),
            follow_redirects=True,
            timeout=30,
            trust_env=False,
        ) as client:
            job = asyncio.create_task(self._copy(client, url))
            try:
                while not job.done():
                    await asyncio.wait({job}, timeout=0.25)
                    if not job.done() and not self.running():
                        raise Interrupted()
                return job.result()
            finally:
                if not job.done():
                    job.cancel()
                    await asyncio.gather(job, return_exceptions=True)

    async def _copy(self, client: httpx.AsyncClient, url: str) -> int:
        offset = (
            self.path.stat().st_size if self.validator and self.path.is_file() else 0
        )
        while True:
            headers = {"Accept-Encoding": "identity"}
            if offset and self.validator:
                headers.update(
                    {"Range": f"bytes={offset}-", "If-Range": self.validator}
                )
            async with client.stream("GET", url, headers=headers) as response:
                if response.status_code == 416 and offset:
                    offset = 0
                    continue
                response.raise_for_status()
                tag = response.headers.get("etag")
                validator = (
                    tag
                    if tag and not tag.startswith("W/")
                    else response.headers.get("last-modified")
                )
                encoded = (
                    response.headers.get("content-encoding", "identity") != "identity"
                )
                if encoded and offset and response.status_code == 206:
                    offset = 0
                    continue
                if encoded:
                    validator = None
                length = None if encoded else response.headers.get("content-length")
                total = int(length) if length is not None else None
                if response.status_code == 206:
                    match = re.fullmatch(
                        r"bytes (\d+)-(\d+)/(\d+)",
                        response.headers.get("content-range", ""),
                    )
                    if (
                        not offset
                        or not match
                        or int(match[1]) != offset
                        or int(match[2]) + 1 != int(match[3])
                    ):
                        raise ValueError("INVALID_CONTENT_RANGE")
                    if validator != self.validator:
                        offset = 0
                        continue
                    total = int(match[3])
                else:
                    offset = 0
                with self.path.open("ab" if offset else "wb") as handle:
                    self.opened(response, validator, total)
                    count = offset
                    previous = 0.0
                    async for chunk in response.aiter_bytes():
                        handle.write(chunk)
                        handle.flush()
                        count += len(chunk)
                        if monotonic() - previous >= 0.25:
                            self.checkpoint(count)
                            previous = monotonic()
                    handle.flush()
                    os.fsync(handle.fileno())
                if not count or (total is not None and count != total):
                    raise ValueError("INCOMPLETE_DOWNLOAD")
                self.checkpoint(count)
                return count
