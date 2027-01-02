from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime, timedelta
from io import BytesIO

import pytest
from sqlalchemy import select

from app.db.seed import seed_baseline_data
from app.models import (
    LibraryBook,
    LibraryBookMetadata,
    LibraryReadableResource,
    LibraryReadableResourceMetadata,
    LibraryResourceAsset,
    LibrarySourceNode,
    MetadataLookupTask,
)
from app.models.organize import OrganizeJob
from app.modules.organize.application.commands import InvalidOrganizeRequestError
from app.services.metadata_provider_registry import (
    enabled_metadata_provider_ids,
    update_metadata_provider_order,
)
from app.services.organize_scheduler import (
    create_organize_run,
    delete_organize_job,
    get_organize_policy,
    process_organize_schedule_tick,
    recognize_organize_job,
    update_organize_policy,
)


@pytest.mark.parametrize(
    ("payload", "expected_message", "cause_type"),
    [
        ({"scheduleMode": "UNKNOWN"}, "执行方式", None),
        ({"intervalMinutes": "invalid"}, "执行间隔格式", ValueError),
        ({"intervalMinutes": 0}, "执行间隔需在", None),
        ({"rules": []}, "识别范围配置", None),
        ({"localMetadataPriority": []}, "本地元数据识别顺序", ValueError),
        ({"nextRunAt": "invalid"}, "下次执行时间", ValueError),
    ],
)
def test_known_policy_validation_has_named_error_and_original_cause(
    db_session, payload, expected_message, cause_type
):
    with pytest.raises(InvalidOrganizeRequestError, match=expected_message) as failure:
        update_organize_policy(db_session, payload)
    assert (
        isinstance(failure.value.__cause__, cause_type)
        if cause_type
        else failure.value.__cause__ is None
    )


def test_unknown_organize_value_error_is_not_reclassified(db_session, monkeypatch):
    original = ValueError("injected unexpected policy projection invariant")

    def corrupt_projection(_db):
        raise original

    monkeypatch.setattr(
        "app.services.organize_scheduler.get_organize_policy", corrupt_projection
    )
    with pytest.raises(ValueError) as failure:
        update_organize_policy(db_session, {"enabled": False})
    assert failure.value is original
    assert not isinstance(failure.value, InvalidOrganizeRequestError)


def _node(node_id: str, path: str, *, directory: bool = False) -> LibrarySourceNode:
    return LibrarySourceNode(
        id=node_id,
        library_id="test-library",
        relative_path=path,
        path_key="v1:" + hashlib.sha256(path.encode()).hexdigest(),
        name=path.rsplit("/", 1)[-1] or node_id,
        physical_kind="DIRECTORY" if directory else "REGULAR_FILE",
        observed_size_bytes=None if directory else 1,
        observed_mtime_ns=0,
        observed_at=datetime.now(UTC),
    )


def _seed_book(
    db_session,
    book_id: str,
    *,
    created_at: datetime | None = None,
    with_resource: bool = True,
) -> tuple[LibraryBook, LibraryReadableResource | None]:
    book_node = _node(f"{book_id}-node", f"{book_id}/", directory=True)
    book = LibraryBook(
        id=book_id,
        library_id="test-library",
        source_node_id=book_node.id,
        created_at=created_at or datetime.now(UTC),
    )
    db_session.add_all([book_node, book])
    db_session.flush()
    db_session.add(
        LibraryBookMetadata(
            metadata_pending=False,
            metadata_state="COMPLETED",
            processed_revision=0,
            book_id=book.id,
            title=f"Book {book_id}",
            normalized_title=f"book {book_id}",
            author=None,
            normalized_author=None,
            cover_path=None,
        )
    )
    if not with_resource:
        db_session.commit()
        return book, None

    resource_node = _node(f"{book_id}-resource-node", f"{book_id}.epub")
    resource = LibraryReadableResource(
        id=f"{book_id}-resource",
        library_id="test-library",
        book_id=book.id,
        source_node_id=resource_node.id,
        adapter_id="epub",
        adapter_version="1",
        format="EPUB",
        enablement_state="ENABLED",
        import_state="READY",
    )
    db_session.add_all([resource_node, resource])
    db_session.flush()
    db_session.add_all(
        [
            LibraryReadableResourceMetadata(
                resource_id=resource.id,
                title=f"Book {book_id}",
            ),
            LibraryResourceAsset(
                id=f"{book_id}-asset",
                library_id="test-library",
                resource_id=resource.id,
                source_node_id=resource_node.id,
                source_node_physical_kind="REGULAR_FILE",
                role="PRIMARY",
                import_state="READY",
            ),
        ]
    )
    db_session.flush()
    db_session.commit()
    return book, resource


