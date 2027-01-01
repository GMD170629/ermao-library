"""Invalidate mobile resource paths when a directory moves or its metadata changes."""

import sqlalchemy as sa
from alembic import op

revision = "0072_mobile_node_changes"
down_revision = "0071_mobile_catalog"
branch_labels = depends_on = None

_EVENTS = (
    ("renamed", "UPDATE OF name,parentId", "LibrarySourceNode", "NEW.id",
     "WHEN OLD.name IS NOT NEW.name OR OLD.parentId IS NOT NEW.parentId"),
    ("insert", "INSERT", "LibrarySourceNodeMetadata", "NEW.sourceNodeId", ""),
    ("update", "UPDATE", "LibrarySourceNodeMetadata", "NEW.sourceNodeId", ""),
    ("delete", "DELETE", "LibrarySourceNodeMetadata", "OLD.sourceNodeId", ""),
)


def upgrade() -> None:
    for name, event, table, identity, when in _EVENTS:
        op.execute(sa.DDL(f"""
            CREATE TRIGGER mobile_node_{name} AFTER {event} ON "{table}" {when}
            BEGIN
                INSERT INTO MobileCatalogChange (kind,entityId,libraryId,audience)
                SELECT 'book', id, libraryId, '' FROM LibraryBook WHERE sourceNodeId={identity}
                ON CONFLICT(kind,entityId,libraryId,audience) DO UPDATE SET sequence=excluded.sequence;
                INSERT INTO MobileCatalogChange (kind,entityId,libraryId,audience)
                SELECT 'resource',id,libraryId,'' FROM LibraryReadableResource
                WHERE sourceNodeId IN (
                    WITH RECURSIVE subtree(id) AS (
                        SELECT {identity} UNION
                        SELECT n.id FROM LibrarySourceNode n JOIN subtree s ON n.parentId=s.id
                    )
                    SELECT id FROM subtree
                )
                ON CONFLICT(kind,entityId,libraryId,audience) DO UPDATE SET sequence=excluded.sequence;
            END
        """))


def downgrade() -> None:
    for name, *_ in _EVENTS:
        op.execute(sa.DDL(f"DROP TRIGGER mobile_node_{name}"))
