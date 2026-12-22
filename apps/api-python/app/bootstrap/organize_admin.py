"""Compose the manager's selection with the canonical organizer queue."""

from sqlalchemy.orm import Session

from app.core.authorization import AuthorizationContext
from app.modules.organize.application.admin_selection import AdminSelection
from app.modules.organize.infrastructure.eligibility import SqlAlchemyCandidates
from app.services.organize_scheduler import queue_selected_organize_run


def admin_selection(db: Session, scope: AuthorizationContext) -> AdminSelection:
    return AdminSelection(
        scope,
        SqlAlchemyCandidates(db),
        lambda context, ids: queue_selected_organize_run(db, context, ids),
    )
