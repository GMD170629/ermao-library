from pathlib import Path

import pytest
import sqlalchemy as sa
from alembic import command

from app.db.runner import alembic_config_for_engine
from app.db.sqlite import create_sqlite_engine


def test_resume_publication_migration_after_interrupted_column_add(
    tmp_path: Path,
) -> None:
    engine = create_sqlite_engine(tmp_path / "library.sqlite")
    config = alembic_config_for_engine(engine)
    command.upgrade(config, "0058_search_candidate_covers")

    def fail_second_column(conn, cursor, statement, parameters, context, executemany):
        if "ALTER TABLE" in statement and "publishedPartial" in statement:
            raise RuntimeError("interrupted")

    sa.event.listen(sa.Engine, "before_cursor_execute", fail_second_column)
    try:
        with pytest.raises(RuntimeError, match="interrupted"):
            command.upgrade(config, "0059_publication_details")
    finally:
        sa.event.remove(sa.Engine, "before_cursor_execute", fail_second_column)
    command.upgrade(config, "head")
    command.upgrade(config, "head")
    columns = sa.inspect(engine).get_columns("LibraryReadableResourceMetadata")
    assert {"subtitle", "publishedPartial"} <= {
        c["name"] for c in columns if c["nullable"]
    }
    engine.dispose()
