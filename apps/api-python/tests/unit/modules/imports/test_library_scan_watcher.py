from pathlib import Path
from threading import Event
from time import monotonic, sleep

import pytest
from watchdog.events import (
    DirCreatedEvent,
    FileCreatedEvent,
    FileDeletedEvent,
    FileModifiedEvent,
    FileMovedEvent,
)

from app.modules.imports.domain.scan_policy import ScanScope
from app.modules.imports.infrastructure.library_scan_watcher import (
    LibraryEventBuffer,
    LibraryScanWatcher,
    WatchedLibrary,
    _LibraryEventHandler,
)


def _wait_until_ready(buffer: LibraryEventBuffer, timeout: float = 3.0) -> bool:
    deadline = monotonic() + timeout
    while monotonic() < deadline:
        if buffer.ready():
            return True
        sleep(0.02)
    return False


def _reconcile(watcher, libraries, *, enabled=True):
    deadline = monotonic() + 3
    while monotonic() < deadline:
        result = watcher.reconcile(libraries, enabled=enabled)
        if result is not None:
            return result
        sleep(0.01)
    pytest.fail("watch registration did not finish")


def test_event_buffer_coalesces_without_acknowledging_newer_events() -> None:
    buffer = LibraryEventBuffer(quiet_seconds=5)
    buffer.mark_changed("library", (ScanScope("a"),), observed_at=10)
    first = buffer.ready(observed_at=20)[0]
    buffer.mark_changed("library", (ScanScope("b"),), observed_at=14)
    buffer.acknowledge("library", first.version)
    assert buffer.ready(observed_at=18) == ()
    pending = buffer.ready(observed_at=19)[0]
    assert pending.scopes == (ScanScope("a"), ScanScope("b"))
    buffer.acknowledge("library", pending.version)
    assert buffer.ready(observed_at=20) == ()


def test_real_watcher_reports_create_and_existing_file_modify(
    tmp_path: Path,
) -> None:
    existing = tmp_path / "existing.epub"
    existing.write_bytes(b"before")
    buffer = LibraryEventBuffer(quiet_seconds=0.1)
    watcher = LibraryScanWatcher(buffer)
    try:
        _reconcile(watcher, (WatchedLibrary("library", tmp_path.resolve()),))
        existing.write_bytes(b"after")
        assert _wait_until_ready(buffer)
        pending = buffer.ready()[0]
        buffer.acknowledge(pending.library_id, pending.version)
        (tmp_path / "new.epub").write_bytes(b"book")
        assert _wait_until_ready(buffer)
    finally:
        watcher.shutdown()


def test_changing_roots_keeps_existing_recursive_watch(tmp_path: Path) -> None:
    first = WatchedLibrary("first", tmp_path / "a")
    second = WatchedLibrary("second", tmp_path / "b")
    alias = WatchedLibrary("alias", first.root_path)
    first.root_path.mkdir()
    second.root_path.mkdir()
    buffer = LibraryEventBuffer(quiet_seconds=0.1)
    watcher = LibraryScanWatcher(buffer)
    try:
        assert _reconcile(watcher, (first,))
        observer = watcher._observer
        assert observer is not None
        (emitter,) = observer.emitters
        assert _reconcile(watcher, (first, alias, second))
        assert not _reconcile(watcher, (second, alias, first))
        assert _reconcile(watcher, (first,))
        assert watcher._observer is observer and observer.emitters == {emitter}
        (first.root_path / "new.epub").write_bytes(b"book")
        assert _wait_until_ready(buffer)
        assert [event.library_id for event in buffer.ready()] == ["first"]
        assert _reconcile(watcher, (first,), enabled=False)
        assert not observer.is_alive() and not emitter.is_alive()
    finally:
        watcher.shutdown()


