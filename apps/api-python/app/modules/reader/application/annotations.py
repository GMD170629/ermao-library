"""Per-note optimistic writes. Revision order belongs to the resource, not a device clock."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Protocol

from app.core.authorization import AuthorizationContext
from app.modules.reader.application.v5_locator import OpaqueLocator


@dataclass(frozen=True, slots=True)
class AnnotationContent:
    edition: str
    spine: int
    offset: int | None
    locator: OpaqueLocator
    summary_json: str


@dataclass(frozen=True, slots=True)
class AnnotationRecord:
    id: str
    revision: int
    mutation_id: str
    value: AnnotationContent | None


@dataclass(frozen=True, slots=True)
class LibraryAnnotation:
    id: str
    book_id: str
    resource_id: str
    title: str
    summary_json: str


class AnnotationRepository(Protocol):
    def annotation_changes(
        self, user_id: str, resource_id: str, after: int
    ) -> list[AnnotationRecord]: ...

    def write_annotation(
        self, user_id: str, resource_id: str, change: AnnotationRecord
    ) -> AnnotationRecord | None: ...

    def library_annotations(
        self, actor: AuthorizationContext
    ) -> list[LibraryAnnotation]: ...
