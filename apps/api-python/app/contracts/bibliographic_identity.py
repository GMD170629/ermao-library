"""Shared bibliographic identity normalization without capability imports."""

import re
import unicodedata

UNKNOWN_AUTHOR = "未知作者"


def has_bibliographic_value(field: str, value: object) -> bool:
    """Treat placeholder authors as missing while preserving zero and false."""
    text = str(value).strip() if value is not None else ""
    return bool(text) and (
        field != "author" or text not in {UNKNOWN_AUTHOR, "unknown", "Unknown"}
    )


def normalize_identity_part(value: object) -> str:
    normalized = unicodedata.normalize("NFKC", str(value or "")).lower()
    return re.sub(
        r"[\s_\-.[\]()（）【】《》:：,，!！?？\"'“”‘’·・、/\\]+",
        "",
        normalized,
    ).strip()
