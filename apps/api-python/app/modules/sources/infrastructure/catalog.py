import json
from typing import cast

from sqlalchemy import Table, select
from sqlalchemy.dialects.sqlite import insert
from sqlalchemy.orm import Session

from app.models.common import db_timestamp
from app.models.import_pipeline import Source
from app.models.import_pipeline import SourceSearchRecord as Record
from app.modules.sources.application.catalog import SourceConfig, SourceResource

KIND = "acquisition"


class Catalog:
    def __init__(self, db: Session):
        self.db = db

    def save(self, config: SourceConfig) -> None:
        values = {
            "name": config.name,
            "providerType": config.settings.protocol,
            "config": config.settings.model_dump_json(),
            "enabled": config.enabled,
            "credentialsKey": config.credentials_key,
            "updatedAt": db_timestamp(),
        }
        stmt = insert(cast(Table, Source.__table__)).values(
            id=config.id, kind=KIND, **values
        )
        with self.db.begin():
            if (
                self.db.scalar(
                    stmt.on_conflict_do_update(
                        index_elements=[Source.id],
                        set_=values,
                        where=Source.kind == KIND,
                    ).returning(Source.id)
                )
                is None
            ):
                raise ValueError("SOURCE_KIND_CONFLICT")

    def load(self, source_id: str) -> SourceConfig:
        with self.db.begin():
            row = self.db.execute(
                select(
                    Source.id,
                    Source.name,
                    Source.enabled,
                    Source.credentials_key,
                    Source.config,
                ).where(Source.kind == KIND, Source.id == source_id)
            ).one()
            return SourceConfig(
                id=row.id,
                name=row.name,
                enabled=row.enabled,
                credentials_key=row.credentials_key,
                settings=json.loads(row.config),
            )

    def observe(self, config: SourceConfig, resource: SourceResource) -> str:
        protocol = config.settings.protocol
        values = {
            "title": resource.title,
            "remoteVersion": resource.version,
            "remoteUpdatedAt": resource.updated_at,
            "lastSeenAt": db_timestamp(),
            "downloadMeta": resource.model_dump_json(
                include={"links", "relative_path"}
            ),
            "downloadAvailable": bool(resource.links),
            "updatedAt": db_timestamp(),
        }
        stmt = insert(cast(Table, Record.__table__)).values(
            sourceId=config.id,
            externalId=resource.external_id,
            providerType=protocol,
            **values,
        )
        with self.db.begin():
            return self.db.execute(
                stmt.on_conflict_do_update(
                    index_elements=[Record.source_id, Record.external_id], set_=values
                ).returning(Record.id)
            ).scalar_one()

    def summaries(self):
        return (
            self.db.execute(
                select(
                    Source.id,
                    Source.name,
                    Source.provider_type.label("protocol"),
                    Source.enabled,
                )
                .where(Source.kind == KIND)
                .order_by(Source.priority, Source.name)
            )
            .mappings()
            .all()
        )
