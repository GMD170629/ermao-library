"""Organize job visibility follows the current library scope."""

from app.models import (
    OrganizeJob,
)
from app.models.auth import UserLibraryAccess
from app.models.import_pipeline import Source
from app.services.organize_scheduler import (
    create_organize_run,
)
from tests.integration.modules.library.test_admin_catalog import _with_resource
from tests.integration.modules.library.test_admin_overview import _login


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


def test_job_actions_and_counts_follow_current_library_scope(client, db_session):
    user = _login(client, db_session, manager=True)
    _enable_source(db_session)
    grant = UserLibraryAccess(user_id=user.id, library_id="test-library")
    db_session.add(grant)
    _with_resource(db_session, 1)
    db_session.commit()
    result = create_organize_run(db_session, book_ids=["b1"])
    path = "/api/organize/jobs"
    params = {"runId": result["id"], "libraryId": "test-library"}
    job = client.get(path, params=params).json()["data"]["jobs"][0]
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
