from __future__ import annotations

import json
from datetime import UTC, datetime
from pathlib import Path

import pytest
from sqlalchemy import event, update
from sqlalchemy.orm import Session

from app.bootstrap.system import prepare_system_event
from app.core.config import Settings
from app.db.bootstrap import bootstrap_database
from app.db.sqlite import create_sqlite_engine
from app.models.settings import SystemSetting
from app.services.metadata_provider_registry import (
    get_metadata_provider,
    list_metadata_providers,
    metadata_provider_registry,
    persist_metadata_provider_update,
    prepare_metadata_provider_update,
    update_metadata_provider,
    update_metadata_provider_order,
)
from app.services.metadata_provider_registry import (
    test_metadata_provider as run_metadata_provider_test,
)


def test_provider_queries_remain_readable_while_another_writer_holds_lock(
    tmp_path: Path,
) -> None:
    settings = Settings(storage_root=str(tmp_path / "storage"))
    regular_engine = create_sqlite_engine(settings.database_path)
    reader_engine = create_sqlite_engine(
        settings.database_path,
        timeout_seconds=0.1,
    )
    bootstrap_database(regular_engine, settings)
    statements: list[str] = []

    def capture_statement(
        _connection: object,
        _cursor: object,
        statement: str,
        _parameters: object,
        _context: object,
        _executemany: object,
    ) -> None:
        statements.append(statement.lstrip().upper())

    blocker = Session(regular_engine)
    event.listen(reader_engine, "before_cursor_execute", capture_statement)
    try:
        blocker.execute(
            update(SystemSetting)
            .where(SystemSetting.key == "systemName")
            .values(value=json.dumps("writer owns SQLite slot"))
        )

        with Session(reader_engine) as reader:
            providers = list_metadata_providers(reader)

        assert {provider["id"] for provider in providers} == {
            "ai",
            "bangumi",
            "douban",
        }
        assert not any(
            statement.startswith(("INSERT", "UPDATE", "DELETE"))
            for statement in statements
        )
        blocker.rollback()
    finally:
        event.remove(reader_engine, "before_cursor_execute", capture_statement)
        blocker.close()
        reader_engine.dispose()
        regular_engine.dispose()


@pytest.mark.parametrize("same_millisecond", [False, True])
def test_provider_network_test_runs_after_the_read_transaction_is_closed(
    tmp_path: Path, monkeypatch, same_millisecond: bool
) -> None:
    if same_millisecond:
        instant = datetime.now(UTC)
        monkeypatch.setattr(
            "app.services.metadata_provider_registry._now", lambda: instant
        )
    settings = Settings(storage_root=str(tmp_path / "storage"))
    engine = create_sqlite_engine(settings.database_path)
    bootstrap_database(engine, settings)
    try:
        with Session(engine) as db:
            plugin = metadata_provider_registry().require("douban")

            def test_connection(_config):
                assert db.in_transaction() is False
                return {"ok": True, "message": "连接正常"}

            monkeypatch.setattr(plugin, "test", test_connection)

            result, provider = run_metadata_provider_test(db, "douban")

            assert result == {"ok": True, "message": "连接正常"}
            assert provider["lastTestStatus"] == "ok"
            unchanged = update_metadata_provider(
                db, "douban", {"config": provider["config"]}
            )
            assert unchanged["lastTestAt"] == provider["lastTestAt"]
            changed = update_metadata_provider(
                db, "douban", {"config": {"baseUrl": "https://example.invalid"}}
            )
            assert changed["lastTestAt"] is None
            assert changed["lastTestStatus"] is None
            assert changed["lastError"] is None

            def concurrent_edit(_config):
                with Session(engine) as writer:
                    update_metadata_provider(
                        writer, "douban", {"config": {"baseUrl": "https://new.invalid"}}
                    )
                return {"ok": True, "message": "连接正常"}

            monkeypatch.setattr(plugin, "test", concurrent_edit)
            stale, latest = run_metadata_provider_test(db, "douban")
            assert not stale["ok"]
            assert latest["config"]["baseUrl"] == "https://new.invalid"
            assert latest["lastTestStatus"] is None
    finally:
        engine.dispose()


