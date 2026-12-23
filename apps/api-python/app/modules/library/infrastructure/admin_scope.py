"""Shared library and catalog scope for manager queries."""

from collections.abc import Callable
from functools import wraps
from typing import Concatenate, ParamSpec, TypeVar

from sqlalchemy import ColumnElement, Select, and_, select
from sqlalchemy.orm import Session
from sqlalchemy.sql.selectable import ScalarSelect

from app.core.authorization import (
    AuthorizationContext,
    resource_readiness_predicate,
    visible_library_ids_statement,
)
from app.models import Library
from app.models import LibraryBook as Book
from app.models import LibraryReadableResource as Resource
from app.models import LibraryReadableResourceMetadata as Details
from app.modules.library.infrastructure.concurrent_reads import shared_library_read


class AdminLibraryScope:
    def __init__(self, db: Session, context: AuthorizationContext) -> None:
        self.db = db
        self.context = context

    def _libraries(self, library_id: str | None = None) -> Select[tuple[str]]:
        scope = visible_library_ids_statement(self.context)
        return scope.where(Library.id == library_id) if library_id else scope

    def _books(self, library_id: str | None) -> ColumnElement[bool]:
        return and_(
            Book.visibility_state == "VISIBLE",
            Book.library_id.in_(self._libraries(library_id)),
        )

    def _readable_resources(self, library_id: str | None) -> ColumnElement[bool]:
        # The scoped parent already enforces visibility, including trash and
        # suspended libraries. Do not probe that same parent again per resource.
        return and_(
            self._books(library_id),
            Resource.book_id == Book.id,
            Resource.library_id == Book.library_id,
            resource_readiness_predicate(),
        )

    def _metadata_book_id(self, library_id: str | None) -> ScalarSelect[str]:
        """Resolve a matching metadata row only when its resource is readable."""
        return (
            select(Resource.book_id)
            .join(Book, Book.id == Resource.book_id)
            .where(
                Resource.id == Details.resource_id,
                self._readable_resources(library_id),
            )
            .scalar_subquery()
        )


_Scope = TypeVar("_Scope", bound=AdminLibraryScope)
_Params = ParamSpec("_Params")
_Result = TypeVar("_Result")


def shared_report(
    read: Callable[Concatenate[_Scope, _Params], _Result],
) -> Callable[Concatenate[_Scope, _Params], _Result]:
    """Only use on immutable, fully scoped reports with hashable filters."""

    @wraps(read)
    def run(self: _Scope, /, *args: _Params.args, **kwargs: _Params.kwargs) -> _Result:
        key = (read, args, tuple(sorted(kwargs.items())))
        return shared_library_read(
            self.db, self.context, key, lambda: read(self, *args, **kwargs)
        )

    return run
