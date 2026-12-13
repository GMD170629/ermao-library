from fastapi import APIRouter, Depends, Request
from sqlalchemy.orm import Session

from app.api.deps import require_user
from app.api.typed_route import TypedContractRoute
from app.bootstrap.sources import Catalog
from app.contracts.http import HttpContractModel, SuccessEnvelope
from app.core.config import Settings, get_settings
from app.db.session import get_db
from app.modules.sources.application.catalog import SourceCapabilities

router = APIRouter(tags=["sources"], route_class=TypedContractRoute)


class SourceSummary(HttpContractModel):
    id: str
    name: str
    protocol: str
    enabled: bool


@router.get("/sources", response_model=SuccessEnvelope[list[SourceSummary]])
def sources(
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _, error = require_user(db, request, settings)
    if error:
        return error
    return SuccessEnvelope(
        data=[SourceSummary.model_validate(row) for row in Catalog(db).summaries()]
    )


@router.get(
    "/sources/capabilities", response_model=SuccessEnvelope[list[SourceCapabilities]]
)
def capabilities(
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
):
    _, error = require_user(db, request, settings)
    if error:
        return error
    return SuccessEnvelope(
        data=[
            SourceCapabilities(protocol=p)
            for p in ("opds", "rss", "http_json_api", "webdav")
        ]
    )
