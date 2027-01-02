from __future__ import annotations

import json
import logging
import os
import sqlite3
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import Mock

import pytest
import sqlalchemy as sa
from sqlalchemy.exc import IntegrityError, OperationalError
from sqlalchemy.orm import Session, sessionmaker

from app.core import exception_diagnostics as diagnostics
from app.core.database_errors import is_database_operation_timeout
from app.core.exception_diagnostics import format_exception_diagnostics
from app.core.logging_config import DailyFileHandler
from app.core.setting_values import encode_setting_value
from app.db.diagnostic_session import DiagnosticSession
from app.db.runner import _run_alembic
from app.db.sqlite import (
    SQLITE_LOCK_WAIT_SECONDS,
    SQLITE_STATEMENT_TIMEOUT_SECONDS,
    create_sqlite_engine,
)
from app.models.settings import SystemSetting
from tests.support.log_events import log_records, one_log


def test_statement_budget_and_lock_wait_share_thirty_second_cap() -> None:
    assert SQLITE_LOCK_WAIT_SECONDS == 30.0
    assert SQLITE_STATEMENT_TIMEOUT_SECONDS == 30.0


def test_bulk_select_reduces_callbacks_and_still_interrupts_within_execution(tmp_path):
    engine = create_sqlite_engine(
        tmp_path / "bulk.sqlite3", statement_time_budget_seconds=0.5
    )
    try:
        with engine.connect() as db:
            start = sa.select(sa.literal(1).label("n")).cte("numbers", recursive=True)
            numbers = start.union_all(
                sa.select(start.c.n + 1).where(start.c.n < sa.bindparam("end"))
            )
            statement = sa.select(sa.func.sum(numbers.c.n))
            bulk = statement.execution_options(sqlite_bulk_read=True)

            def measure(query):
                result = db.execute(query, {"end": 20000})
                cursor = result.cursor
                assert result.scalar_one() == 200010000
                return cursor._progress_calls

            normal = measure(statement)
            assert 0 < measure(bulk) < normal // 10
            assert measure(statement) == normal
            with pytest.raises(OperationalError) as caught:
                db.execute(bulk, {"end": 1000000000}).all()
            assert is_database_operation_timeout(caught.value)
            assert db.scalar(sa.select(sa.literal(1))) == 1
    finally:
        engine.dispose()


def test_filtered_sql_timings_are_not_formatted_until_the_level_changes(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    caplog: pytest.LogCaptureFixture,
) -> None:
    from app.core import logging_config
    from app.db import sqlite
    from app.modules.system.infrastructure import log_files

    # In the API and worker the file handler accepts DEBUG records. The
    # settings file, rather than Logger.isEnabledFor(), filters INFO.
    monkeypatch.setattr(sqlite.logger, "handlers", [DailyFileHandler()])
    monkeypatch.setattr(sqlite.logger, "propagate", False)
    dumps = Mock(wraps=json.dumps)
    monkeypatch.setattr(sqlite, "json", Mock(dumps=dumps))
    new_id = Mock(wraps=logging_config.uuid4)
    monkeypatch.setattr(logging_config, "uuid4", new_id)
    engine = create_sqlite_engine(tmp_path / "logging.sqlite3")
    try:
        with (
            caplog.at_level(logging.DEBUG, logger=sqlite.logger.name),
            engine.connect() as db,
        ):
            row = sa.select(sa.literal("书"))
            db.execute(row).all()
            db.commit()
            assert not dumps.called
            assert not new_id.called
            log_files.save_log_settings(3, "info")
            assert db.execute(row).all() == [("书",)]
            db.commit()
            messages = [entry["message"] for entry in log_files.read_log_events()]
            assert {message.split(" ", 1)[0] for message in messages} == {
                "database_statement_started",
                "database_statement_finished",
                "database_fetch_finished",
                "database_transaction_finished",
            }
            finished = next(
                m for m in messages if m.startswith("database_statement_finished ")
            )
            assert json.loads(finished.split(" ", 1)[1])["outcome"] == "ok"
    finally:
        engine.dispose()


