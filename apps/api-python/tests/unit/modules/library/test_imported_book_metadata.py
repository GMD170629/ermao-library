"""Book identification rejects stale writes and restores published artwork."""

from io import BytesIO
from pathlib import Path

import pytest
from PIL import Image

from app.contracts.publication_metadata import PublicationMetadata
from app.modules.library.application.imported_book_metadata import (
    IdentifiedBookMetadata,
    IdentifyImportedBook,
    ImportedBookSnapshot,
)
from app.modules.library.infrastructure.source_node_cover import (
    FilesystemSourceNodeCoverPublication,
)


def _png(color: str) -> bytes:
    stream = BytesIO()
    Image.new("RGB", (2, 2), color).save(stream, format="PNG")
    return stream.getvalue()


class _Repository:
    def __init__(self, snapshot: ImportedBookSnapshot, stale: bool) -> None:
        self.snapshot = snapshot
        self.stale = stale
        self.title = "Original"

    def load(
        self, source_node_id: str, *, ignore_import_activity: bool = False
    ) -> ImportedBookSnapshot:
        return self.snapshot

    def inspect(self, snapshot: ImportedBookSnapshot) -> IdentifiedBookMetadata:
        return IdentifiedBookMetadata(PublicationMetadata(title="New"), _png("blue"))

    def still_current(
        self, snapshot: ImportedBookSnapshot, *, ignore_import_activity: bool = False
    ) -> bool:
        return not self.stale

    def apply(
        self,
        snapshot: ImportedBookSnapshot,
        result: IdentifiedBookMetadata,
        cover_path: str | None,
    ) -> None:
        self.title = result.metadata.title or ""


class _UnitOfWork:
    def __init__(self, repository: _Repository, fail_commit: bool) -> None:
        self.repository = repository
        self.fail_commit = fail_commit
        self.commits = 0

    def commit(self) -> None:
        self.commits += 1
        if self.fail_commit and self.commits == 2:
            raise RuntimeError("commit failed")

    def rollback(self) -> None:
        self.repository.title = "Original"


@pytest.mark.parametrize("failure", ("stale", "publish", "commit"))
def test_failed_or_stale_identification_keeps_original_book_and_cover(
    tmp_path: Path, monkeypatch, failure: str
) -> None:
    covers = FilesystemSourceNodeCoverPublication(tmp_path)
    old = covers.prepare(source_node_id="root", content=_png("red"))
    published = covers.publish(old, previous_stored_path=None)
    covers.complete(published, previous_stored_path=None)
    snapshot = ImportedBookSnapshot(
        "book",
        "root",
        1,
        "[]",
        str(tmp_path),
        "Book",
        True,
        ("SIDECAR_OPF", "EMBEDDED", "PATH"),
        (),
        None,
        old.stored_path,
        False,
    )
    repository = _Repository(snapshot, stale=failure == "stale")
    unit_of_work = _UnitOfWork(repository, fail_commit=failure == "commit")
    if failure == "publish":
        from app.modules.library.infrastructure import source_node_cover

        replace = source_node_cover.os.replace

        def fail_temporary_publish(source, target):
            if str(source).endswith(".part"):
                raise OSError("publication failed")
            return replace(source, target)

        monkeypatch.setattr(source_node_cover.os, "replace", fail_temporary_publish)
    use_case = IdentifyImportedBook(repository, covers, unit_of_work)
    if failure == "stale":
        assert use_case.execute("root") == "stale"
    else:
        with pytest.raises((RuntimeError, OSError)):
            use_case.execute("root")
    assert repository.title == "Original"
    assert old.final_path.read_bytes() == _png("red")
    assert tuple(old.final_path.parent.iterdir()) == (old.final_path,)


