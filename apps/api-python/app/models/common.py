"""Shared helpers for declarative models."""

from __future__ import annotations

from datetime import UTC, datetime
from time import time_ns
from uuid import UUID, uuid4

from sqlalchemy import ColumnElement, func


def cuid() -> str:
    return f"py_{uuid4().hex}"


def import_row_id() -> str:
    """Cluster new catalog and task index writes within a small key range."""
    # Python 3.11 has no uuid7(). The low 76 bits of a v4 UUID already
    # contain the RFC variant and 74 random bits. IDs within one millisecond
    # need no sequencing: queue and page order still use their own timestamps.
    millis = time_ns() // 1_000_000
    suffix = uuid4().int & ((1 << 76) - 1)
    value = UUID(int=(millis << 80) | (7 << 76) | suffix)
    return f"py_{value.hex}"


def db_timestamp() -> datetime:
    return datetime.now(UTC)


def timestamp_ms_server_default() -> ColumnElement[int]:
    """Return SQLite's current Unix time expressed in milliseconds."""

    return func.unixepoch() * 1000
