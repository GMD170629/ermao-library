"""Real VOLUMES import coverage for Book/Resource metadata ownership."""

from __future__ import annotations

import json
from datetime import timedelta
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile

import pytest
from PIL import Image
from sqlalchemy import select
from sqlalchemy.orm import Session

from app.bootstrap.readable_resource_pipeline import (
    build_readable_resource_pipeline,
    build_readable_resource_worker,
)
from app.core.config import Settings
from app.db.bootstrap import bootstrap_database
from app.db.sqlite import create_sqlite_engine
from app.models.library import Library
from app.models.organize import OrganizePolicy
from app.modules.imports.application.readable_resource.continue_import import (
    ContinueLibraryImport,
)
from app.modules.imports.infrastructure.readable_resource_import_schema import (
    LibraryImportTask,
)
from app.modules.library.infrastructure.imported_book_metadata import (
    SqlAlchemyImportedBookMetadata,
)
from app.modules.library.infrastructure.readable_resource_schema import (
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibrarySourceNode,
)


def _png(color: tuple[int, int, int]) -> bytes:
    output = BytesIO()
    Image.new("RGB", (2, 3), color=color).save(output, format="PNG")
    return output.getvalue()


def _write_epub(
    path: Path,
    *,
    title: str,
    author: str,
    cover: bytes,
    series_name: str | None = None,
) -> None:
    series_metadata = (
        f'<meta property="belongs-to-collection" id="series">{series_name}</meta>'
        '<meta property="collection-type" refines="#series">series</meta>'
        '<meta property="group-position" refines="#series">1</meta>'
        if series_name
        else ""
    )
    with ZipFile(path, "w") as archive:
        archive.writestr(
            "META-INF/container.xml",
            '<container><rootfiles><rootfile full-path="OPS/book.opf"/>'
            "</rootfiles></container>",
        )
        archive.writestr(
            "OPS/book.opf",
            f"""<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata>
            <dc:title>{title}</dc:title><dc:creator>{author}</dc:creator>
            {series_metadata}
            <meta name="cover" content="cover-image"/></metadata>
            <manifest><item id="cover-image" href="cover.png"
            media-type="image/png"/></manifest></package>""",
        )
        archive.writestr("OPS/cover.png", cover)


@pytest.mark.parametrize("mode", ["FLAT", "VOLUMES"])
@pytest.mark.parametrize("title", ["第一章 樱花时节", "春之歌 Vol.1", "春之歌"])
def test_epub_book_title_respects_organization_mode(
    tmp_path: Path, mode: str, title: str
) -> None:
    from datetime import UTC, datetime

    from app.modules.imports.application.readable_resource.book_work import BookWork

    settings = Settings(storage_root=str(tmp_path / "storage"))
    root = tmp_path / "library"
    folder = root / "Unrelated folder"
    folder.mkdir(parents=True)
    _write_epub(
        folder / "different-filename.epub",
        title=title,
        author="Author",
        cover=_png((1, 2, 3)),
        series_name="春之歌",
    )
    engine = create_sqlite_engine(settings.database_path)
    try:
        bootstrap_database(engine, settings)
        with Session(engine) as db:
            db.add(
                Library(
                    id="lib",
                    name="Library",
                    root_path=str(root),
                    organization_mode=mode,
                    min_file_size_bytes=0,
                )
            )
            db.commit()
            pipeline = build_readable_resource_pipeline(db, settings)
            pipeline.continue_import.execute(ContinueLibraryImport("lib"))
            worker = build_readable_resource_worker(pipeline)
            for _ in range(10):
                if worker.process_once() == "idle":
                    break
            metadata = db.scalar(select(LibraryBookMetadata))
            assert metadata is not None
            expected_title = title if mode == "FLAT" else "春之歌"
            assert metadata.title == expected_title
            assert metadata.series_name == "春之歌"
            assert metadata.series_index == 1

            # Re-identification uses persisted observations, without reimporting.
            metadata.title = "Previous title"
            pipeline.queue.request_book_work(
                book_id=metadata.book_id,
                work=BookWork(identify=True),
                requested_at=datetime.now(UTC),
            )
            db.commit()
            assert worker.process_once() == "book"
            db.refresh(metadata)
            assert metadata.title == expected_title
            assert metadata.series_name == "春之歌"
    finally:
        engine.dispose()


