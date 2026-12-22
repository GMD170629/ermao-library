"""Bounded checks never follow aliases or interpret missing mounts as deletions."""

import os
from dataclasses import replace
from zipfile import ZipFile

import pytest

from app.modules.library.application.admin_health import IndexedFile
from app.modules.library.infrastructure.file_health import inspect_file


def _file(root, name="book.txt", content=b"text"):
    path = root / name
    path.write_bytes(content)
    return IndexedFile(
        "n",
        str(root),
        name,
        "Book",
        "Library",
        "b",
        len(content),
        path.stat().st_mtime_ns,
    )


@pytest.mark.parametrize(
    ("name", "content", "expected"),
    [
        ("empty.txt", b"", "empty"),
        ("blank.txt", b"\t\n   \r", "blank"),
        ("opaque.txt", b"\x00test" * 25, "encoding"),
        ("text.txt", "第一章 阅读测试".encode("gb18030"), None),
        ("text.txt", "第一章 阅读测试".encode("utf-16"), None),
        ("text.txt", b"a" * (64 * 1024 - 1) + "海".encode() + b"\x00" * 8192, None),
        ("preface.txt", b" " * (64 * 1024) + b"text", None),
        ("doc.PDF", b"%PDF-1.4\n%%EOF\n", None),
        ("doc.pdf", b"%PDF-1.4\ncut", "pdf"),
        ("doc.pdf", b"missing header %%EOF", "pdf"),
        ("vol.cbz", b"not a zip", "archive"),
        ("paper.epub", b"PK\x03\x04truncated", "archive"),
        ("book.mobi", b"not a book", "mobi"),
        ("book.azw3", b"." * 60 + b"BOOKMOBI" + b"." * 80, None),
        ("book.mobi", b"." * 60 + b"TEXtREAd" + b"." * 80, None),
        ("audio.m4b", b"opaque", None),
    ],
)
def test_samples(tmp_path, name, content, expected):
    assert inspect_file(_file(tmp_path, name, content)) == expected


def test_valid_container_does_not_extract_members(tmp_path):
    file = _file(tmp_path, "book.epub")
    path = tmp_path / file.path
    with ZipFile(path, "w") as archive:
        archive.writestr("content/page.xhtml", "text")
        archive.comment = b"x" * 65535
    assert (
        inspect_file(
            replace(file, size=path.stat().st_size, mtime_ns=path.stat().st_mtime_ns)
        )
        is None
    )
    assert [p.name for p in tmp_path.iterdir()] == [file.path]


def test_changed_missing_empty_and_unmounted_are_distinct(tmp_path):
    file = _file(tmp_path)
    assert inspect_file(file) is None
    assert inspect_file(replace(file, size=1)) == "changed"
    assert inspect_file(replace(file, mtime_ns=1)) == "changed"
    assert inspect_file(replace(file, path="missing.txt")) == "missing"
    assert inspect_file(replace(file, path="elsewhere/missing.txt")) == "missing"
    assert inspect_file(replace(file, root=str(tmp_path / "offline"))) == "root"
    (tmp_path / "empty").mkdir()
    assert inspect_file(replace(file, root=str(tmp_path / "empty"))) == "root"
    assert inspect_file(replace(file, path="empty")) == "unavailable"


@pytest.mark.skipif(os.name == "nt", reason="symlink creation requires a Windows grant")
def test_rejects_traversal_symlinks_and_non_regular_sources(tmp_path):
    root = tmp_path / "root"
    root.mkdir()
    file = _file(root)
    (tmp_path / "secret.txt").write_bytes(b"")
    (root / "alias.txt").symlink_to(tmp_path / "secret.txt")
    (root / "elsewhere").symlink_to(tmp_path, target_is_directory=True)
    (tmp_path / "alias-root").symlink_to(root, target_is_directory=True)
    os.mkfifo(root / "pipe")
    for name in (
        "../secret.txt",
        "alias.txt",
        "elsewhere/secret.txt",
        str(tmp_path / "secret.txt"),
        "a\\b",
        "pipe",
    ):
        assert inspect_file(replace(file, path=name)) == "unavailable"
    assert inspect_file(replace(file, root=str(tmp_path / "alias-root"))) == "root"
