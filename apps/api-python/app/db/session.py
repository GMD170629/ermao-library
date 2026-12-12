from collections.abc import Generator

from sqlalchemy.orm import Session, sessionmaker

from app.core.config import get_settings
from app.db.diagnostic_session import DiagnosticSession
from app.db.sqlite import (
    SQLITE_LOCK_WAIT_SECONDS,
    SQLITE_STATEMENT_TIMEOUT_SECONDS,
    create_sqlite_engine,
)

settings = get_settings()

# Interactive requests and import transactions share the WAL with the
# periodic heartbeat connections, which retain SQLite's default checkpoint.
engine = create_sqlite_engine(settings.database_path, prefer_periodic_checkpoints=True)
background_engine = create_sqlite_engine(
    settings.database_path,
    prefer_periodic_checkpoints=True,
    timeout_seconds=SQLITE_LOCK_WAIT_SECONDS,
    statement_time_budget_seconds=SQLITE_STATEMENT_TIMEOUT_SECONDS,
)
heartbeat_engine = create_sqlite_engine(
    settings.database_path,
    timeout_seconds=SQLITE_LOCK_WAIT_SECONDS,
    statement_time_budget_seconds=SQLITE_STATEMENT_TIMEOUT_SECONDS,
)
metadata_maintenance_engine = create_sqlite_engine(
    settings.database_path,
    timeout_seconds=SQLITE_LOCK_WAIT_SECONDS,
    statement_time_budget_seconds=SQLITE_STATEMENT_TIMEOUT_SECONDS,
)
SessionLocal = sessionmaker(
    class_=DiagnosticSession,
    bind=engine,
    autoflush=False,
    autocommit=False,
    expire_on_commit=False,
)
BackgroundSessionLocal = sessionmaker(
    class_=DiagnosticSession,
    bind=background_engine,
    autoflush=False,
    autocommit=False,
    expire_on_commit=False,
)
HeartbeatSessionLocal = sessionmaker(
    class_=DiagnosticSession,
    bind=heartbeat_engine,
    autoflush=False,
    autocommit=False,
    expire_on_commit=False,
)
MetadataMaintenanceSessionLocal = sessionmaker(
    class_=DiagnosticSession,
    bind=metadata_maintenance_engine,
    autoflush=False,
    autocommit=False,
    expire_on_commit=False,
)


def release_read_transaction(db: Session) -> None:
    """End an implicit read transaction before external work starts."""

    if db.new or db.dirty or db.deleted:
        raise RuntimeError("Cannot release a read transaction with pending writes")
    if db.in_transaction():
        db.commit()


def get_db() -> Generator[Session, None, None]:
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()


def get_short_write_db() -> Generator[Session, None, None]:
    """Yield a background writer with the shared 30-second SQLite wait limit."""

    db = BackgroundSessionLocal()
    try:
        yield db
    finally:
        db.close()