@pytest.mark.parametrize(
    "import_order",
    (("01.epub", "02.epub"), ("02.epub", "01.epub")),
)
@pytest.mark.parametrize("first_cover", ("valid", "empty", "missing", "invalid"))
def test_real_volumes_import_keeps_book_stable_and_resource_covers_distinct(
    tmp_path: Path,
    import_order: tuple[str, str],
    first_cover: str,
) -> None:
    from datetime import UTC, datetime

    from sqlalchemy import delete

    from app.modules.imports.application.readable_resource.book_work import BookWork

    settings = Settings(storage_root=str(tmp_path / "storage"))
    engine = create_sqlite_engine(settings.database_path)
    root = tmp_path / "library"
    series = root / "Series"
    series.mkdir(parents=True)
    covers = {
        "01.epub": _png((220, 20, 20)),
        "02.epub": _png((20, 20, 220)),
    }
    _write_epub(
        series / "01.epub",
        title="Embedded One",
        author="File Author One",
        cover=covers["01.epub"],
    )
    _write_epub(
        series / "02.epub",
        title="Embedded Two",
        author="File Author Two",
        cover=covers["02.epub"],
    )
    try:
        bootstrap_database(engine, settings)
        with Session(engine) as db:
            db.add(
                Library(
                    id="lib-1",
                    name="Volumes",
                    root_path=str(root),
                    organization_mode="VOLUMES",
                    min_file_size_bytes=0,
                )
            )
            db.commit()
            pipeline = build_readable_resource_pipeline(db, settings)
            pipeline.continue_import.execute(ContinueLibraryImport("lib-1"))
            worker = build_readable_resource_worker(pipeline)
            assert worker.process_once() == "scan"
            book = db.scalar(select(LibraryBook))
            assert book is not None
            resources = db.execute(
                select(LibraryReadableResource, LibrarySourceNode.name)
                .join(
                    LibrarySourceNode,
                    LibrarySourceNode.id == LibraryReadableResource.source_node_id,
                )
                .order_by(LibrarySourceNode.name)
            ).all()
            resource_ids = {name: resource.id for resource, name in resources}
            assert set(resource_ids) == {"01.epub", "02.epub"}

            # Replace the scan's aggregate request with sequential Book work so both
            # resource orders exercise the single worker path.
            db.execute(
                delete(LibraryImportTask).where(
                    LibraryImportTask.kind == "IMPORT_BOOK",
                    LibraryImportTask.book_id == book.id,
                )
            )
            db.commit()
            for name in import_order:
                pipeline.queue.request_book_work(
                    book_id=book.id,
                    work=BookWork(resource_ids=(resource_ids[name],)),
                    requested_at=datetime.now(UTC),
                )
                db.commit()
                assert worker.process_once() == "book"
            book_task = db.scalar(
                select(LibraryImportTask).where(
                    LibraryImportTask.kind == "IMPORT_BOOK",
                    LibraryImportTask.book_id == book.id,
                )
            )
            assert book_task is not None and book_task.state == "SUCCEEDED"

            book_anchor = db.get(LibrarySourceNode, book.source_node_id)
            assert book_anchor is not None
            assert book_anchor.relative_path == "Series"
            book_metadata = db.get(LibraryBookMetadata, book.id)
            assert book_metadata is not None
            assert book_metadata.title == "Series"
            assert book_metadata.author is None
            assert book_metadata.series_name is None
            assert book_metadata.metadata_quality == 0

            resources = db.execute(
                select(
                    LibraryReadableResource,
                    LibraryReadableResourceMetadata,
                    LibrarySourceNode.name,
                )
                .join(
                    LibraryReadableResourceMetadata,
                    LibraryReadableResourceMetadata.resource_id
                    == LibraryReadableResource.id,
                )
                .join(
                    LibrarySourceNode,
                    LibrarySourceNode.id == LibraryReadableResource.source_node_id,
                )
            ).all()
            by_name = {
                name: (resource, metadata) for resource, metadata, name in resources
            }
            assert set(by_name) == {"01.epub", "02.epub"}
            assert by_name["01.epub"][1].title == "Embedded One"
            assert by_name["02.epub"][1].title == "Embedded Two"

            stored_paths = {
                name: metadata.cover_path
                for name, (_resource, metadata) in by_name.items()
            }
            assert stored_paths["01.epub"] != stored_paths["02.epub"]
            for name, stored_path in stored_paths.items():
                assert stored_path is not None
                assert stored_path.startswith("covers/resources/")
                assert (
                    settings.resolved_storage_root / stored_path
                ).read_bytes() == covers[name]
            first_metadata = by_name["01.epub"][1]
            if first_cover == "empty":
                first_metadata.cover_path = None
            elif first_cover == "missing":
                (settings.resolved_storage_root / first_metadata.cover_path).unlink()
            elif first_cover == "invalid":
                (
                    settings.resolved_storage_root / first_metadata.cover_path
                ).write_bytes(b"not an image")
            db.commit()
            pipeline.queue.request_book_work(
                book_id=book.id,
                work=BookWork(identify=True),
                requested_at=datetime.now(UTC),
            )
            db.commit()
            assert worker.process_once() == "book"
            db.expire_all()
            assert book_metadata.metadata_state == "COMPLETED"
            assert book_metadata.title == "Series"
            assert book_metadata.author is None
            if first_cover == "valid":
                assert book_metadata.cover_path
                assert (
                    settings.resolved_storage_root / book_metadata.cover_path
                ).read_bytes() == covers["01.epub"]
            else:
                assert book_metadata.cover_path is None
                assert book_metadata.cover_status == "PENDING"

            assert worker.process_once() == "idle"

    finally:
        engine.dispose()


