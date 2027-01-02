"""Organize job visibility follows the current library scope."""

from app.models import (
    LibraryBookMetadata,
    OrganizeJob,
)
from app.models.auth import UserLibraryAccess
from app.models.import_pipeline import Source
from app.modules.organize.infrastructure.job_queries import metadata_sources
from app.services.organize_scheduler import (
    create_organize_run,
)
from tests.integration.modules.library.test_admin_catalog import _with_resource
from tests.integration.modules.library.test_admin_overview import _login


def test_finished_job_shows_actual_sources_instead_of_the_provider_order():
    lookup = {"status": "PENDING", "providerOrder": '["douban","bangumi","ai"]'}
    assert metadata_sources(lookup, []) == ["douban", "bangumi", "ai"]
    lookup["status"] = "COMPLETED"
    assert metadata_sources(lookup, []) == []
    assert metadata_sources({**lookup, "resultSource": "bangumi"}, ["bangumi"]) == [
        "bangumi"
    ]
    assert metadata_sources({**lookup, "status": "FAILED"}, ["douban"]) == ["douban"]


def _enable_source(db_session):
    db_session.add(
        Source(
            id="manual-provider",
            name="Bangumi",
            kind="metadata",
            provider_type="bangumi",
            enabled=True,
            config="{}",
        )
    )
    db_session.commit()


def test_job_actions_and_counts_follow_current_library_scope(
    client, db_session, test_settings
):
    user = _login(client, db_session, manager=True)
    _enable_source(db_session)
    grant = UserLibraryAccess(user_id=user.id, library_id="test-library")
    db_session.add(grant)
    _with_resource(db_session, 1)
    metadata = db_session.get(LibraryBookMetadata, "b1")
    metadata.cover_path = "covers/b1.jpg"
    metadata.cover_status = "READY"
    cover = test_settings.resolved_storage_root / metadata.cover_path
    cover.parent.mkdir(parents=True, exist_ok=True)
    cover.write_bytes(b"book-cover")
    db_session.commit()
    result = create_organize_run(db_session, book_ids=["b1"])
    path = "/api/organize/jobs"
    params = {"runId": result["id"], "libraryId": "test-library"}
    job = client.get(path, params=params).json()["data"]["jobs"][0]
    assert job["book"]["coverUrl"].startswith("/api/books/b1/cover?v=")
    cover.unlink()
    assert (
        client.get(path, params=params).json()["data"]["jobs"][0]["book"]["coverUrl"]
        == ""
    )
    detail = f"{path}/{job['id']}"
    assert client.get(detail).status_code == 200
    db_session.delete(grant)
    db_session.commit()
    rows = client.get(path, params=params).json()["data"]
    assert rows["total"] == 0 and not rows["jobs"]
    assert not any(rows["statusCounts"].values())
    assert client.get(detail).status_code == 404
    assert client.post(detail + "/recognize").status_code == 404
    assert client.delete(detail).status_code == 404
    assert db_session.get(OrganizeJob, job["id"]) is not None
