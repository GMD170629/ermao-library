"""Coalesce overlapping library projections without caching completed reads."""

from collections.abc import Callable, Hashable
from concurrent.futures import Future
from threading import Lock
from typing import Any, TypeVar

from sqlalchemy.engine import Engine
from sqlalchemy.orm import Session, SessionTransactionOrigin

from app.core.authorization import AuthorizationContext
from app.core.exception_diagnostics import capture_exception

_Result = TypeVar("_Result")
_pending: dict[tuple[Engine, AuthorizationContext, Hashable], Future[Any]] = {}
_lock = Lock()


def shared_library_read(
    db: Session,
    context: AuthorizationContext,
    query: Hashable,
    read: Callable[[], _Result],
) -> _Result:
    """Only share immutable values for identical, authorized, read-only requests."""
    bind = db.get_bind()
    transaction = db.get_transaction()
    if (
        not isinstance(bind, Engine)
        or db.new
        or db.dirty
        or db.deleted
        or db.in_nested_transaction()
        or (
            transaction is not None
            and (
                transaction.origin is not SessionTransactionOrigin.AUTOBEGIN
                or db.connection().info.get("database_writer_lease") is not None
            )
        )
    ):
        return read()

    key = bind, context, query
    with _lock:
        pending = _pending.get(key)
        if pending is None:
            owner: Future[_Result] = Future()
            _pending[key] = owner
    if pending is not None:
        return pending.result()
    try:
        result = read()
        owner.set_result(result)
        return result
    except BaseException as error:
        owner.set_exception(error)
        capture_exception(error, persist=False)
        raise
    finally:
        with _lock:
            del _pending[key]