@pytest.mark.parametrize("count,path_first", ((1, False), (1, True), (2, False)))
def test_completed_book_uses_configured_priority_and_counts_failed_volumes(
    tmp_path: Path, count: int, path_first: bool
) -> None:
    settings = Settings(storage_root=str(tmp_path / "storage"))
    engine = create_sqlite_engine(settings.database_path)
    root = tmp_path / "library"
    folder = root / "Path Title - Path Author"
    folder.mkdir(parents=True)
    _write_epub(
        folder / "one.epub",
        title="Embedded Title",
        author="Embedded Author",
        cover=_png((1, 2, 3)),
    )
    if count == 2:
        (folder / "two.epub").write_bytes(b"invalid epub")
    try:
        bootstrap_database(engine, settings)
        with Session(engine) as db:
            db.add(
                Library(
                    id="lib",
                    name="Library",
                    root_path=str(root),
                    organization_mode="VOLUMES",
                    min_file_size_bytes=0,
                )
            )
            if path_first:
                policy = db.get(OrganizePolicy, "default")
                if policy is None:
                    policy = OrganizePolicy(id="default")
                    db.add(policy)
                policy.local_metadata_priority_json = json.dumps(
                    ["PATH", "EMBEDDED", "SIDECAR_OPF"]
                )
            db.commit()
            pipeline = build_readable_resource_pipeline(db, settings)
            pipeline.continue_import.execute(ContinueLibraryImport("lib"))
            worker = build_readable_resource_worker(pipeline)
            assert worker.process_once() == "scan"
            if count == 2:
                (folder / "two.epub").unlink()
            outcomes = []
            for _ in range(10):
                outcome = worker.process_once()
                if outcome == "idle":
                    break
                outcomes.append(outcome)
            metadata = db.scalar(select(LibraryBookMetadata))
            assert metadata is not None
            if count == 2:
                # A missing volume fails this execution, while identification
                # from the valid imported volume remains committed (ADR 0029).
                assert "failed" in outcomes
                assert metadata.metadata_state == "COMPLETED"
                assert not metadata.metadata_pending
                assert metadata.title == "Path Title"
                task = db.scalar(
                    select(LibraryImportTask).where(
                        LibraryImportTask.kind == "IMPORT_BOOK",
                        LibraryImportTask.book_id == metadata.book_id,
                    )
                )
                assert task is not None
                assert task.state != "SUCCEEDED"
                assert task.error_summary == "source file is not a regular file"
            else:
                assert metadata.metadata_state == "COMPLETED"
                expected = "Path" if path_first else "Embedded"
                assert metadata.title == expected + " Title"
                assert metadata.author == expected + " Author"

            metadata.metadata_pending = True
            metadata.protected_fields = '["author"]'
            metadata.author = None
            db.commit()
            book = db.scalar(select(LibraryBook))
            assert book is not None
            repository = SqlAlchemyImportedBookMetadata(
                db,
                lambda source, directory: None,
                lambda book_id: True,
                lambda value: None,
                lambda endpoint, cover_path, **kwargs: "",
            )
            snapshot = repository.load(book.source_node_id)
            db.commit()
            assert snapshot is not None
            result = repository.inspect(snapshot)
            assert repository.still_current(snapshot)
            repository.apply(snapshot, result, None)
            db.commit()
            assert metadata.author is None

            metadata.metadata_pending = True
            db.commit()
            snapshot = repository.load(book.source_node_id)
            db.commit()
            assert snapshot is not None and snapshot.metadata_updated_at is not None
            metadata.author = "User changed again"
            metadata.updated_at = snapshot.metadata_updated_at + timedelta(seconds=1)
            db.commit()
            assert not repository.still_current(snapshot)
    finally:
        engine.dispose()


def test_multi_volume_comic_identifies_bracketed_directory_title_and_author(
    tmp_path: Path,
) -> None:
    settings = Settings(storage_root=str(tmp_path / "storage"))
    engine = create_sqlite_engine(settings.database_path)
    root = tmp_path / "library"
    folder = root / "[在超市后门吸烟的二人][地主][Vol.01-Vol.07][东立][电子版]"
    folder.mkdir(parents=True)
    for index in (1, 7):
        with ZipFile(folder / f"Vol.{index:02d}.cbz", "w") as archive:
            archive.writestr("001.png", _png((1, 2, 3)))
    try:
        bootstrap_database(engine, settings)
        with Session(engine) as db:
            db.add(
                Library(
                    id="lib",
                    name="Library",
                    root_path=str(root),
                    organization_mode="VOLUMES",
                    min_file_size_bytes=0,
                )
            )
            db.commit()
            pipeline = build_readable_resource_pipeline(db, settings)
            pipeline.continue_import.execute(ContinueLibraryImport("lib"))
            worker = build_readable_resource_worker(pipeline)
            outcomes = []
            for _ in range(10):
                outcome = worker.process_once()
                if outcome == "idle":
                    break
                outcomes.append(outcome)
            assert outcomes.count("book") == 1
            metadata = db.scalar(select(LibraryBookMetadata))
            assert metadata is not None
            assert metadata.metadata_state == "COMPLETED"
            assert metadata.title == "在超市后门吸烟的二人"
            assert metadata.author == "地主"
    finally:
        engine.dispose()