def test_scheduled_lookup_searches_once_then_loads_only_the_linked_cover(
    db_session,
    test_settings,
    monkeypatch,
):
    from PIL import Image

    from app.models.import_pipeline import Source
    from app.services import metadata_lookup_queue as lookup
    from app.services import organize_service

    book, _ = _seed_book(db_session, "scheduled")
    book_id = book.id
    db_session.add(
        Source(
            id="catalogue",
            kind="metadata",
            name="Bangumi",
            provider_type="bangumi",
            enabled=True,
            config='{"baseUrl":"https://catalogue.test"}',
        )
    )
    db_session.commit()
    seen = []
    cover = BytesIO()
    Image.new("RGB", (3, 4), (60, 50, 90)).save(cover, "PNG")

    def transport(request, **kwargs):
        assert not db_session.in_transaction()
        seen.append((request.get_method(), request.full_url))
        if request.full_url == "https://catalogue.test/v0/search/subjects":
            assert json.loads(request.data)["keyword"] == "Book scheduled"
            response = {
                "data": [
                    {
                        "id": 123,
                        "name": "Book scheduled",
                        "summary": "原简介",
                        "infobox": [{"key": "作者", "value": "原作者"}],
                        "tags": ["原标签"],
                    }
                ]
            }
        elif request.full_url == "https://catalogue.test/v0/subjects/123":
            response = {
                "id": 123,
                "name": "不同书名",
                "summary": "新简介",
                "infobox": [{"key": "作者", "value": "新作者"}],
                "tags": ["新标签"],
                "images": {"large": "https://catalogue.test/cover.png"},
            }
        elif request.full_url == "https://catalogue.test/cover.png":
            return BytesIO(cover.getvalue())
        else:
            pytest.fail(f"Unexpected request: {request.full_url}")
        return BytesIO(json.dumps(response).encode())

    def due_tick(minutes_ago):
        update_organize_policy(
            db_session,
            {
                "enabled": True,
                "scheduleMode": "INTERVAL",
                "autoRunOnNew": False,
                "rules": {"missingMetadata": True, "unrecognized": False},
                "preferLocalMetadata": False,
                "nextRunAt": datetime.now(UTC) - timedelta(minutes=minutes_ago),
            },
        )
        return process_organize_schedule_tick(db_session)

    monkeypatch.setattr(organize_service, "urlopen", transport)
    monkeypatch.setattr(lookup, "urlopen", transport)
    assert due_tick(3) == 1
    assert lookup.process_next_metadata_lookup_task(db_session, test_settings)
    first = db_session.get(LibraryBookMetadata, book_id)
    assert first.external_entries == [{"providerId": "bangumi", "externalId": "123"}]
    assert first.cover_path is None
    assert (first.author, first.description) == ("原作者", "原简介")

    def forbidden(*args, **kwargs):
        pytest.fail("A second scheduled run must not search or repeat identification")

    for operation in (
        "_search_provider",
        "recognize_metadata_identity",
        "match_metadata_candidates",
        "metadata_context_for_book",
        "complete_missing_metadata",
    ):
        monkeypatch.setattr(lookup, operation, forbidden)
    assert due_tick(2) == 1
    assert lookup.process_next_metadata_lookup_task(db_session, test_settings)
    assert seen == [
        ("POST", "https://catalogue.test/v0/search/subjects"),
        ("GET", "https://catalogue.test/v0/subjects/123"),
        ("GET", "https://catalogue.test/cover.png"),
    ]
    saved = db_session.get(LibraryBookMetadata, book_id)
    assert (saved.title, saved.author, saved.description, saved.series_name) == (
        "Book scheduled",
        "原作者",
        "原简介",
        "Book scheduled",
    )
    assert json.loads(
        lookup.load_book_facet_projections(db_session, (book_id,))[0].tags_source
    ) == ["原标签"]
    assert saved.external_entries == first.external_entries
    assert (
        test_settings.resolved_storage_root / saved.cover_path
    ).read_bytes() == cover.getvalue()
    tasks = db_session.scalars(select(MetadataLookupTask)).all()
    assert len(tasks) == 2 and all(task.status == "COMPLETED" for task in tasks)
    assert [
        json.loads(task.applied_fields)
        for task in tasks
        if "cover" in task.applied_fields
    ] == [["cover"]]
    assert db_session.get(LibraryBook, book_id).curation_state == "APPLIED"
    assert due_tick(1) == 0


def test_manual_organize_run_queues_book_resource_lookup_once(db_session) -> None:
    book, resource = _seed_book(db_session, "organize-book")
    assert resource is not None
    assert db_session.scalars(select(OrganizeJob)).all() == []

    run = create_organize_run(db_session, book_ids=[book.id])

    assert run["queuedCount"] == 1
    job = db_session.scalars(
        select(OrganizeJob).where(OrganizeJob.book_id == book.id)
    ).one()
    lookup = db_session.scalars(
        select(MetadataLookupTask).where(MetadataLookupTask.book_id == book.id)
    ).one()
    assert job.resource_id == resource.id
    assert lookup.resource_id == resource.id
    assert lookup.book_id == book.id


def test_empty_book_is_not_queued_until_it_has_a_readable_resource(db_session) -> None:
    book, resource = _seed_book(db_session, "empty-organize-book", with_resource=False)
    assert resource is None

    run = create_organize_run(db_session, book_ids=[book.id])

    assert run["queuedCount"] == 0
    assert (
        db_session.scalars(
            select(OrganizeJob).where(OrganizeJob.book_id == book.id)
        ).all()
        == []
    )