def test_registration_does_not_block_imports_or_queue_obsolete_roots(
    tmp_path, monkeypatch
):
    watcher = LibraryScanWatcher(LibraryEventBuffer(quiet_seconds=0))
    library = WatchedLibrary("a", tmp_path)
    started, release = Event(), Event()
    installs = []
    install = watcher._install

    def slow(libraries):
        installs.append(libraries)
        started.set()
        assert release.wait(3)
        return install(libraries)

    monkeypatch.setattr(watcher, "_install", slow)
    try:
        assert watcher.reconcile((library,), enabled=True) is None
        assert started.wait(1)
        assert watcher.reconcile((WatchedLibrary("b", tmp_path),), enabled=True) is None
        release.set()
        assert _reconcile(watcher, (library,), enabled=False)
        assert installs == [(library,), ()]
        assert watcher._observer is None and not watcher._watches
    finally:
        release.set()
        watcher.shutdown()


def test_registration_failure_is_observed_and_retried(tmp_path, monkeypatch):
    watcher = LibraryScanWatcher(LibraryEventBuffer(quiet_seconds=0))
    library = WatchedLibrary("a", tmp_path)
    try:
        with monkeypatch.context() as patch:

            def fail(*args, **kwargs):
                raise OSError("registration failed")

            patch.setattr("watchdog.observers.api.BaseObserver.schedule", fail)
            with pytest.raises(OSError, match="registration failed"):
                _reconcile(watcher, (library,))
        assert watcher._observer is None and not watcher._watches
        assert _reconcile(watcher, (library,))
    finally:
        watcher.shutdown()


def test_stop_during_recursive_registration_releases_observer(tmp_path, monkeypatch):
    from watchdog.observers.api import BaseObserver

    watcher = LibraryScanWatcher(LibraryEventBuffer(quiet_seconds=0))
    entered, resume = Event(), Event()
    schedule = BaseObserver.schedule
    observers = []

    def register(observer, *args, **kwargs):
        observers.append(observer)
        entered.set()
        assert resume.wait(3)
        return schedule(observer, *args, **kwargs)

    monkeypatch.setattr(BaseObserver, "schedule", register)
    try:
        roots = (WatchedLibrary("a", tmp_path), WatchedLibrary("b", tmp_path))
        assert watcher.reconcile(roots, enabled=True) is None
        assert entered.wait(1)
        watcher.request_stop()
    finally:
        resume.set()
        watcher.shutdown()
    (observer,) = observers
    assert not observer.is_alive() and not observer.emitters
    assert watcher._registration is None and watcher._observer is None


def test_event_paths_cover_both_move_parents_and_new_subtrees(tmp_path: Path) -> None:
    buffer = LibraryEventBuffer(quiet_seconds=0)
    handler = _LibraryEventHandler(WatchedLibrary("library", tmp_path), buffer)
    handler.on_created(FileCreatedEvent(str(tmp_path / "a/new.epub")))
    handler.on_modified(FileModifiedEvent(str(tmp_path / "b/book.epub")))
    handler.on_deleted(FileDeletedEvent(str(tmp_path / "c/old.epub")))
    handler.on_moved(
        FileMovedEvent(str(tmp_path / "d/book.epub"), str(tmp_path / "e/book.epub"))
    )
    handler.on_created(DirCreatedEvent(str(tmp_path / "f/nested")))
    pending = buffer.ready()[0]
    assert pending.event_types == {"created", "modified", "deleted", "moved"}
    assert set(pending.scopes) == {
        ScanScope("a"),
        ScanScope("b"),
        ScanScope("c"),
        ScanScope("d"),
        ScanScope("e"),
        ScanScope("f"),
        ScanScope("f/nested", True),
    }


def test_move_out_and_move_in_only_mark_library_side(tmp_path: Path) -> None:
    buffer = LibraryEventBuffer(quiet_seconds=0)
    handler = _LibraryEventHandler(
        WatchedLibrary("library", tmp_path / "books"), buffer
    )
    handler.on_moved(
        FileMovedEvent(
            str(tmp_path / "books/a/book.epub"), str(tmp_path / "outside.epub")
        )
    )
    handler.on_moved(
        FileMovedEvent(
            str(tmp_path / "outside.epub"), str(tmp_path / "books/b/book.epub")
        )
    )
    assert buffer.ready()[0].scopes == (ScanScope("a"), ScanScope("b"))
