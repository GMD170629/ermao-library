"""Publication date validation shared by local metadata readers."""

from __future__ import annotations

import logging
import re
from datetime import date, datetime

from app.core.exception_diagnostics import capture_exception, record_exception


def validated_publication_date(value: str | None) -> str | None:
    """Accept the existing reduced or full ISO publication-date forms."""
    if not value:
        return None
    try:
        if re.fullmatch(r"\d{4}", value):
            date.fromisoformat(f"{value}-01-01")
        elif re.fullmatch(r"\d{4}-\d{2}", value):
            date.fromisoformat(f"{value}-01")
        else:
            datetime.fromisoformat(value)
    except ValueError as _caught_error:
        # diagnostics-control-flow: Unsupported optional publication dates are omitted.
        capture_exception(_caught_error)
        return None
    return value


def publication_datetime(value: str) -> datetime | None:
    try:
        return datetime.fromisoformat(value)
    except ValueError as error:
        capture_exception(error, persist=False)
        record_exception(logging.getLogger(__name__), "publication_date.invalid", error)
        return None