def test_provider_order_update_uses_bounded_set_based_dml(tmp_path: Path) -> None:
    settings = Settings(storage_root=str(tmp_path / "storage"))
    engine = create_sqlite_engine(settings.database_path)
    bootstrap_database(engine, settings)
    statements: list[str] = []

    def capture_statement(
        _connection: object,
        _cursor: object,
        statement: str,
        _parameters: object,
        _context: object,
        _executemany: object,
    ) -> None:
        normalized = statement.lstrip().upper()
        if normalized.startswith(("INSERT", "UPDATE", "DELETE")):
            statements.append(normalized)

    event.listen(engine, "before_cursor_execute", capture_statement)
    try:
        with Session(engine) as db:
            providers = update_metadata_provider_order(
                db,
                [
                    {"providerId": "douban", "enabled": False},
                    {"providerId": "bangumi", "enabled": False},
                    {"providerId": "ai", "enabled": False},
                ],
            )

        assert len(statements) <= 3
        assert [provider["id"] for provider in providers] == [
            "douban",
            "bangumi",
            "ai",
        ]
        assert all(not provider["enabled"] for provider in providers)
    finally:
        event.remove(engine, "before_cursor_execute", capture_statement)
        engine.dispose()


def test_provider_state_and_audit_event_roll_back_together(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    settings = Settings(storage_root=str(tmp_path / "storage"))
    engine = create_sqlite_engine(settings.database_path)
    bootstrap_database(engine, settings)
    try:
        with Session(engine) as db:
            before = get_metadata_provider(db, "douban")
            assert before is not None
            prepared = prepare_metadata_provider_update(
                db,
                "douban",
                {"config": {"baseUrl": "https://example.invalid"}},
            )
            audit_event = prepare_system_event(
                source="system",
                action="metadata.provider_updated",
                message="test",
            )

            def fail_audit_write(*_args: object, **_kwargs: object) -> None:
                raise RuntimeError("audit unavailable")

            monkeypatch.setattr(
                "app.services.metadata_provider_registry.write_prepared_system_events",
                fail_audit_write,
            )
            with pytest.raises(RuntimeError, match="audit unavailable"):
                persist_metadata_provider_update(db, prepared, event=audit_event)

            after = get_metadata_provider(db, "douban")
            assert after is not None
            assert after["config"] == before["config"]
    finally:
        engine.dispose()


def test_generate_switch_defaults_off_and_reuses_existing_configuration(db_session):
    from app.models.import_pipeline import Source
    from app.services.metadata_provider_registry import MetadataProviderRequestError

    db_session.add(
        Source(
            id="switch-ai",
            name="AI",
            kind="metadata",
            provider_type="ai",
            enabled=True,
            config=json.dumps({"baseUrl": "http://model.test", "model": "local"}),
        )
    )
    db_session.commit()
    initial = get_metadata_provider(db_session, "ai")
    assert initial["config"]["generateEnabled"] is False
    assert (
        next(
            field
            for field in initial["configFields"]
            if field["key"] == "generateEnabled"
        )["kind"]
        == "boolean"
    )
    for enabled in (True, False):
        prepared = prepare_metadata_provider_update(
            db_session, "ai", {"config": {"generateEnabled": enabled}}
        )
        saved = persist_metadata_provider_update(db_session, prepared)
        assert saved["config"]["generateEnabled"] is enabled
        assert (
            saved["config"]["baseUrl"] == "http://model.test"
            and saved["enabled"] is True
        )
    with pytest.raises(MetadataProviderRequestError):
        prepare_metadata_provider_update(
            db_session, "ai", {"config": {"generateEnabled": "true"}}
        )


def test_douban_connection_test_uses_same_address_as_search(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    from contextlib import nullcontext
    from types import SimpleNamespace
    from urllib.request import Request

    requests: list[str] = []

    def open_test(request: Request, *, timeout: float):
        requests.append(request.full_url)
        return nullcontext(SimpleNamespace(status=200))

    monkeypatch.setattr("app.services.metadata_provider_registry.urlopen", open_test)
    plugin = metadata_provider_registry().require("douban")
    assert plugin.test({"baseUrl": " https://example.invalid/catalog/ "})["ok"]
    assert plugin.test({})["ok"]
    assert requests == ["https://example.invalid/catalog/", "https://book.douban.com/"]
