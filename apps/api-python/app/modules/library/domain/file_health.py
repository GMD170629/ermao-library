"""Conservative findings for an indexed original, without guessing reading quality."""

from typing import Literal

FileProblem = Literal[
    "missing",
    "root",
    "unavailable",
    "changed",
    "empty",
    "archive",
    "pdf",
    "mobi",
    "blank",
    "encoding",
]


def text_problem(text: str, *, complete: bool) -> FileProblem | None:
    if complete and not text.strip():
        return "blank"
    # Do not flag an isolated typographical replacement or an unfinished
    # character at the edge of a sample. Tabs and line breaks are legitimate.
    suspicious = sum(
        char == "\ufffd" or (ord(char) < 32 and not char.isspace()) for char in text
    )
    if suspicious >= 3 and suspicious * 50 >= len(text):
        return "encoding"
    return None