def test_log_settings_are_reread_only_on_file_change(monkeypatch, capsys) -> None:
    from app.modules.system.infrastructure import log_files

    log_files.save_log_settings(3, "error")
    path = log_files.log_directory() / "settings.json"
    reads = []
    read_text = Path.read_text

    def tracked_read(file, *args, **kwargs):
        if file == path:
            reads.append(file)
        return read_text(file, *args, **kwargs)

    monkeypatch.setattr(Path, "read_text", tracked_read)
    event = {"level": "info", "message": "source text"}
    for _ in range(5):
        assert not log_files.append_log_event(event)
    assert len(reads) <= 1
    # Simulate another process atomically publishing an equal-size file
    # within the same timestamp tick.
    replacement = path.with_suffix(".tmp")
    timestamp = path.stat().st_mtime_ns
    replacement.write_text(read_text(path).replace("error", "debug"), encoding="utf-8")
    os.utime(replacement, ns=(timestamp, timestamp))
    replacement.replace(path)
    assert log_files.append_log_event(event)
    path.write_text("{", encoding="utf-8")
    assert not log_files.append_log_event(event)
    stderr = capsys.readouterr().err
    assert "JSONDecodeError" in stderr and "source text" in stderr
    log_files.save_log_settings(3, "info")
    assert log_files.append_log_event(event)
    path.unlink()
    assert not log_files.append_log_event(event)


@pytest.mark.parametrize("migration", [False, True])
def test_only_migration_index_build_can_exceed_statement_budget(tmp_path, migration):
    engine = create_sqlite_engine(
        tmp_path / "index-budget.sqlite3",
        statement_time_budget_seconds=0.03,
        slow_write_threshold_seconds=None,
    )

    @sa.event.listens_for(engine, "connect")
    def register_slow_index(connection, _record):
        def slow(value):
            time.sleep(0.002)
            return value

        connection.create_function("slow_index", 1, slow, deterministic=True)

    table = _budget_table(engine)
    index = sa.Index("budget_index", sa.func.slow_index(table.c.value))

    def build(connection):
        assert connection.exec_driver_sql("PRAGMA busy_timeout").scalar_one() == 30_000
        index.create(connection)
        connection.commit()
        # The exemption must not affect reads, even on the migration connection.
        with pytest.raises(OperationalError) as failure:
            connection.execute(sa.select(sa.func.slow_index(table.c.value))).all()
        assert is_database_operation_timeout(failure.value)

    try:
        if migration:
            _run_alembic(engine, lambda config: build(config.attributes["connection"]))
        else:
            with (
                engine.connect() as connection,
                pytest.raises(OperationalError) as failure,
            ):
                build(connection)
            assert is_database_operation_timeout(failure.value)
        with engine.connect() as connection:
            assert not connection.info.get("schema_migration_active")
            # SQLite inspection omits expression indexes; query the schema catalog.
            catalog = sa.table("sqlite_master", sa.column("name"), sa.column("type"))
            names = set(
                connection.scalars(
                    sa.select(catalog.c.name).where(catalog.c.type == "index")
                )
            )
            assert ("budget_index" in names) is migration
    finally:
        engine.dispose()


def test_failed_migration_restores_connection_budget_scope(tmp_path):
    engine = create_sqlite_engine(tmp_path / "failed-migration.sqlite3")

    def fail(config):
        assert config.attributes["connection"].info["schema_migration_active"]
        raise RuntimeError("migration failed")

    try:
        with pytest.raises(RuntimeError, match="migration failed"):
            _run_alembic(engine, fail)
        with engine.connect() as connection:
            assert "schema_migration_active" not in connection.info
            assert (
                connection.connection.driver_connection.statement_time_budget_seconds
                == 30
            )
            assert (
                connection.exec_driver_sql("PRAGMA busy_timeout").scalar_one() == 30_000
            )
    finally:
        engine.dispose()


@pytest.mark.parametrize("migration", [False, True])
@pytest.mark.parametrize("marked", [False, True])
def test_search_index_population_exemption_is_offline_and_explicit(
    tmp_path, migration, marked
):
    engine = create_sqlite_engine(
        tmp_path / "search-index-budget.sqlite3",
        statement_time_budget_seconds=0.03,
        slow_write_threshold_seconds=None,
    )

    @sa.event.listens_for(engine, "connect")
    def register_slow(connection, _record):
        def slow(value):
            time.sleep(0.002)
            return value

        connection.create_function("slow_search", 1, slow)

    source = _budget_table(engine)
    target = sa.Table(
        "LibraryBookSearch", sa.MetaData(), sa.Column("value", sa.Integer)
    )
    setup_engine = create_sqlite_engine(
        tmp_path / "search-index-budget.sqlite3",
        statement_time_budget_seconds=None,
        slow_write_threshold_seconds=None,
    )
    try:
        target.create(setup_engine)
    finally:
        setup_engine.dispose()
    statement = target.insert().from_select(
        ["value"], sa.select(sa.func.slow_search(source.c.value))
    )
    if marked:
        statement = statement.execution_options(schema_index_build=True)

    def populate(connection):
        assert connection.exec_driver_sql("PRAGMA busy_timeout").scalar_one() == 30_000
        connection.execute(statement)
        connection.commit()

    def execute():
        if migration:
            _run_alembic(
                engine, lambda config: populate(config.attributes["connection"])
            )
        else:
            with engine.connect() as connection:
                populate(connection)

    try:
        if migration and marked:
            execute()
        else:
            with pytest.raises(OperationalError) as failure:
                execute()
            assert is_database_operation_timeout(failure.value)
        with engine.connect() as connection:
            assert not connection.info.get("schema_migration_active")
            with pytest.raises(OperationalError):
                connection.execute(sa.select(sa.func.slow_search(source.c.value))).all()
    finally:
        engine.dispose()