@pytest.mark.parametrize("entry", ("new", "recognize", "retry"))
def test_online_lookup_is_independent_and_uses_current_local_candidates(
    tmp_path, entry, monkeypatch
):
    from app.models import MetadataLookupTask
    from app.models.organize import OrganizeJob
    from app.services import metadata_lookup_queue as lookup
    from app.services.organize_scheduler import (
        create_organize_run,
        recognize_organize_job,
        retry_organize_job,
    )

    settings = Settings(storage_root=str(tmp_path / "storage"))
    root = tmp_path / "library"
    root.mkdir()
    book_path = root / "Path Title - Path Author.epub"
    red, blue = _png((255, 0, 0)), _png((0, 0, 255))
    _write_epub(book_path, title="Embedded Title", author="", cover=red)
    (root / "cover.png").write_bytes(blue)

    def write_opf(title=""):
        book_path.with_suffix(".opf").write_text(
            '<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata>'
            f"<dc:title>{title}</dc:title><dc:description>Sidecar description</dc:description>"
            '<meta name="cover" content="cover"/></metadata><manifest>'
            '<item id="cover" href="cover.png" media-type="image/png"/></manifest></package>'
        )

    write_opf()
    engine = create_sqlite_engine(settings.database_path)
    try:
        bootstrap_database(engine, settings)
        with Session(engine) as db:
            db.add(
                Library(
                    id="lib",
                    name="Library",
                    root_path=str(root),
                    organization_mode="FLAT",
                    min_file_size_bytes=0,
                )
            )
            policy = db.get(OrganizePolicy, "default")
            if policy is None:
                policy = OrganizePolicy(id="default")
                db.add(policy)
            policy.local_metadata_priority_json = json.dumps(
                ["EMBEDDED", "SIDECAR_OPF", "PATH"]
            )
            db.commit()
            pipeline = build_readable_resource_pipeline(db, settings)
            pipeline.continue_import.execute(ContinueLibraryImport("lib"))
            worker = build_readable_resource_worker(pipeline)
            for _ in range(10):
                if worker.process_once() == "idle":
                    break
            metadata = db.scalar(select(LibraryBookMetadata))
            assert metadata.title == "Embedded Title"
            assert metadata.author == "Path Author"
            assert metadata.description == "Sidecar description"
            assert (
                settings.resolved_storage_root / metadata.cover_path
            ).read_bytes() == red
            book_id = metadata.book_id
            create_organize_run(db, book_ids=[book_id])
            if entry != "new":
                job_id = db.scalar(select(OrganizeJob.id))
                (
                    recognize_organize_job
                    if entry == "recognize"
                    else retry_organize_job
                )(db, job_id)
            task_id = db.scalar(select(MetadataLookupTask.id))
            claimed = lookup.claim_next_metadata_lookup_task(db, owner_id="test")
            assert claimed is not None
            db.expire_all()
            assert db.get(MetadataLookupTask, task_id).attempts == 0
            policy = db.get(OrganizePolicy, "default")
            policy.local_metadata_priority_json = json.dumps(
                ["SIDECAR_OPF", "EMBEDDED", "PATH"]
            )
            write_opf("Updated OPF Title")
            db.commit()
            # Local refresh can finish independently of the claimed lookup.
            assert worker.process_once() == "book"
            db.expire_all()
            metadata = db.get(LibraryBookMetadata, book_id)
            assert metadata.title == "Updated OPF Title"
            assert metadata.author == "Path Author"
            assert (
                settings.resolved_storage_root / metadata.cover_path
            ).read_bytes() == blue
            seen = []
            original = lookup.metadata_context_for_book

            def capture_context(session, identifier):
                seen.append(session.get(LibraryBookMetadata, identifier).title)
                return original(session, identifier)

            monkeypatch.setattr(lookup, "metadata_context_for_book", capture_context)
            claimed["providerOrder"] = "[]"
            assert (
                lookup.process_metadata_lookup_task(db, settings, claimed)
                == "NO_PROVIDER"
            )
            assert seen == ["Updated OPF Title"]
            db.expire_all()
            assert db.get(LibraryBookMetadata, book_id).title == "Updated OPF Title"
    finally:
        engine.dispose()


