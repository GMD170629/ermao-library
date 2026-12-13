"""Acquisition catalogs. Protocol adapters own wire formats and pagination."""

from datetime import datetime
from typing import Annotated, Literal, Protocol

from pydantic import AnyHttpUrl, BaseModel, ConfigDict, Field

from app.modules.download.public import (
    DownloadDescriptor,
    TransferRepository,
    TransferTarget,
)


class Value(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class Opds(Value):
    protocol: Literal["opds"]
    url: AnyHttpUrl
    category: str | None = None


class Feed(Value):
    protocol: Literal["rss"]
    url: AnyHttpUrl
    enclosure_type: str | None = None


class JsonApi(Value):
    protocol: Literal["http_json_api"]
    url: AnyHttpUrl
    method: str
    parameters: dict[str, str] = Field(default_factory=dict)
    items_path: str
    id_path: str
    title_path: str
    download_path: str
    next_path: str | None = None


class WebDav(Value):
    protocol: Literal["webdav"]
    url: AnyHttpUrl
    directory: str = ""


class SourceConfig(Value):
    id: str
    name: str
    enabled: bool = True
    credentials_key: str | None = None
    settings: Annotated[Opds | Feed | JsonApi | WebDav, Field(discriminator="protocol")]


class SourceCapabilities(Value):
    protocol: Literal["opds", "rss", "http_json_api", "webdav"]
    available: bool = False
    browse: bool = False
    search: bool = False
    incremental: bool = False
    download: bool = False


class SourceCursor(Value):
    page: str | None = None
    checkpoint: str | None = None


class Acquisition(Value):
    url: AnyHttpUrl
    media_type: str | None = None
    filename: str | None = None


class SourceResource(Value):
    external_id: str = Field(min_length=1)
    title: str
    version: str | None = None
    updated_at: datetime | None = None
    relative_path: str | None = None
    categories: tuple[str, ...] = ()
    links: tuple[Acquisition, ...] = ()


class SourcePage(Value):
    resources: tuple[SourceResource, ...]
    cursor: SourceCursor | None = None


class SourceProvider(Protocol):
    capabilities: SourceCapabilities

    def browse(
        self, config: SourceConfig, cursor: SourceCursor | None
    ) -> SourcePage: ...
    def search(
        self, config: SourceConfig, query: str, cursor: SourceCursor | None
    ) -> SourcePage: ...
    def changes(
        self, config: SourceConfig, cursor: SourceCursor | None
    ) -> SourcePage: ...
    def resolve(
        self, config: SourceConfig, resource: SourceResource
    ) -> Acquisition: ...


class SourceRepository(Protocol):
    def save(self, config: SourceConfig) -> None: ...
    def load(self, source_id: str) -> SourceConfig: ...
    def observe(self, config: SourceConfig, resource: SourceResource) -> str: ...


def acquire(
    repo: SourceRepository,
    transfers: TransferRepository,
    provider: SourceProvider,
    actor_id: str,
    source_id: str,
    item: SourceResource,
    target: TransferTarget,
    request_id: str,
) -> str:
    config = repo.load(source_id)
    if (
        not config.enabled
        or config.settings.protocol != provider.capabilities.protocol
        or not provider.capabilities.available
        or not provider.capabilities.download
    ):
        raise ValueError("SOURCE_UNAVAILABLE")
    link = provider.resolve(config, item)
    record_id = repo.observe(config, item)
    return transfers.enqueue(
        actor_id,
        target,
        DownloadDescriptor(str(link.url), link.filename, source_id, record_id),
        request_id,
    )