@pytest.mark.parametrize("operation", ["create", "drop"])
def test_migration_index_ddl_still_obeys_sqlite_lock_wait(tmp_path, operation):
    engine = create_sqlite_engine(tmp_path / "index-lock.sqlite3", timeout_seconds=0.05)
    table = _budget_table(engine)
    index = sa.Index("locked_index", table.c.value)
    if operation == "drop":
        index.create(engine)
    try:
        with engine.connect() as holder:
            holder.execute(sa.update(table).where(table.c.id == 0).values(value=999))
            with pytest.raises(OperationalError) as failure:
                _run_alembic(
                    engine,
                    lambda config: (
                        index.create if operation == "create" else index.drop
                    )(config.attributes["connection"]),
                )
            assert failure.value.orig.sqlite_errorname == "SQLITE_BUSY"
        with engine.connect() as connection:
            assert "schema_migration_active" not in connection.info
    finally:
        engine.dispose()


def test_external_sqlite_interruption_is_not_a_budget_timeout():
    original = sqlite3.OperationalError("interrupted")
    original.sqlite_errorcode = sqlite3.SQLITE_INTERRUPT
    assert not is_database_operation_timeout(original)
    assert not is_database_operation_timeout(OperationalError("query", {}, original))


def _budget_table(engine: sa.Engine) -> sa.Table:
    metadata = sa.MetaData()
    table = sa.Table(
        "BudgetProbe",
        metadata,
        sa.Column("id", sa.Integer(), primary_key=True),
        sa.Column("value", sa.Integer(), nullable=False),
    )
    # The tiny budgets exercise statements below, not filesystem latency while
    # creating the fixture. CI disk stalls must not fail before the tested query.
    assert engine.url.database is not None
    setup_engine = create_sqlite_engine(
        Path(engine.url.database),
        statement_time_budget_seconds=None,
        slow_write_threshold_seconds=None,
    )
    try:
        metadata.create_all(setup_engine)
        with setup_engine.begin() as connection:
            connection.execute(
                sa.insert(table),
                [{"id": index, "value": index} for index in range(200)],
            )
    finally:
        setup_engine.dispose()
    return table


@pytest.mark.parametrize("executemany", [False, True])
def test_separate_sql_statements_have_separate_budgets_but_executemany_shares_one(
    tmp_path: Path, executemany: bool
) -> None:
    engine = create_sqlite_engine(
        tmp_path / "independent-statements.sqlite3",
        statement_time_budget_seconds=0.25,
        slow_write_threshold_seconds=None,
    )

    @sa.event.listens_for(engine, "connect")
    def register_slow_value(dbapi_connection, _record) -> None:
        def slow_value(value: int) -> int:
            time.sleep(0.08)
            return value

        dbapi_connection.create_function("slow_value", 1, slow_value)

    table = _budget_table(engine)
    statement = (
        sa.update(table)
        .where(table.c.id == sa.bindparam("probe_id"))
        .values(value=sa.func.slow_value(sa.bindparam("new_value")))
    )
    parameters = [{"probe_id": index, "new_value": 999} for index in range(8)]
    try:
        started = time.monotonic()
        if executemany:
            with pytest.raises(OperationalError), engine.begin() as connection:
                connection.execute(statement, parameters)
        else:
            with engine.begin() as connection:
                for bindings in parameters:
                    assert connection.execute(statement, bindings).rowcount == 1
        assert time.monotonic() - started > 0.2
        with engine.connect() as connection:
            assert connection.scalar(
                sa.select(sa.func.count()).where(table.c.value == 999)
            ) == (0 if executemany else 8)
    finally:
        engine.dispose()


