"""Comic source formats projected from the Reader inventory."""

from app.contracts.reader_safety_policy_generated import (
    READER_SAFETY_FORMATS,
    ReaderSafetyMorphology,
)

COMIC_FORMATS = frozenset(
    entry.id.value
    for entry in READER_SAFETY_FORMATS.values()
    if entry.morphology == ReaderSafetyMorphology.COMIC
)
COMIC_ARCHIVE_FORMATS = frozenset(
    entry.id.value
    for entry in READER_SAFETY_FORMATS.values()
    if entry.id.value in COMIC_FORMATS and entry.extension
)
COMIC_ARCHIVE_EXTENSIONS = frozenset(
    entry.extension
    for entry in READER_SAFETY_FORMATS.values()
    if entry.id.value in COMIC_ARCHIVE_FORMATS and entry.extension
)