@pytest.mark.parametrize("mode", ["FLAT", "VOLUMES"])
def test_wiki_book_anchors_ignore_matching_titles(tmp_path: Path, mode: str) -> None:
    settings = Settings(storage_root=str(tmp_path / "storage"))
    root = tmp_path / "library"
    paths = ["散文集.epub", "长篇小说/01.epub", "长篇小说/下册/02.epub"]
    for path in paths:
        file = root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        _write_epub(file, title="相同书名", author="作者", cover=_png((1, 2, 3)))
    engine = create_sqlite_engine(settings.database_path)
    try:
        bootstrap_database(engine, settings)
        with Session(engine) as db:
            db.add(
                Library(
                    id="lib",
                    name="Library",
                    root_path=str(root),
                    organization_mode=mode,
                    min_file_size_bytes=0,
                )
            )
            db.commit()
            pipeline = build_readable_resource_pipeline(db, settings)
            worker = build_readable_resource_worker(pipeline)
            before = None
            for _ in range(2):
                pipeline.continue_import.execute(ContinueLibraryImport("lib"))
                for _step in range(30):
                    if worker.process_once() == "idle":
                        break
                anchors = dict(
                    db.execute(
                        select(LibrarySourceNode.relative_path, LibraryBook.id).join(
                            LibraryBook,
                            LibraryBook.source_node_id == LibrarySourceNode.id,
                        )
                    ).all()
                )
                resources = dict(
                    db.execute(
                        select(
                            LibrarySourceNode.relative_path,
                            LibraryReadableResource.book_id,
                        ).join(
                            LibraryReadableResource,
                            LibraryReadableResource.source_node_id
                            == LibrarySourceNode.id,
                        )
                    ).all()
                )
                assert set(anchors) == (
                    set(paths) if mode == "FLAT" else {paths[0], "长篇小说"}
                )
                assert resources == {
                    path: anchors[path if mode == "FLAT" else path.split("/")[0]]
                    for path in paths
                }
                if before is not None:
                    assert before == anchors
                before = anchors
    finally:
        engine.dispose()


TEMPLATE = "{title}.{subtitle}[{publisher}][{year}]"


def _scan_and_finish(db: Session, settings: Settings, library_id: str) -> None:
    pipeline = build_readable_resource_pipeline(db, settings)
    pipeline.continue_import.execute(ContinueLibraryImport(library_id))
    worker = build_readable_resource_worker(pipeline)
    for _ in range(40):
        outcome = worker.process_once()
        assert outcome not in {"failed", "cancelled"}
        if outcome == "idle":
            db.expire_all()
            return
    pytest.fail("import did not finish")


def _import_catalogue_book(
    db: Session,
    settings: Settings,
    tmp_path: Path,
    mode: str = "FLAT",
) -> tuple[str, Path]:
    from app.models.import_pipeline import Source

    root = tmp_path / "lib"
    path = root / ("道诡异仙.txt" if mode == "FLAT" else "道诡异仙/01.txt")
    path.parent.mkdir(parents=True)
    path.write_text("第一章\n正文\n", encoding="utf-8")
    db.add_all(
        [
            Library(
                id="lib",
                name="Library",
                root_path=str(root),
                organization_mode=mode,
                min_file_size_bytes=0,
            ),
            OrganizePolicy(id="default", prefer_local_metadata=False),
            Source(
                id="catalogue",
                kind="metadata",
                name="Bangumi",
                provider_type="bangumi",
                enabled=True,
            ),
        ]
    )
    db.commit()
    _scan_and_finish(db, settings, "lib")
    return db.scalars(select(LibraryBook.id)).one(), path


@pytest.mark.parametrize("mode", ["FLAT", "VOLUMES"])
def test_linked_book_keeps_online_fields_on_manual_queue_and_file_rescan(
    db_session,
    test_settings,
    tmp_path,
    monkeypatch,
    mode,
):
    from app.models import MetadataLookupTask
    from app.services import metadata_lookup_queue as lookup
    from app.services.organize_scheduler import create_organize_run

    db = db_session
    book_id, path = _import_catalogue_book(db, test_settings, tmp_path, mode)
    image = _png((170, 50, 60))
    monkeypatch.setattr(
        lookup,
        "_search_provider",
        lambda *args: {
            "enabled": True,
            "candidates": [
                {
                    "id": "42",
                    "title": "道诡异仙",
                    "author": "狐尾的笔",
                    "description": "在线简介",
                    "tags": ["玄幻"],
                    "seriesName": "在线系列",
                    "coverUrl": "https://catalogue.test/42.png",
                }
            ],
        },
    )
    monkeypatch.setattr(lookup, "urlopen", lambda *args, **kwargs: BytesIO(image))
    assert (
        create_organize_run(db, trigger="SCHEDULE", book_ids=[book_id])["queuedCount"]
        == 1
    )
    assert lookup.process_next_metadata_lookup_task(db, test_settings)

    def verify_metadata():
        db.expire_all()
        current = db.get(LibraryBookMetadata, book_id)
        assert current.external_entries == [
            {"providerId": "bangumi", "externalId": "42"}
        ]
        assert (
            current.title,
            current.author,
            current.description,
            current.series_name,
        ) == (
            "道诡异仙",
            "狐尾的笔",
            "在线简介",
            "在线系列",
        )
        assert json.loads(
            lookup.load_book_facet_projections(db, (book_id,))[0].tags_source
        ) == ["玄幻"]
        assert (
            test_settings.resolved_storage_root / current.cover_path
        ).read_bytes() == image
        return current.cover_path

    first_cover = verify_metadata()

    def forbidden(*args, **kwargs):
        pytest.fail("A complete linked book should not require online lookup")

    for operation in (
        "_search_provider",
        "recognize_metadata_identity",
        "load_entry_details",
        "urlopen",
    ):
        monkeypatch.setattr(lookup, operation, forbidden)
    assert create_organize_run(db, book_ids=[book_id])["queuedCount"] == 1
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db, test_settings)
    )
    assert worker.process_once() == "book"
    assert verify_metadata() == first_cover
    assert lookup.process_next_metadata_lookup_task(db, test_settings)
    assert verify_metadata() == first_cover
    tasks = db.scalars(select(MetadataLookupTask)).all()
    assert len(tasks) == 2 and all(task.status == "COMPLETED" for task in tasks)
    assert sum(json.loads(task.applied_fields) == [] for task in tasks) == 1

    volume = db.scalars(select(LibraryReadableResourceMetadata)).one()
    volume.external_entries = [{"providerId": "audio", "externalId": "album/01"}]
    volume.description, volume.generated_fields = "分卷简介", '["description"]'
    db.commit()
    path.write_text("第一章\n正文\n第二章\n新增内容\n", encoding="utf-8")
    _scan_and_finish(db, test_settings, "lib")
    assert verify_metadata() == first_cover
    volume = db.scalars(select(LibraryReadableResourceMetadata)).one()
    assert volume.external_entries == [
        {"providerId": "audio", "externalId": "album/01"}
    ]
    assert volume.description == "分卷简介"
    assert json.loads(volume.generated_fields) == ["description"]