def test_writer_waits_past_old_half_second_limit_and_uses_thirty_second_busy_timeout(
    tmp_path: Path,
) -> None:
    engine = create_sqlite_engine(tmp_path / "writer-wait.sqlite3")
    table = _budget_table(engine)
    try:
        with engine.connect() as holder:
            assert holder.exec_driver_sql("PRAGMA busy_timeout").scalar_one() == 30_000
            holder.execute(sa.update(table).where(table.c.id == 0).values(value=1))

            def competing_write() -> float:
                started = time.monotonic()
                with engine.begin() as writer:
                    writer.execute(
                        sa.update(table).where(table.c.id == 1).values(value=2)
                    )
                return time.monotonic() - started

            with ThreadPoolExecutor(max_workers=1) as executor:
                waiting = executor.submit(competing_write)
                time.sleep(0.7)
                holder.commit()
                assert waiting.result(timeout=5) >= 0.5
        with engine.connect() as check:
            assert check.scalar(sa.select(table.c.value).where(table.c.id == 1)) == 2
    finally:
        engine.dispose()


@pytest.mark.parametrize("statement_kind", ["read", "write"])
def test_slow_sql_interrupts_and_transaction_rolls_back_with_connection_reuse(
    tmp_path: Path,
    statement_kind: str,
) -> None:
    engine = create_sqlite_engine(
        tmp_path / "slow-statement.sqlite3",
        statement_time_budget_seconds=0.05,
        slow_write_threshold_seconds=None,
    )
    table = _budget_table(engine)
    left, middle, right = (table.alias(name) for name in ("left", "middle", "right"))
    expensive_count = sa.select(sa.func.count()).select_from(
        left.join(middle, left.c.id != middle.c.id).join(
            right, middle.c.id != right.c.id
        )
    )
    try:
        with engine.connect() as connection:
            with (
                pytest.raises(OperationalError, match="interrupted") as interrupted,
                connection.begin(),
            ):
                connection.execute(
                    sa.update(table).where(table.c.id == 0).values(value=999)
                )
                if statement_kind == "read":
                    connection.scalar(expensive_count)
                else:
                    connection.execute(
                        sa.update(table)
                        .where(table.c.id == 1)
                        .values(value=expensive_count.scalar_subquery())
                    )
            assert is_database_operation_timeout(interrupted.value)
            assert (
                format_exception_diagnostics(interrupted.value)["reason"]
                == "time_budget_exceeded"
            )
            trace = format_exception_diagnostics(interrupted.value)["databaseTrace"]
            assert "transaction_id" not in trace
            assert any(
                record["operation"] == "UPDATE" and record["parameters"]
                for record in trace["transaction_statements"]
            )
            assert interrupted.value.orig.sqlite_errorcode == 9
            assert (
                connection.scalar(sa.select(table.c.value).where(table.c.id == 0)) == 0
            )
            connection.rollback()
            with connection.begin():
                connection.execute(
                    sa.update(table).where(table.c.id == 1).values(value=999)
                )
        with engine.connect() as connection:
            assert (
                connection.scalar(sa.select(table.c.value).where(table.c.id == 1))
                == 999
            )
    finally:
        engine.dispose()


@pytest.mark.parametrize(
    "fetch_method", ["fetchone", "fetchmany", "fetchall", "iterator"]
)
def test_read_only_sql_budget_includes_result_fetching(
    tmp_path: Path, fetch_method: str
) -> None:
    engine = create_sqlite_engine(
        tmp_path / "fetch-budget.sqlite3",
        statement_time_budget_seconds=0.05,
        slow_write_threshold_seconds=None,
    )

    @sa.event.listens_for(engine, "connect")
    def register_slow_value(dbapi_connection, _record) -> None:
        def slow_value(value: int) -> int:
            time.sleep(0.003)
            return value

        dbapi_connection.create_function("slow_value", 1, slow_value)

    table = _budget_table(engine)
    try:
        with engine.connect() as connection:
            result = connection.execute(sa.select(sa.func.slow_value(table.c.value)))
            with pytest.raises(OperationalError, match="interrupted") as timed_out:
                if fetch_method == "fetchall":
                    result.fetchall()
                elif fetch_method == "fetchmany":
                    while result.fetchmany(3):
                        pass
                elif fetch_method == "fetchone":
                    while result.fetchone() is not None:
                        pass
                else:
                    list(result)
            trace = format_exception_diagnostics(timed_out.value)["databaseTrace"]
            assert trace["phase"] in {"fetchone", "fetchmany", "fetchall", "next"}
            assert (
                'SELECT slow_value("BudgetProbe".value)'
                in trace["transaction_statements"][-1]["statement"]
            )
            result.close()
            connection.rollback()
            assert (
                connection.scalar(sa.select(sa.func.count()).select_from(table)) == 200
            )
    finally:
        engine.dispose()


