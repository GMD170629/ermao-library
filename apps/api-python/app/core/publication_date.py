"""Publication date validation shared by local metadata readers."""

from __future__ import annotations

import re
from datetime import date, datetime

from app.core.exception_diagnostics import capture_exception


def parse_publication_date(value: str | None) -> datetime | str | None:
    """Keep year and year-month precision without inventing a day."""
    if not value:
        return None
    try:
        if re.fullmatch(r"[0-9]{4}", value):
            date.fromisoformat(f"{value}-01-01")
        elif re.fullmatch(r"[0-9]{4}-[0-9]{2}", value):
            date.fromisoformat(f"{value}-01")
        else:
            return datetime.fromisoformat(value)
    except ValueError as error:
        capture_exception(error)
        return None
    return value


def validated_publication_date(value: str | None) -> str | None:
    return value if parse_publication_date(value) is not None else None
