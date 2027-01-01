"""Observe collection links, ownership transfers and existing shelf books becoming visible again."""

import sqlalchemy as sa
from alembic import op

revision = "0073_mobile_shelf_changes"
down_revision = "0072_mobile_node_changes"
branch_labels = depends_on = None


def _events():
    for action in ("INSERT", "UPDATE", "DELETE"):
        row = "OLD" if action == "DELETE" else "NEW"
        yield f"collection_{action}", f'{action} ON "ShelfCollectionMembership"', (
            f"SELECT ownerUserId AS owner FROM Shelf WHERE id={row}.collectionId"
        )
    yield "owner", "UPDATE OF ownerUserId ON Shelf WHEN OLD.ownerUserId IS NOT NEW.ownerUserId", (
        "SELECT OLD.ownerUserId AS owner"
    )
    yield "visible", (
        "UPDATE OF visibilityState,libraryId ON LibraryBook "
        "WHEN OLD.visibilityState IS NOT NEW.visibilityState OR OLD.libraryId IS NOT NEW.libraryId"
    ), "SELECT ownerUserId AS owner FROM Shelf JOIN ShelfBook ON ShelfBook.shelfId=Shelf.id WHERE ShelfBook.bookId=NEW.id"


def upgrade() -> None:
    for name, event, owners in _events():
        op.execute(sa.DDL(f"""
            CREATE TRIGGER mobile_shelf_{name} AFTER {event}
            BEGIN
                INSERT INTO MobileCatalogChange (kind,entityId,libraryId,audience)
                SELECT DISTINCT 'shelves','','',ifnull(owner,'') FROM ({owners})
                AS principals WHERE 1
                ON CONFLICT(kind,entityId,libraryId,audience) DO UPDATE SET sequence=excluded.sequence;
            END
        """))
    op.execute(sa.DDL("""
        CREATE TRIGGER mobile_book_reassigned AFTER UPDATE OF sourceNodeId,libraryId ON LibraryBook
        WHEN OLD.sourceNodeId IS NOT NEW.sourceNodeId OR OLD.libraryId IS NOT NEW.libraryId
        BEGIN
            INSERT INTO MobileCatalogChange (kind,entityId,libraryId,audience)
            SELECT 'resource',id,libraryId,'' FROM LibraryReadableResource WHERE bookId=NEW.id
            ON CONFLICT(kind,entityId,libraryId,audience) DO UPDATE SET sequence=excluded.sequence;
        END
    """))


def downgrade() -> None:
    op.execute(sa.DDL("DROP TRIGGER mobile_book_reassigned"))
    for name, *_ in _events():
        op.execute(sa.DDL(f"DROP TRIGGER mobile_shelf_{name}"))