@pytest.mark.parametrize("series", [None, "已有系列"])
@pytest.mark.parametrize("stale_cover", [False, True])
def test_linked_book_local_refresh_fills_gaps_without_overwriting_or_locking_fields(
    db_session,
    test_settings,
    tmp_path,
    monkeypatch,
    series,
    stale_cover,
):
    from app.models import MetadataLookupTask
    from app.services import metadata_lookup_queue as lookup
    from app.services.organize_scheduler import create_organize_run

    db = db_session
    book_id, path = _import_catalogue_book(db, test_settings, tmp_path)
    metadata = db.get(LibraryBookMetadata, book_id)
    metadata.external_entries = [{"providerId": "bangumi", "externalId": "123"}]
    metadata.title, metadata.author = "已确认书名", "未知作者"
    metadata.series_name = series
    metadata.description, metadata.protected_fields = None, '["description"]'
    metadata.cover_path, metadata.cover_status = "covers/no-longer-present.png", "READY"
    if stale_cover:
        metadata.cover_path, metadata.cover_status = "covers/failed.png", "FAILED"
        stale = test_settings.resolved_storage_root / metadata.cover_path
        stale.parent.mkdir(parents=True, exist_ok=True)
        stale.write_bytes(_png((250, 250, 250)))
    db.commit()
    image = _png((60, 100, 130))
    path.with_name("new.png").write_bytes(image)
    path.with_suffix(".opf").write_text(
        '<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata>'
        "<dc:title>另一个标题</dc:title><dc:creator>狐尾的笔</dc:creator>"
        "<dc:description>不能恢复主动清空的简介</dc:description><dc:subject>玄幻</dc:subject>"
        '<meta name="cover" content="cover"/></metadata><manifest>'
        '<item id="cover" href="new.png" media-type="image/png"/></manifest></package>',
        encoding="utf-8",
    )

    details = []

    def read_entry(session, entry, gate):
        if series is not None:
            pytest.fail("Local metadata filled every available field")
        details.append(entry.external_id)
        return {
            "title": "站点书名",
            "author": "站点作者",
            "description": "站点简介",
            "seriesName": "站点系列",
            "coverUrl": "https://catalogue.test/replacement.png",
        }

    def forbidden(*args, **kwargs):
        pytest.fail(
            "A linked book with a local cover must not search or download another cover"
        )

    monkeypatch.setattr(lookup, "load_entry_details", read_entry)
    for operation in ("_search_provider", "recognize_metadata_identity", "urlopen"):
        monkeypatch.setattr(lookup, operation, forbidden)
    assert create_organize_run(db, book_ids=[book_id])["queuedCount"] == 1
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db, test_settings)
    )
    assert worker.process_once() == "book"
    db.expire_all()
    saved = db.get(LibraryBookMetadata, book_id)
    assert (saved.title, saved.author, saved.description) == (
        "已确认书名",
        "狐尾的笔",
        None,
    )
    assert json.loads(saved.protected_fields) == ["description"]
    assert saved.cover_status == "READY"
    assert json.loads(
        lookup.load_book_facet_projections(db, (book_id,))[0].tags_source
    ) == ["玄幻"]
    assert (
        test_settings.resolved_storage_root / saved.cover_path
    ).read_bytes() == image
    assert lookup.process_next_metadata_lookup_task(db, test_settings)
    task = db.scalars(select(MetadataLookupTask)).one()
    assert task.status == "COMPLETED"
    assert json.loads(task.applied_fields) == (["seriesName"] if series is None else [])
    assert details == (["123"] if series is None else [])
    final = db.get(LibraryBookMetadata, book_id)
    assert (final.title, final.author, final.description) == (
        "已确认书名",
        "狐尾的笔",
        None,
    )
    assert final.series_name == (series or "站点系列")
    assert final.cover_path == saved.cover_path


