from __future__ import annotations

from pathlib import Path

import httpx
import pytest

from app.core.config import Settings
from app.modules.imports.infrastructure.uploaded_file_publication import (
    AtomicUploadedFilePublisher,
)
from app.modules.system.public import NetworkProxy
from app.services import download_executor


def _task(tmp_path: Path) -> dict[str, object]:
    return {
        "id": "download-1",
        "displayName": "Book",
        "savePath": str(tmp_path),
        "remoteRef": {"downloadUrl": "https://example.invalid/book.epub"},
    }


def test_http_download_publishes_only_after_complete_temp_write(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    monkeypatch.setattr(
        download_executor, "read_network_proxy", lambda db: NetworkProxy()
    )
    monkeypatch.setattr(
        "app.modules.download.infrastructure.http_stream.RoutedTransport",
        lambda snapshot: httpx.MockTransport(
            lambda request: httpx.Response(
                200,
                content=b"complete-book",
                headers={"content-disposition": 'attachment; filename="book.epub"'},
            )
        ),
    )
    publish_new = AtomicUploadedFilePublisher._publish_new
    observed_temporary: list[Path] = []

    def observe_publication(source: Path, target: Path) -> None:
        source_path = Path(source)
        target_path = Path(target)
        assert source_path.name.endswith(".part")
        assert source_path.read_bytes() == b"complete-book"
        assert not target_path.exists()
        observed_temporary.append(source_path)
        publish_new(source_path, target_path)

    monkeypatch.setattr(
        AtomicUploadedFilePublisher, "_publish_new", staticmethod(observe_publication)
    )

    published = download_executor.execute_http_download(
        Settings(storage_root=str(tmp_path / "storage")),
        _task(tmp_path),
    )

    assert published.read_bytes() == b"complete-book"
    assert observed_temporary
    assert list(tmp_path.glob("*.part")) == []


def test_text_receipt_publish_failure_leaves_no_final_or_part_file(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    def fail_replace(_source: str | Path, _target: str | Path) -> None:
        raise OSError("publish failed")

    monkeypatch.setattr(download_executor.os, "replace", fail_replace)

    with pytest.raises(OSError, match="publish failed"):
        download_executor.execute_blackhole(
            Settings(storage_root=str(tmp_path / "storage")),
            _task(tmp_path),
        )

    assert list(tmp_path.iterdir()) == []
