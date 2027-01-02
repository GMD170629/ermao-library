from __future__ import annotations

import json
from pathlib import Path

import pytest

from app.modules.publications.application.ports import PublicationSource
from app.modules.publications.domain.model import (
    PublicationCorruptError,
    PublicationResourceNotFoundError,
)
from app.modules.publications.infrastructure.txt_adapter import (
    TxtPublicationAdapter,
    _decode_txt,
)


def _source(path: Path) -> PublicationSource:
    return PublicationSource(
        resource_id="txt-resource",
        asset_id="txt-asset",
        source_format="txt",
        path=str(path),
        size_bytes=path.stat().st_size,
        mtime_ms=int(path.stat().st_mtime * 1000),
        title="确定性文本",
        author="测试作者",
    )


def test_txt_decoding_matches_shared_cross_language_contract() -> None:
    fixture_path = (
        Path(__file__).resolve().parents[6]
        / "packages/reader-contracts/fixtures/txt-decoding-v2.json"
    )
    fixture = json.loads(fixture_path.read_text(encoding="utf-8"))
    assert fixture["schema"] == "ermao.txt-decoding"
    assert fixture["version"] == 2

    for case in fixture["cases"]:
        content = bytes.fromhex(case["sourceHex"])
        expected = case["expectedText"]
        assert _decode_txt(content) == expected, case["id"]


@pytest.mark.parametrize(
    ("encoded", "marker"),
    [
        ("第一章\r\n天地玄黄".encode(), "天地玄黄"),
        (b"\xef\xbb\xbf" + "第一章\r天地玄黄".encode(), "天地玄黄"),
        (b"\xff\xfe" + "第一章\n天地玄黄".encode("utf-16-le"), "天地玄黄"),
        (b"\xfe\xff" + "第一章\n天地玄黄".encode("utf-16-be"), "天地玄黄"),
        ("第一章\n天地玄黄".encode("gb18030"), "天地玄黄"),
    ],
)
def test_txt_adapter_has_fixed_encoding_and_newline_policy(
    tmp_path: Path, encoded: bytes, marker: str
) -> None:
    path = tmp_path / "book.txt"
    path.write_bytes(encoded)
    adapter = TxtPublicationAdapter(tmp_path)

    publication = adapter.open(_source(path))
    resource = adapter.read_resource(_source(path), "text/chapter-0001.xhtml")

    assert publication.revision.parser == "ermao-chapters:1"
    assert publication.revision.normalization == "shuku-txt-publication-v4"
    assert publication.reading_order[0].href == "text/chapter-0001.xhtml"
    assert publication.toc[0].href == ("text/chapter-0001.xhtml#heading-000001")
    assert marker in resource.content.decode("utf-8")
    assert "\r" not in resource.content.decode("utf-8")
    assert b"\x00" not in resource.content
    assert path.read_bytes() == encoded


@pytest.mark.parametrize(
    "content, expected",
    [
        (b"A\xffB", "A�B"),
        (b"\xef\xbb\xbfA\xffB", "A�B"),
        (b"\xff\xfeA\x00\x00\xd8B\x00", "A�B"),
    ],
)
def test_txt_publication_keeps_normal_text_and_original_bytes(
    tmp_path, content, expected
):
    path = tmp_path / "damaged.txt"
    path.write_bytes(content)
    adapter = TxtPublicationAdapter(tmp_path)
    try:
        source = _source(path)
        publication = adapter.open(source)
        chapter = adapter.read_resource(source, publication.reading_order[0].href)
        assert expected in chapter.content.decode("utf-8")
        assert path.read_bytes() == content
    finally:
        adapter.close()