def test_application_pauses_and_other_cursors_do_not_consume_sql_budget(
    tmp_path: Path,
) -> None:
    engine = create_sqlite_engine(
        tmp_path / "paused-fetch.sqlite3",
        statement_time_budget_seconds=0.04,
        slow_write_threshold_seconds=None,
    )
    table = _budget_table(engine)
    try:
        with engine.begin() as connection:
            connection.execute(
                sa.update(table).where(table.c.id == 0).values(value=999)
            )
            result = connection.execute(
                sa.select(table.c.id).order_by(table.c.id).limit(3)
            )
            for expected in range(3):
                time.sleep(0.06)
                assert (
                    connection.scalar(sa.select(sa.func.count()).select_from(table))
                    == 200
                )
                assert result.fetchone() == (expected,)
            assert result.fetchone() is None
    finally:
        engine.dispose()


def test_slow_writer_interval_is_logged_with_sql_evidence(
    tmp_path: Path,
    caplog: pytest.LogCaptureFixture,
) -> None:
    engine = create_sqlite_engine(
        tmp_path / "slow-writer.sqlite3",
        slow_write_threshold_seconds=0.01,
    )
    table = _budget_table(engine)
    try:
        caplog.clear()
        with (
            caplog.at_level(logging.INFO, logger="app.db.sqlite"),
            engine.begin() as connection,
        ):
            connection.execute(
                sa.update(table).where(table.c.id == 0).values(value=table.c.value)
            )
            time.sleep(0.02)

        started = next(
            record
            for record in caplog.records
            if record.getMessage().startswith("database_statement_started")
        )
        finished = next(
            record
            for record in caplog.records
            if record.getMessage().startswith("database_statement_finished")
        )
        slow = next(
            record
            for record in caplog.records
            if record.getMessage().startswith("database_write_transaction_slow")
        )
        operation = started.database_operations[0]
        assert 'UPDATE "BudgetProbe"' in operation["statement"]
        assert operation["parameters"] == (0,)
        assert "statement_id" not in json.loads(finished.getMessage().split(" ", 1)[1])
        assert "statement_id=" not in started.getMessage()
        assert json.loads(slow.getMessage().split(" ", 1)[1])["outcome"] == "committed"
    finally:
        engine.dispose()


def test_slow_write_transaction_is_saved_with_full_sql_and_bindings(
    tmp_path: Path,
) -> None:
    from app.modules.system.infrastructure.log_files import save_log_settings

    save_log_settings(3, "debug")
    engine = create_sqlite_engine(
        tmp_path / "slow-write-event.sqlite3",
        slow_write_threshold_seconds=0.01,
    )
    SystemSetting.__table__.create(engine)
    try:
        with DiagnosticSession(engine) as session:
            session.execute(
                sa.insert(SystemSetting).values(
                    key="probe", value=encode_setting_value("full binding")
                )
            )
            time.sleep(0.02)
            session.commit()
        with DiagnosticSession(engine, info={"diagnostics_storage": True}) as _check:
            event_row = one_log(
                [
                    row
                    for row in log_records()
                    if row.action == "database.write_transaction_slow"
                ]
            ).metadata_json
        trace = event_row["databaseTrace"]
        assert trace["outcome"] == "committed"
        assert trace["duration_ms"] >= 10
        assert trace["statements"][0]["parameters"][:2] == [
            "probe",
            encode_setting_value("full binding"),
        ]
        assert 'INSERT INTO "SystemSetting"' in trace["statements"][0]["statement"]
        assert "statement_id" not in trace["statements"][0]["timing"]
        assert "slowest_statement_id" not in trace
    finally:
        engine.dispose()