def test_retry_after_cover_failure_uses_saved_entry_but_explicit_rematch_can_rebind(
    db_session,
    test_settings,
    tmp_path,
    monkeypatch,
):
    from app.models import MetadataLookupTask
    from app.models.organize import OrganizeJob
    from app.services import metadata_lookup_queue as lookup
    from app.services.organize_scheduler import (
        create_organize_run,
        recognize_organize_job,
        retry_organize_job,
    )

    db = db_session
    book_id, _ = _import_catalogue_book(db, test_settings, tmp_path)
    worker = build_readable_resource_worker(
        build_readable_resource_pipeline(db, test_settings)
    )
    image = _png((80, 120, 160))
    requests = []

    def search(*args):
        identifier = "1" if not requests else "2"
        requests.append(("search", identifier))
        return {
            "enabled": True,
            "candidates": [
                {
                    "id": identifier,
                    "title": "道诡异仙",
                    "author": "狐尾的笔",
                    "description": f"简介{identifier}",
                    "tags": ["玄幻"],
                    "coverUrl": f"https://catalogue.test/{identifier}.png",
                }
            ],
        }

    def detail(session, entry, gate):
        requests.append(("detail", entry.external_id))
        return {
            "description": "不应写入",
            "coverUrl": "https://catalogue.test/recovered.png",
        }

    def download(request, **kwargs):
        if request.full_url == "https://catalogue.test/1.png":
            raise OSError("HTTP 418")
        return BytesIO(image)

    monkeypatch.setattr(lookup, "_search_provider", search)
    monkeypatch.setattr(lookup, "load_entry_details", detail)
    monkeypatch.setattr(lookup, "urlopen", download)
    assert (
        create_organize_run(db, trigger="SCHEDULE", book_ids=[book_id])["queuedCount"]
        == 1
    )
    assert lookup.process_next_metadata_lookup_task(db, test_settings)
    job = db.scalars(select(OrganizeJob)).one()
    job_id = job.id
    assert job.status == db.get(LibraryBook, book_id).curation_state == "FAILED"
    first = db.get(LibraryBookMetadata, book_id)
    assert first.external_entries == [{"providerId": "bangumi", "externalId": "1"}]
    assert first.description == "简介1" and first.cover_path is None

    retry_organize_job(db, job_id)
    assert worker.process_once() == "book"
    assert lookup.process_next_metadata_lookup_task(db, test_settings)
    assert requests == [("search", "1"), ("detail", "1")]
    retry = db.scalars(select(MetadataLookupTask)).one()
    assert retry.status == "COMPLETED" and json.loads(retry.applied_fields) == ["cover"]
    recovered = db.get(LibraryBookMetadata, book_id)
    assert (
        recovered.description == "简介1"
        and recovered.external_entries == first.external_entries
    )
    assert (
        test_settings.resolved_storage_root / recovered.cover_path
    ).read_bytes() == image

    recognize_organize_job(db, job_id)
    assert worker.process_once() == "book"
    assert lookup.process_next_metadata_lookup_task(db, test_settings)
    assert requests == [("search", "1"), ("detail", "1"), ("search", "2")]
    rebound = db.get(LibraryBookMetadata, book_id)
    assert rebound.external_entries == [{"providerId": "bangumi", "externalId": "2"}]
    assert rebound.description == "简介2"


def test_template_only_fills_missing_embedded_and_opf_fields(
    db_session: Session, test_settings: Settings, tmp_path: Path
) -> None:
    db = db_session
    root = tmp_path / "template"
    root.mkdir()
    (root / "变形金刚.组合金刚之战[浙江科学技术出版社][2018].txt").write_text(
        "正文", encoding="utf8"
    )
    epub = root / "文件标题.副标题[文件出版社][2018].epub"
    _write_epub(epub, title="书内标题", author="作者", cover=_png((1, 2, 3)))
    epub.with_suffix(".opf").write_text(
        '<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata>'
        "<dc:publisher>OPF 出版社</dc:publisher><dc:date>2017-05</dc:date>"
        "</metadata></package>",
        encoding="utf8",
    )
    db.add(
        Library(
            id="lib",
            name="Library",
            root_path=str(root),
            organization_mode="FLAT",
            min_file_size_bytes=0,
            filename_template=TEMPLATE,
        )
    )
    policy = db.get(OrganizePolicy, "default")
    if policy is None:
        policy = OrganizePolicy(id="default")
        db.add(policy)
    policy.local_metadata_priority_json = '["PATH","SIDECAR_OPF","EMBEDDED"]'
    db.commit()
    _scan_and_finish(db, test_settings, "lib")
    books = {m.title: m.author for m in db.scalars(select(LibraryBookMetadata))}
    assert books == {"变形金刚": None, "书内标题": "作者"}
    details = {
        m.title: (m.subtitle, m.publisher, m.published_partial)
        for m in db.scalars(select(LibraryReadableResourceMetadata))
    }
    assert details == {
        "变形金刚": ("组合金刚之战", "浙江科学技术出版社", "2018"),
        "书内标题": ("副标题", "OPF 出版社", "2017-05"),
    }


