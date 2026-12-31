"""Recognize presentation metadata for a SourceNode-backed Book version."""

from __future__ import annotations

from collections.abc import Callable, Mapping
from dataclasses import dataclass
from typing import Literal, Protocol

from app.contracts.metadata_identity import ExternalEntry, MetadataIdentity


class MetadataProviderSearchError(Exception):
    """A configured metadata provider could not complete a search."""


@dataclass(frozen=True, slots=True)
class SourceNodeMetadataCandidate:
    id: str
    source: str
    title: str | None
    author: str | None
    description: str | None
    tags: tuple[str, ...]
    series_name: str | None
    series_index: float | None
    publisher: str | None
    published_at: str | None
    language: str | None
    isbn: str | None
    identifier: str | None
    narrator: str | None
    abridged: bool | None
    resource_index: float | None
    cover_url: str | None
    confidence: float
    generated_fields: tuple[str, ...] = ()
    generation_source: str | None = None
    generation_needs_review: bool = False
    generation_reason: str | None = None
    generation_revision: str | None = None
    source_issues: tuple[str, ...] = ()
    external_entries: tuple[ExternalEntry, ...] = ()


@dataclass(frozen=True, slots=True)
class SourceNodeMetadataRecognitionResult:
    source_node_id: str
    provider_id: str
    query: str
    message: str | None
    candidates: tuple[SourceNodeMetadataCandidate, ...]
    identity: MetadataIdentity | None = None
    selected_id: str | None = None
    prefer_local_metadata: bool = True
    selected_metadata: SourceNodeMetadataCandidate | None = None


class SourceNodeMetadataRecognitionPort(Protocol):
    def search(
        self,
        *,
        book_id: str,
        source_node_id: str,
        provider_id: str,
        query: str | None,
        scope: Literal["book", "resource"] | None = None,
        resource_id: str | None = None,
        manual_query: bool = False,
        selected_candidate: Mapping[str, object] | None = None,
        is_active: Callable[[], bool] | None = None,
    ) -> SourceNodeMetadataRecognitionResult | None: ...


class RecognizeSourceNodeMetadata:
    def __init__(self, port: SourceNodeMetadataRecognitionPort) -> None:
        self._port = port

    def execute(
        self,
        *,
        book_id: str,
        source_node_id: str,
        provider_id: str,
        query: str | None,
        scope: Literal["book", "resource"] | None = None,
        resource_id: str | None = None,
        manual_query: bool = False,
        selected_candidate: Mapping[str, object] | None = None,
        is_active: Callable[[], bool] | None = None,
    ) -> SourceNodeMetadataRecognitionResult | None:
        normalized_provider = provider_id.strip()
        if not normalized_provider:
            raise ValueError("provider_id must not be empty")
        return self._port.search(
            book_id=book_id,
            source_node_id=source_node_id,
            provider_id=normalized_provider,
            query=(query or "").strip() or None,
            scope=scope,
            resource_id=resource_id,
            manual_query=manual_query,
            selected_candidate=selected_candidate,
            **({"is_active": is_active} if is_active else {}),
        )


__all__ = [
    "MetadataProviderSearchError",
    "RecognizeSourceNodeMetadata",
    "SourceNodeMetadataCandidate",
    "SourceNodeMetadataRecognitionPort",
    "SourceNodeMetadataRecognitionResult",
]