@pytest.mark.parametrize("stale", [False, True])
def test_no_cover_keeps_the_task_check_and_write_in_one_transaction(tmp_path, stale):
    snapshot = ImportedBookSnapshot(
        "book",
        "root",
        1,
        "[]",
        str(tmp_path),
        "Book",
        True,
        ("SIDECAR_OPF", "EMBEDDED", "PATH"),
        (),
        None,
        None,
        False,
    )
    events = []

    class NoCoverRepository(_Repository):
        def load(self, source_node_id, *, ignore_import_activity=False):
            assert ignore_import_activity
            return self.snapshot

        def inspect(self, snapshot):
            events.append("inspect")
            return IdentifiedBookMetadata(PublicationMetadata(title="New"), None)

        def still_current(self, snapshot, *, ignore_import_activity=False):
            assert ignore_import_activity
            events.append("metadata")
            return not self.stale

        def apply(self, snapshot, result, cover_path):
            events.append("write")
            super().apply(snapshot, result, cover_path)

    class UnitOfWork(_UnitOfWork):
        def commit(self):
            events.append("commit")
            super().commit()

        def rollback(self):
            events.append("rollback")
            super().rollback()

    def current():
        events.append("task")
        return True

    repository = NoCoverRepository(snapshot, stale)
    use_case = IdentifyImportedBook(
        repository,
        FilesystemSourceNodeCoverPublication(tmp_path),
        UnitOfWork(repository, False),
    )
    outcome = use_case.execute("root", book_run_current=current)
    assert events == ["task", "commit", "inspect", "task", "metadata"] + (
        ["rollback"] if stale else ["write", "commit"]
    )
    assert outcome == ("stale" if stale else "identified")
    assert repository.title == ("Original" if stale else "New")


def test_identification_rechecks_state_after_file_publication(tmp_path):
    covers = FilesystemSourceNodeCoverPublication(tmp_path)
    old = covers.prepare(source_node_id="root", content=_png("red"))
    published = covers.publish(old, previous_stored_path=None)
    covers.complete(published, previous_stored_path=None)
    snapshot = ImportedBookSnapshot(
        "book",
        "root",
        1,
        "[]",
        str(tmp_path),
        "Book",
        True,
        ("SIDECAR_OPF", "EMBEDDED", "PATH"),
        (),
        None,
        old.stored_path,
        False,
    )

    class ChangingRepository(_Repository):
        checks = 0

        def still_current(self, snapshot, *, ignore_import_activity=False):
            self.checks += 1
            return self.checks == 1

    repository = ChangingRepository(snapshot, stale=False)
    uow = _UnitOfWork(repository, fail_commit=False)
    assert IdentifyImportedBook(repository, covers, uow).execute("root") == "stale"
    assert repository.checks == 2
    assert repository.title == "Original"
    assert old.final_path.read_bytes() == _png("red")
    assert tuple(old.final_path.parent.iterdir()) == (old.final_path,)


@pytest.mark.parametrize(
    "priority",
    [
        ("EMBEDDED", "SIDECAR_OPF", "PATH"),
        ("PATH", "SIDECAR_OPF", "EMBEDDED"),
    ],
)
@pytest.mark.parametrize("embedded_state", ["valid", "missing", "invalid"])
def test_book_cover_uses_valid_persisted_candidates(tmp_path, priority, embedded_state):
    from sqlalchemy.orm import Session

    from app.contracts.local_metadata_snapshot import LocalMetadataObservation
    from app.modules.library.infrastructure.imported_book_metadata import (
        SqlAlchemyImportedBookMetadata,
    )
    from app.modules.metadata.public import LocalMetadataCandidate

    embedded, sidecar = _png("red"), _png("blue")
    path = tmp_path / "embedded.png"
    if embedded_state != "missing":
        path.write_bytes(embedded if embedded_state == "valid" else b"broken")
    snapshot = ImportedBookSnapshot(
        "book",
        "node",
        1,
        "[]",
        str(tmp_path),
        "book.epub",
        False,
        priority,
        (
            LocalMetadataObservation(
                "EMBEDDED", PublicationMetadata(title="Embedded"), "embedded.png"
            ),
        ),
        None,
        None,
        False,
    )
    with Session() as db:
        repository = SqlAlchemyImportedBookMetadata(
            db,
            lambda source, directory: LocalMetadataCandidate(
                "SIDECAR_OPF", PublicationMetadata(), sidecar
            ),
            lambda book_id: True,
            lambda stored: tmp_path / stored if stored else None,
            lambda endpoint, stored: "/cover" if stored else "",
        )
        result = repository.inspect(snapshot)
    expected = (
        embedded if priority[0] == "EMBEDDED" and embedded_state == "valid" else sidecar
    )
    assert result.cover == expected
