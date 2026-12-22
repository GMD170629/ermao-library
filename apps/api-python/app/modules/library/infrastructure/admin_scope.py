"""Shared library and catalog scope for manager queries."""

from sqlalchemy import ColumnElement, Select, and_
from sqlalchemy.orm import Session

from app.core.authorization import AuthorizationContext, visible_library_ids_statement
from app.models import Library
from app.models import LibraryBook as Book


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
