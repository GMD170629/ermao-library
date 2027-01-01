"""Coalescing change index for the authorized mobile catalogue."""

from uuid import uuid4

import sqlalchemy as sa
from alembic import op

revision = "0071_mobile_catalog"
down_revision = "0070_external_entries"
branch_labels = depends_on = None


def _record(query: str) -> str:
    # SQLite assigns the proposed AUTOINCREMENT rowid before resolving a
    # conflict. Move the existing key to the tail without retaining its history.
    return (
        'INSERT INTO "MobileCatalogChange" ("kind","entityId","libraryId","audience") '
        + query
        + " ON CONFLICT(kind,entityId,libraryId,audience) "
        "DO UPDATE SET sequence=excluded.sequence;"
    )


def _triggers():
    book = """SELECT 'book',id,libraryId,'' FROM LibraryBook WHERE id={row}.bookId"""
    resource = """SELECT 'resource',id,libraryId,'' FROM LibraryReadableResource WHERE id={row}.resourceId"""
    reading = """SELECT 'reading',id,libraryId,{row}.userId FROM LibraryReadableResource WHERE id={row}.resourceId"""
    events = {
        "LibraryBook": "SELECT 'book',{row}.id,{row}.libraryId,'' WHERE 1",
        "LibraryBookMetadata": book,
        "LibraryBookFacet": book,
        "LibraryReadableResource": "SELECT 'resource',{row}.id,{row}.libraryId,'' WHERE 1",
        "LibraryReadableResourceMetadata": resource,
        "LibraryResourceAsset": resource,
        "ReaderResourceProgressV5": reading,
        "ReaderResourceReadingStatusV5": reading,
        "Shelf": "SELECT 'shelves','','',ifnull({row}.ownerUserId,'') WHERE 1",
        "ShelfBook": "SELECT 'shelves','','',ifnull(ownerUserId,'') FROM Shelf WHERE id={row}.shelfId",
    }
    for table, sql in events.items():
        for action in ("INSERT", "UPDATE", "DELETE"):
            row = "OLD" if action == "DELETE" else "NEW"
            body = _record(sql.format(row=row))
            if action == "UPDATE" and table in ("LibraryBook", "LibraryReadableResource"):
                body += _record(
                    sql.format(row="OLD") + " AND (OLD.libraryId<>NEW.libraryId OR OLD.id<>NEW.id)"
                )
            yield table, action, "", body

    # A hidden book removes its resources from the client. When it comes back
    # its unchanged resources must be sent again as well.
    yield "LibraryBook", "UPDATE OF visibilityState", "OLD.visibilityState<>NEW.visibilityState", _record(
        "SELECT 'resource',id,libraryId,'' FROM LibraryReadableResource WHERE bookId=NEW.id"
    )
    yield "LibraryFacet", "UPDATE OF name,kind", "OLD.name<>NEW.name OR OLD.kind<>NEW.kind", _record(
        "SELECT 'book',b.id,b.libraryId,'' FROM LibraryBookFacet f "
        "JOIN LibraryBook b ON b.id=f.bookId WHERE f.facetId=NEW.id"
    )
    yield "LibrarySourceNode", "UPDATE OF observedSizeBytes,observedMtimeNs,physicalKind", (
        "OLD.observedSizeBytes IS NOT NEW.observedSizeBytes OR "
        "OLD.observedMtimeNs IS NOT NEW.observedMtimeNs OR OLD.physicalKind<>NEW.physicalKind"
    ), _record(
        "SELECT 'resource',resourceId,libraryId,'' FROM LibraryResourceAsset WHERE sourceNodeId=NEW.id"
    )


def upgrade() -> None:
    changes = op.create_table(
        "MobileCatalogChange",
        sa.Column("sequence", sa.Integer(), primary_key=True),
        sa.Column("kind", sa.String(16), nullable=False),
        sa.Column("entityId", sa.String(191), nullable=False),
        sa.Column("libraryId", sa.String(191), nullable=False),
        sa.Column("audience", sa.String(191), nullable=False),
        sa.UniqueConstraint("kind", "entityId", "libraryId", "audience", name="uq_mobile_catalog_key"),
        sqlite_autoincrement=True,
    )
    op.bulk_insert(changes, [
        {"kind": "generation", "entityId": uuid4().hex, "libraryId": "", "audience": ""},
        {"kind": "shelves", "entityId": "", "libraryId": "", "audience": ""},
    ])
    for table, action, condition, body in _triggers():
        name = f"mobile_{table}_{action.split(' ')[0]}{'_related' if condition else ''}"
        when = f" WHEN {condition}" if condition else ""
        op.execute(sa.DDL(f'CREATE TRIGGER "{name}" AFTER {action} ON "{table}"{when} BEGIN {body} END'))
    for kind, table in (("book", "LibraryBook"), ("resource", "LibraryReadableResource")):
        source = sa.table(table, sa.column("id"), sa.column("libraryId"))
        op.execute(changes.insert().from_select(
            ["kind", "entityId", "libraryId", "audience"],
            sa.select(sa.literal(kind), source.c.id, source.c.libraryId, sa.literal("")),
        ))


def downgrade() -> None:
    for table, action, condition, _body in _triggers():
        name = f"mobile_{table}_{action.split(' ')[0]}{'_related' if condition else ''}"
        op.execute(sa.DDL(f'DROP TRIGGER "{name}"'))
    op.drop_table("MobileCatalogChange")
