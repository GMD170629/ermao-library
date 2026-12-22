"""Authenticated, shared contracts for /admin library queries."""

from typing import Annotated

from fastapi import Depends, Query, Request
from fastapi.responses import Response
from pydantic import ConfigDict
from pydantic.alias_generators import to_camel
from sqlalchemy.orm import Session

from app.api.deps import require_system_manager
from app.contracts.http import HttpContractModel
from app.contracts.http_errors import (
    BasicForbiddenError,
    BasicUnauthorizedError,
    ErrorResponses,
)
from app.core.authorization import AuthorizationContext, authorization_context
from app.core.config import Settings, get_settings
from app.db.session import get_db


class AdminProjection(HttpContractModel):
    model_config = ConfigDict(from_attributes=True, alias_generator=to_camel)


def management_access(
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> AuthorizationContext | Response:
    user, error = require_system_manager(db, request, settings)
    if error is not None:
        return error
    assert user is not None
    return authorization_context(db, user)


AdminAccess = Annotated[AuthorizationContext | Response, Depends(management_access)]
LibraryId = Annotated[
    str | None, Query(alias="libraryId", min_length=1, max_length=191)
]
Page = Annotated[int, Query(ge=1, le=1_000_000)]
PageSize = Annotated[int, Query(alias="pageSize", ge=1, le=50)]
AccessErrors = ErrorResponses(BasicUnauthorizedError, BasicForbiddenError)