def test_default_slow_write_threshold_records_only_transactions_over_one_second(
    tmp_path: Path,
    caplog: pytest.LogCaptureFixture,
) -> None:
    from app.modules.system.infrastructure.log_files import save_log_settings

    save_log_settings(3, "debug")
    engine = create_sqlite_engine(tmp_path / "default-slow-write-event.sqlite3")
    SystemSetting.__table__.create(engine)
    try:
        with caplog.at_level(logging.WARNING, logger="app.db.sqlite"):
            with DiagnosticSession(engine) as session:
                session.execute(
                    sa.insert(SystemSetting).values(
                        key="fast", value=encode_setting_value("fast")
                    )
                )
                time.sleep(0.15)
                session.commit()

            with DiagnosticSession(
                engine, info={"diagnostics_storage": True}
            ) as _check:
                assert (
                    len(
                        [
                            row
                            for row in log_records()
                            if row.action == "database.write_transaction_slow"
                        ]
                    )
                    == 0
                )

            with DiagnosticSession(engine) as session:
                session.execute(
                    sa.insert(SystemSetting).values(
                        key="slow", value=encode_setting_value("slow")
                    )
                )
                time.sleep(1.05)
                session.commit()

        warnings = [
            record
            for record in caplog.records
            if record.getMessage().startswith("database_write_transaction_slow")
        ]
        assert len(warnings) == 1
        assert (
            json.loads(warnings[0].getMessage().split(" ", 1)[1])["duration_ms"] > 1000
        )
        with DiagnosticSession(engine, info={"diagnostics_storage": True}) as _check:
            events = [
                row
                for row in log_records()
                if row.action == "database.write_transaction_slow"
            ]
        assert len(events) == 1
        assert events[0].metadata_json["databaseTrace"]["duration_ms"] > 1000
    finally:
        engine.dispose()


def test_database_failure_event_keeps_preceding_transaction_statements(
    tmp_path: Path, monkeypatch
) -> None:
    root = logging.getLogger()
    monkeypatch.setattr(root, "handlers", [*root.handlers, DailyFileHandler()])
    engine = create_sqlite_engine(tmp_path / "failed-transaction-event.sqlite3")
    SystemSetting.__table__.create(engine)
    diagnostics.configure_exception_storage(sessionmaker(bind=engine, class_=Session))
    try:
        with DiagnosticSession(engine) as session:
            session.execute(
                sa.insert(SystemSetting).values(
                    key="first", value=encode_setting_value("first binding")
                )
            )
            session.execute(
                sa.insert(SystemSetting).values(
                    key="duplicate", value=encode_setting_value("second binding")
                )
            )
            try:
                session.execute(
                    sa.insert(SystemSetting).values(
                        key="duplicate", value=encode_setting_value("failed binding")
                    )
                )
            except IntegrityError:
                session.rollback()
        with Session(engine) as _check:
            event_row = one_log(log_records())
        trace = event_row.metadata_json["diagnostics"]["databaseTrace"]
        assert trace["outcome"] == "failed"
        assert len(trace["transaction_statements"]) == 3
        assert trace["transaction_statements"][0]["parameters"][:2] == [
            "first",
            encode_setting_value("first binding"),
        ]
        assert trace["transaction_statements"][2]["parameters"][:2] == [
            "duplicate",
            encode_setting_value("failed binding"),
        ]
    finally:
        diagnostics.reset_exception_storage()
        engine.dispose()


@pytest.mark.parametrize("migration", [False, True])
def test_only_offline_migration_index_drop_can_exceed_statement_budget(
    tmp_path, migration
):
    engine = create_sqlite_engine(
        tmp_path / "drop-budget.sqlite3",
        statement_time_budget_seconds=0.03,
        slow_write_threshold_seconds=None,
    )
    table = _budget_table(engine)
    index = sa.Index("drop_budget_index", table.c.value)
    setup_engine = create_sqlite_engine(
        tmp_path / "drop-budget.sqlite3",
        statement_time_budget_seconds=None,
        slow_write_threshold_seconds=None,
    )
    try:
        index.create(setup_engine)
    finally:
        setup_engine.dispose()

    def slow_drop(action, _a, _b, _db, _trigger):
        if action == sqlite3.SQLITE_DROP_INDEX:
            time.sleep(0.06)
        return sqlite3.SQLITE_OK

    try:
        with engine.connect() as connection:
            raw = connection.connection.driver_connection
            raw.set_authorizer(slow_drop)
        if migration:
            _run_alembic(
                engine, lambda config: index.drop(config.attributes["connection"])
            )
        else:
            with (
                engine.connect() as connection,
                pytest.raises(OperationalError) as failure,
            ):
                index.drop(connection)
            assert is_database_operation_timeout(failure.value)
        with engine.connect() as connection:
            assert not connection.info.get("schema_migration_active")
            assert (
                connection.exec_driver_sql("PRAGMA busy_timeout").scalar_one() == 30_000
            )
            connection.connection.driver_connection.set_authorizer(None)
    finally:
        engine.dispose()
