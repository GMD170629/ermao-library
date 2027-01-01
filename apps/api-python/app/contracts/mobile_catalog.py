"""Read-only projections for replication of the authenticated mobile catalogue."""

from datetime import datetime

from pydantic import ConfigDict
from pydantic.alias_generators import to_camel

from app.contracts.http import HttpContractModel, SuccessEnvelope
from app.contracts.library_views import ExternalEntryView


class _Record(HttpContractModel):
    model_config = ConfigDict(alias_generator=to_camel)


class MobileFacet(_Record):
    id: str
    name: str
    kind: str


class MobileLibrary(_Record):
    id: str
    name: str


class MobileBook(_Record):
    key: str
    id: str
    library_id: str
    source_node_id: str
    title: str
    author: str | None
    description: str | None
    series_name: str | None
    series_index: float | None
    created_at: datetime
    updated_at: datetime
    facets: list[MobileFacet]
    cover_status: str
    cover_url: str
    metadata_pending: bool
    metadata_state: str | None
    external_entries: list[ExternalEntryView]


class MobileNode(_Record):
    book_id: str
    id: str
    parent_id: str | None
    name: str
    physical_kind: str
    title: str | None
    description: str | None
    observed_at: datetime
    size_bytes: int | None
    cover_url: str


class MobileResource(_Record):
    key: str
    id: str
    book_id: str
    source_node_id: str
    title: str
    description: str | None
    resource_index: float | None
    format: str
    reader_type: str
    kindle_send_available: bool
    publisher: str | None
    published_at: str | None
    language: str | None
    isbn: str | None
    identifier: str | None
    narrator: str | None
    abridged: bool | None
    page_count: int | None
    chapter_count: int | None
    duration_ms: int | None
    track_count: int | None
    cover_status: str
    cover_url: str
    size_bytes: int
    asset_id: str | None
    asset_count: int
    modified_ms: int | None
    external_entries: list[ExternalEntryView]


class MobileReading(_Record):
    resource_id: str
    mutation_id: str | None
    revision: int
    progress: float
    completed: bool
    last_read_at: datetime | None
    chapter: str | None


class MobileCatalogPage(_Record):
    server_identity: str
    user_id: str
    authz_version: int
    scope: str
    cursor: int
    until: int
    reset: bool
    libraries: list[MobileLibrary] | None
    books: list[MobileBook]
    nodes: list[MobileNode]
    resources: list[MobileResource]
    reading: list[MobileReading]
    removed_books: list[str]
    removed_resources: list[str]
    shelves_changed: bool


MobileCatalogResponse = SuccessEnvelope[MobileCatalogPage]


class MobileShelf(_Record):
    id: str
    name: str
    kind: str
    description: str | None
    collection_ids: list[str]
    rules_supported: bool


class MobileShelfPage(_Record):
    server_identity: str
    user_id: str
    authz_version: int
    revision: int
    shelves: list[MobileShelf] | None
    members: dict[str, list[str]]
    next_batch: int | None
    next_offset: int


MobileShelfResponse = SuccessEnvelope[MobileShelfPage]
