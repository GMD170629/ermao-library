import shutil
from collections.abc import Generator
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.orm import Session, sessionmaker

from app import models as _models  # noqa: F401
from app.core.config import Settings, get_settings
from app.db.base import Base
from app.db.bootstrap import apply_schema
from app.db.session import get_db
from app.db.sqlite import create_sqlite_engine
from app.main import create_app
from app.models.library import Library

_TEST_ORM_TABLES = list(Base.metadata.sorted_tables)


def recreate_application_schema(engine) -> None:
    """Drop ORM tables and alembic_version so apply_schema can rebuild HEAD."""

    Base.metadata.drop_all(engine)
    with engine.begin() as connection:
        connection.exec_driver_sql("DROP TABLE IF EXISTS alembic_version")
    apply_schema(engine)
    seed_session = sessionmaker(bind=engine)()
    try:
        seed_session.add(
            Library(
                id="test-library",
                name="Test Library",
                root_path="/test-library",
                organization_mode="FLAT",
            )
        )
        seed_session.commit()
    finally:
        seed_session.close()


class TestSettings(Settings):
    """Test-only filesystem root used by upload and import fixtures."""

    @property
    def resolved_library_root(self) -> Path:
        return self.resolved_storage_root.parent / "library"


@pytest.fixture()
def test_settings(tmp_path) -> Settings:
    return TestSettings(
        session_secret="test-secret",
        storage_root=str(tmp_path / "storage"),
        secure_cookies=False,
        download_queue_enabled=False,
        kindle_send_queue_enabled=False,
    )


@pytest.fixture(scope="session")
def empty_schema(tmp_path_factory: pytest.TempPathFactory) -> Path:
    """Close the last SQLite connection before copying the empty schema."""
    path = tmp_path_factory.mktemp("schema") / "empty.sqlite3"
    engine = create_sqlite_engine(path)
    try:
        Base.metadata.create_all(bind=engine, tables=_TEST_ORM_TABLES)
    finally:
        engine.dispose()
    return path


@pytest.fixture()
def db_session(
    test_settings: Settings, empty_schema: Path
) -> Generator[Session, None, None]:
    # Each test still owns a real database with independent worker connections.
    path = test_settings.resolved_storage_root.parent / "test.sqlite3"
    shutil.copyfile(empty_schema, path)
    engine = create_sqlite_engine(path)
    TestingSessionLocal = sessionmaker(
        bind=engine, autoflush=False, autocommit=False, expire_on_commit=False
    )
    db = TestingSessionLocal()
    db.add(
        Library(
            id="test-library",
            name="Test Library",
            root_path="/test-library",
            organization_mode="FLAT",
        )
    )
    db.commit()
    try:
        yield db
    finally:
        db.close()
        engine.dispose()


@pytest.fixture()
def client(
    test_settings: Settings, db_session: Session
) -> Generator[TestClient, None, None]:
    app = create_app(test_settings, session_factory=lambda: db_session)

    def override_settings() -> Settings:
        return test_settings

    def override_db() -> Generator[Session, None, None]:
        yield db_session

    app.dependency_overrides[get_settings] = override_settings
    app.dependency_overrides[get_db] = override_db
    with TestClient(app) as test_client:
        yield test_client


@pytest.fixture(autouse=True)
def isolated_daily_logs(tmp_path_factory, monkeypatch):
    from app.modules.system.infrastructure import log_files

    monkeypatch.setattr(
        log_files, "_root", tmp_path_factory.mktemp("daily-log-output") / "logs"
    )
