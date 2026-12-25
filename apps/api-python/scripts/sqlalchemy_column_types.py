"""Infer an opaque value type for SQLAlchemy columns declared without a SQL type."""

from collections.abc import Callable

from mypy.plugin import FunctionContext, Plugin
from mypy.types import Instance, Type, UninhabitedType


def _column(ctx: FunctionContext) -> Type:
    result = ctx.default_return_type
    if (
        isinstance(result, Instance)
        and len(result.args) == 1
        and isinstance(result.args[0], UninhabitedType)
        and not ctx.args[1]
    ):
        return result.copy_modified(args=[ctx.api.named_generic_type("builtins.object", [])])
    return result


class ColumnPlugin(Plugin):
    def get_function_hook(self, fullname: str) -> Callable[[FunctionContext], Type] | None:
        if fullname == "sqlalchemy.sql._elements_constructors.column":
            return _column
        return None


def plugin(version: str) -> type[Plugin]:
    return ColumnPlugin
