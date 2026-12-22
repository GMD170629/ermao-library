"""Canonical, non-localized storage for administrator-defined Book metadata."""

import re
from calendar import monthrange
from dataclasses import dataclass
from typing import Literal
from unicodedata import normalize

FieldKind = Literal["TEXT", "NUMBER", "DATE", "BOOLEAN"]


class InvalidFieldValue(ValueError):
    """A definition or typed value cannot be stored losslessly."""


@dataclass(frozen=True, slots=True)
class FieldName:
    label: str
    key: str

    @classmethod
    def parse(cls, raw: str) -> "FieldName":
        label = " ".join(raw.split())
        if not label or len(label) > 64:
            raise InvalidFieldValue
        return cls(label, normalize("NFKC", label).casefold())


def canonical_value(kind: FieldKind, value: str | None) -> str | None:
    # Null is the only clear command. Keep zero and false distinct from an unset field.
    if value is None:
        return None
    text = value.strip()
    if not text or len(text) > 1000:
        raise InvalidFieldValue
    if kind == "TEXT":
        return text
    if kind == "NUMBER":
        if not re.fullmatch(r"[+-]?[0-9]{1,32}(?:\.[0-9]{1,16})?", text):
            raise InvalidFieldValue
        whole, _, fraction = text.lstrip("+-").partition(".")
        whole = whole.lstrip("0") or "0"
        fraction = fraction.rstrip("0")
        sign = "-" if text.startswith("-") and (whole != "0" or fraction) else ""
        return sign + whole + ("." + fraction if fraction else "")
    if kind == "DATE" and re.fullmatch(r"[0-9]{4}-[0-9]{2}-[0-9]{2}", text):
        year, month, day = map(int, text.split("-"))
        if year and 1 <= month <= 12 and 1 <= day <= monthrange(year, month)[1]:
            return text
    if kind == "BOOLEAN" and text in {"true", "false"}:
        return text
    raise InvalidFieldValue