def test_txt_adapter_golden_chapters_hrefs_and_dom_ids_are_stable(
    tmp_path: Path,
) -> None:
    path = tmp_path / "golden.txt"
    path.write_text(
        "序言第一行\r\n\r\n第一章 开端\r天地 & <宇宙>  \n第二行\u2028"
        "Chapter II: Finale\n终章",
        encoding="utf-8",
    )
    source = _source(path)
    adapter = TxtPublicationAdapter(tmp_path)

    first = adapter.open(source)
    second = adapter.open(source)

    assert first == second
    assert [link.href for link in first.reading_order] == [
        "text/frontmatter.xhtml",
        "text/chapter-0001.xhtml",
        "text/chapter-0002.xhtml",
    ]
    assert [entry.title for entry in first.toc] == [
        "第一章 开端",
        "Chapter II: Finale",
    ]
    assert [entry.href for entry in first.toc] == [
        "text/chapter-0001.xhtml#heading-000001",
        "text/chapter-0002.xhtml#heading-000001",
    ]
    first_xhtml = adapter.read_resource(source, first.reading_order[0].href).content
    second_xhtml = adapter.read_resource(source, first.reading_order[1].href).content
    assert 'id="heading-000001"' in first_xhtml.decode()
    assert 'id="block-000001"' in first_xhtml.decode()
    assert 'id="heading-000001"' in second_xhtml.decode()
    assert 'id="block-000001"' in second_xhtml.decode()
    assert "天地 &amp; &lt;宇宙&gt;" in second_xhtml.decode()
    assert "&gt;  <br/>第二行" in second_xhtml.decode()


def test_repeated_printed_contents_are_not_body_chapters(tmp_path: Path) -> None:
    path = tmp_path / "printed-contents.txt"
    labels = [f"CHAPTER {number}. Entry {number}" for number in range(1, 13)]
    text = "Preface\nContents\n\n" + "\n".join(labels) + "\n\n"
    text += "\n\n".join(
        f"{label}\nBody paragraph {number}." for number, label in enumerate(labels)
    )
    path.write_text(text, encoding="utf-8")
    adapter = TxtPublicationAdapter(tmp_path)
    source = _source(path)
    publication = adapter.open(source)
    assert [entry.title for entry in publication.toc] == labels
    assert [entry.navigation_key for entry in publication.toc] == [
        f"chapter-{index}" for index in range(12)
    ]
    assert publication.reading_order[0].href == "text/frontmatter.xhtml"
    assert (
        "Contents"
        in adapter.read_resource(source, "text/frontmatter.xhtml").content.decode()
    )
    for index, entry in enumerate(publication.toc):
        assert entry.href is not None
        href, _, fragment = entry.href.partition("#")
        markup = adapter.read_resource(source, href).content.decode()
        assert f'id="{fragment}"' in markup
        assert f"Body paragraph {index}." in markup
    assert path.read_text(encoding="utf-8") == text


def test_txt_adapter_preserves_nul_and_rejects_unindexed_resources(
    tmp_path: Path,
) -> None:
    path = tmp_path / "binary.txt"
    path.write_bytes(b"valid\x00binary")
    adapter = TxtPublicationAdapter(tmp_path)

    publication = adapter.open(_source(path))
    assert publication.toc == ()
    chapter = adapter.read_resource(_source(path), "text/body.xhtml")
    assert b"valid\x00binary" in chapter.content
    assert path.read_bytes() == b"valid\x00binary"

    path.write_text("正文", encoding="utf-8")
    source = _source(path)
    with pytest.raises(PublicationResourceNotFoundError):
        adapter.read_resource(source, "../secret")
    with pytest.raises(PublicationResourceNotFoundError):
        adapter.read_resource(source, "text/not-indexed.xhtml")


@pytest.mark.parametrize(
    ("encoded", "code"),
    [
        (b" \r\n\t", "PUBLICATION_TXT_EMPTY"),
    ],
)
def test_txt_parser_failures_have_stable_codes_without_changing_the_source(
    tmp_path: Path, encoded: bytes, code: str
) -> None:
    path = tmp_path / "invalid.txt"
    path.write_bytes(encoded)
    adapter = TxtPublicationAdapter(tmp_path)
    try:
        with pytest.raises(PublicationCorruptError) as caught:
            adapter.open(_source(path))

        assert caught.value.code == code
        assert path.read_bytes() == encoded
    finally:
        adapter.close()


def test_txt_decoding_accepts_more_than_former_64_mib_limit() -> None:
    content = b"x" * (64 * 1024 * 1024 + 1)
    assert len(_decode_txt(content)) == len(content)


def test_txt_navigation_opens_source_above_former_snapshot_gate(tmp_path: Path) -> None:
    path = tmp_path / "large.txt"
    path.write_bytes(b"Chapter 1\n" + b"Readable text " * (1_200_000))
    assert path.stat().st_size > 16 * 1024 * 1024
    adapter = TxtPublicationAdapter(tmp_path)
    publication = adapter.open(_source(path))
    assert len(publication.toc) == 1
    assert publication.toc[0].title == "Chapter 1"
    adapter.close()