@pytest.mark.parametrize("mode", ["FLAT", "VOLUMES"])
def test_template_refresh_preserves_wiki_topology_and_user_state(
    db_session: Session, test_settings: Settings, tmp_path: Path, mode: str
) -> None:
    from datetime import UTC, datetime

    from app.models.auth import User
    from app.models.shelf import Shelf, ShelfBook
    from app.modules.library.infrastructure.readable_resource_schema import (
        LibraryResourceAsset,
    )
    from app.modules.reader.infrastructure.persistence.models import (
        ReaderResourceProgressV5,
    )

    db = db_session
    root = tmp_path / "library"
    (root / "作品" / "子目录").mkdir(parents=True)
    names = [
        "独立.一本[出版社][2018].txt",
        "作品/第一.上[甲][2019].txt",
        "作品/子目录/第二.下[乙][2020].txt",
    ]
    for name in names:
        (root / name).write_text("sample", encoding="utf8")
    comic = root / "漫画.合订[丙][2021]"
    comic.mkdir()
    for page in ("001.png", "002.png"):
        (comic / page).write_bytes(_png((1, 2, 3)))
    db.add(
        Library(
            id="lib",
            name="Library",
            root_path=str(root),
            organization_mode=mode,
            min_file_size_bytes=0,
        )
    )
    db.commit()
    _scan_and_finish(db, test_settings, "lib")

    def graph():
        return sorted(
            db.execute(
                select(
                    LibrarySourceNode.relative_path,
                    LibraryBook.id,
                    LibraryBook.source_node_id,
                    LibraryReadableResource.id,
                    LibraryResourceAsset.id,
                )
                .select_from(LibraryReadableResource)
                .join(LibraryBook, LibraryBook.id == LibraryReadableResource.book_id)
                .join(
                    LibrarySourceNode,
                    LibrarySourceNode.id == LibraryReadableResource.source_node_id,
                )
                .join(
                    LibraryResourceAsset,
                    LibraryResourceAsset.resource_id == LibraryReadableResource.id,
                )
            ).all()
        )

    initial = graph()
    assert len(initial) == 5
    assert len({row[1] for row in initial}) == (4 if mode == "FLAT" else 3)
    assert len({row[3] for row in initial}) == 4
    by_path = {row[0]: row for row in initial}
    assert (by_path[names[1]][1] == by_path[names[2]][1]) == (mode == "VOLUMES")
    _, book_id, _, resource_id, _ = by_path[names[0]]
    db.add(
        User(
            id="user",
            name="Reader",
            account="test@example.com",
            password_hash="unused",
            role="admin",
        )
    )
    db.add(Shelf(id="shelf", name="Favorite"))
    db.flush()
    db.add(ShelfBook(shelf_id="shelf", book_id=book_id))
    db.add(
        ReaderResourceProgressV5(
            id="progress",
            user_id="user",
            resource_id=resource_id,
            client_id="client",
            mutation_id="mutation",
            locator_json='{"href":"text"}',
            presentation_json="{}",
            captured_at=datetime.now(UTC),
            revision=1,
            display_percent=42,
        )
    )
    # Existing automatic enrichment is not necessarily marked as manual.
    db.get(LibraryBookMetadata, book_id).description = "历史自动简介"
    db.get(LibraryReadableResourceMetadata, resource_id).isbn = "9781234567890"
    manual = db.get(LibraryReadableResourceMetadata, by_path[names[1]][3])
    manual.subtitle = None
    manual.publisher = "手工出版社"
    manual.protected_fields = '["subtitle","publisher"]'
    db.commit()

    for template, title, subtitle in [
        (TEMPLATE, "独立", "一本"),
        ("{subtitle}.{title}[{publisher}][{year}]", "一本", "独立"),
        (None, "独立.一本", None),
    ]:
        db.get(Library, "lib").filename_template = template
        db.commit()
        _scan_and_finish(db, test_settings, "lib")
        assert graph() == initial
        assert len(db.scalars(select(LibraryBook)).all()) == (
            4 if mode == "FLAT" else 3
        )
        book = db.get(LibraryBookMetadata, book_id)
        assert book.title == title
        resource = db.get(LibraryReadableResourceMetadata, resource_id)
        assert book.description == "历史自动简介"
        assert resource.isbn == "9781234567890"
        assert resource.subtitle == subtitle
        assert book.author == (None if template else "出版社")
        assert resource.published_partial == ("2018" if template else None)
        image = db.get(LibraryReadableResourceMetadata, by_path[comic.name][3])
        assert image.published_partial == ("2021" if template else None)
        assert manual.subtitle is None and manual.publisher == "手工出版社"
        assert db.get(ShelfBook, ("shelf", book_id)) is not None
        progress = db.get(ReaderResourceProgressV5, "progress")
        assert (progress.resource_id, progress.display_percent) == (resource_id, 42)
        if mode == "VOLUMES":
            assert db.get(LibraryBookMetadata, by_path[names[1]][1]).title == "作品"
        assert (root / names[0]).read_text(encoding="utf8") == "sample"
        revision = book.processed_revision
        _scan_and_finish(db, test_settings, "lib")
        assert book.processed_revision == revision
        assert graph() == initial
