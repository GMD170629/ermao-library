"""Indexed substring candidates with the existing SQLite LIKE semantics."""

import re

from sqlalchemy import ColumnElement, exists, func, or_, select
from sqlalchemy.orm import InstrumentedAttribute
from sqlalchemy.sql.selectable import Select

from app.models import LibraryBookMetadata, book_search_index


def _metadata_search_condition(pattern: str) -> ColumnElement[bool]:
    return or_(
        func.lower(LibraryBookMetadata.title).like(pattern),
        func.lower(func.coalesce(LibraryBookMetadata.author, "")).like(pattern),
        func.lower(func.coalesce(LibraryBookMetadata.series_name, "")).like(pattern),
        func.lower(func.coalesce(LibraryBookMetadata.description, "")).like(pattern),
    )


def book_matches_search(
    book_id: ColumnElement[str] | InstrumentedAttribute[str], term: str
) -> ColumnElement[bool]:
    """Recheck a selected Book through its searchable covering-index range."""
    return exists(
        select(LibraryBookMetadata.book_id)
        .where(
            LibraryBookMetadata.book_id.between(book_id, book_id),
            _metadata_search_condition(f"%{term}%"),
        )
        .correlate_except(LibraryBookMetadata)
    )


def matching_search_book_ids(term: str) -> Select[tuple[str]]:
    pattern = f"%{term}%"
    # The detail=none index records trigrams per row, without positions or
    # columns. Search it once, then require a complete LIKE in one field.
    # Quote each literal so punctuation and FTS operators stay user data.
    trigrams = dict.fromkeys(
        part[i : i + 3]
        for part in re.split(r"[%_]", term)
        for i in range(len(part) - 2)
    )
    if not trigrams or "\0" in term:
        return select(LibraryBookMetadata.book_id).where(
            _metadata_search_condition(pattern)
        )
    match = " ".join('"' + token.replace('"', '""') + '"' for token in trigrams)
    return select(book_search_index.c.bookId).where(
        book_search_index.table_valued().match(match),
        or_(
            *(
                book_search_index.c[name].like(pattern)
                for name in (
                    "title",
                    "author",
                    "seriesName",
                    "description",
                )
            )
        ),
    )