def test_recognition_replaces_unresolved_lookup_with_same_book_resource_scope(
    db_session,
) -> None:
    book, resource = _seed_book(db_session, "recognize-book")
    assert resource is not None
    run = create_organize_run(db_session, book_ids=[book.id])
    assert run["queuedCount"] == 1
    job = db_session.scalars(
        select(OrganizeJob).where(OrganizeJob.book_id == book.id)
    ).one()

    recognized = recognize_organize_job(db_session, job.id)

    assert recognized["bookId"] == book.id
    assert recognized["resourceId"] == resource.id
    assert (
        db_session.scalar(
            select(MetadataLookupTask.id).where(
                MetadataLookupTask.book_id == book.id,
                MetadataLookupTask.resource_id == resource.id,
            )
        )
        is not None
    )


def test_deleting_organize_job_does_not_delete_its_book_or_resource(db_session) -> None:
    book, resource = _seed_book(db_session, "delete-organize-book")
    assert resource is not None
    create_organize_run(db_session, book_ids=[book.id])
    job = db_session.scalars(
        select(OrganizeJob).where(OrganizeJob.book_id == book.id)
    ).one()

    result = delete_organize_job(db_session, job.id)

    assert result == {"id": job.id, "bookId": book.id, "deleted": True}
    assert db_session.get(LibraryBook, book.id) is not None
    assert db_session.get(LibraryReadableResource, resource.id) is not None


def test_metadata_provider_enablement_uses_global_order(db_session) -> None:
    _seed_book(db_session, "provider-book")
    seed_baseline_data(db_session)
    update_metadata_provider_order(
        db_session,
        [
            {"providerId": "douban", "enabled": True},
            {"providerId": "bangumi", "enabled": False},
            {"providerId": "ai", "enabled": False},
        ],
    )

    enabled = enabled_metadata_provider_ids(db_session)

    assert enabled == ["douban"]


def test_interval_schedule_respects_next_run_boundary(db_session) -> None:
    _seed_book(db_session, "scheduled-book")
    seed_baseline_data(db_session)
    update_metadata_provider_order(
        db_session,
        [
            {"providerId": "douban", "enabled": True},
            {"providerId": "bangumi", "enabled": False},
            {"providerId": "ai", "enabled": False},
        ],
    )
    policy = update_organize_policy(
        db_session,
        {
            "enabled": True,
            "scheduleMode": "INTERVAL",
            "intervalMinutes": 15,
        },
    )
    assert policy["scheduleMode"] == "INTERVAL"
    assert get_organize_policy(db_session)["enabled"] is True

    update_organize_policy(
        db_session,
        {"nextRunAt": (datetime.now(UTC) - timedelta(minutes=1)).isoformat()},
    )
    assert process_organize_schedule_tick(db_session) == 1
    assert db_session.scalar(select(OrganizeJob.id)) is not None


def test_manual_wait_does_not_block_other_books_and_local_failure_stops_remote(
    db_session, test_settings, monkeypatch
):
    from app.models import LibraryImportTask
    from app.services import metadata_lookup_queue as lookup

    waiting, _ = _seed_book(db_session, "waiting")
    ready, _ = _seed_book(db_session, "ready")
    create_organize_run(db_session, book_ids=[waiting.id])
    create_organize_run(db_session, book_ids=[ready.id])
    waiting_id, ready_id = waiting.id, ready.id
    assert (
        len(
            db_session.scalars(
                select(LibraryImportTask).where(LibraryImportTask.kind == "IMPORT_BOOK")
            ).all()
        )
        == 2
    )
    assert (
        db_session.scalar(
            select(LibraryImportTask.id).where(
                LibraryImportTask.kind == "IDENTIFY_BOOK"
            )
        )
        is None
    )
    db_session.get(LibraryBookMetadata, waiting_id).metadata_pending = True
    metadata = db_session.get(LibraryBookMetadata, ready_id)
    metadata.metadata_pending = False
    metadata.metadata_state = "FAILED"
    db_session.commit()
    claimed = lookup.claim_next_metadata_lookup_task(db_session, owner_id="test")
    assert claimed["bookId"] == ready_id
    monkeypatch.setattr(
        lookup,
        "metadata_context_for_book",
        lambda *_: pytest.fail("must not query after local failure"),
    )
    assert (
        lookup.process_metadata_lookup_task(db_session, test_settings, claimed)
        == "FAILED"
    )
    waiting_task = db_session.scalar(
        select(MetadataLookupTask).where(MetadataLookupTask.book_id == waiting_id)
    )
    assert waiting_task.attempts == 0
    assert waiting_task.status == "PENDING"
    job_id = db_session.scalar(
        select(OrganizeJob.id).where(OrganizeJob.book_id == ready_id)
    )
    recognize_organize_job(db_session, job_id)
    # A fresh local request does not change metadata before it is claimed.
    assert not db_session.get(LibraryBookMetadata, ready_id).metadata_pending
    retried = lookup.claim_next_metadata_lookup_task(db_session, owner_id="test")
    assert retried is not None and retried["bookId"] == ready_id
