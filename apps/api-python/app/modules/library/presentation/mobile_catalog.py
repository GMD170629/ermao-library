"""Authenticated, read-only mobile library replication endpoint."""

from typing import Annotated, cast

from fastapi import APIRouter, Depends, Query, Request, Response
from sqlalchemy.orm import Session

from app.api.deps import require_user
from app.api.typed_route import TypedContractRoute
from app.bootstrap.media import build_cover_url_resolver
from app.bootstrap.reader import reader_v5_library_queries
from app.contracts.mobile_catalog import MobileCatalogResponse
from app.core.authorization import authorization_context
from app.core.config import Settings, get_settings
from app.db.session import get_db
from app.modules.library.infrastructure.mobile_catalog import MobileCatalogQuery
from app.modules.mobile.public import SqlAlchemyServerIdentityReader
from app.schemas.responses import fail

router = APIRouter(tags=["mobile"], route_class=TypedContractRoute)


@router.get("/mobile/catalog", response_model=MobileCatalogResponse)
def get_mobile_catalog(
    request: Request,
    response: Response,
    db: Annotated[Session, Depends(get_db)],
    settings: Annotated[Settings, Depends(get_settings)],
    after: int = Query(default=0, ge=0),
    until: int | None = Query(default=None, ge=0),
    scope: str | None = None,
) -> MobileCatalogResponse:
    response.headers["Cache-Control"] = "private, no-store"
    user, error = require_user(db, request, settings)
    if error or user is None:
        return cast(MobileCatalogResponse, error)
    identity = SqlAlchemyServerIdentityReader(db).read_server_identity()
    if not identity:
        return cast(MobileCatalogResponse, fail("MOBILE_COMPATIBILITY_UNAVAILABLE", status_code=503))
    query = MobileCatalogQuery(
        db=db,
        context=authorization_context(db, user),
        reader=reader_v5_library_queries(db),
        cover_url=build_cover_url_resolver(settings),
        server_identity=identity,
    )
    return MobileCatalogResponse(data=query.page(after=after, until=until, scope=scope))
