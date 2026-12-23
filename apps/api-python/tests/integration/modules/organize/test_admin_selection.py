"""Manual recognition is always scoped to the explicit, eligible selection."""

from sqlalchemy import select

from app.models import (
    Library,
    LibraryBookMetadata,
    LibraryImportTask,
    LibraryReadableResource,
    MetadataLookupTask,
    OrganizeJob,
)
from app.models.auth import UserLibraryAccess
from app.models.import_pipeline import Source
from app.services.organize_scheduler import (
    eligible_organize_books,
    update_organize_policy,
)
from tests.integration.modules.library.test_admin_catalog import _with_resource
from tests.integration.modules.library.test_admin_overview import BASE, _login

URL = BASE + "/organize"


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


def test_missing_providers_do_not_create_failed_tasks(client, db_session):
    _login(client, db_session, admin=True)
    _with_resource(db_session, 1)
    db_session.commit()
    result = client.post(URL, json={"bookIds": ["b1"]})
    assert result.status_code == 409, result.text
    assert result.json()["error"]["code"] == "ORGANIZE_PROVIDER_REQUIRED"
    assert not db_session.scalar(select(OrganizeJob.id))
    assert not db_session.scalar(select(LibraryImportTask.id))


def test_organize_scope_rejects_empty_stale_and_foreign_book_ids(client, db_session):
    assert client.get(URL).status_code == 401
    user = _login(client, db_session)
    assert client.post(URL, json={"bookIds": ["b1"]}).status_code == 403
    user.can_manage_system = True
    db_session.add(UserLibraryAccess(user_id=user.id, library_id="test-library"))
    db_session.add(
        Library(
            id="private", name="Other", root_path="/private", organization_mode="FLAT"
        )
    )
    db_session.flush()
    _with_resource(db_session, 1)
    _with_resource(db_session, 2, library="private")
    _with_resource(db_session, 3, hidden=True)
    _with_resource(db_session, 4)
    db_session.get(LibraryReadableResource, "r4").enablement_state = "DISABLED"
    db_session.commit()
    response = client.get(URL)
    assert response.status_code == 200, response.text
    result = response.json()["data"]
    assert result["total"] == 1 and result["items"][0]["id"] == "b1"
    assert client.get(URL, params={"libraryId": "private"}).json()["data"]["total"] == 0
    assert client.post(URL, json={"bookIds": []}).status_code in (400, 422)
    assert client.post(URL, json={"bookIds": ["b1"] * 101}).status_code in (400, 422)
    for key in ["b1", "b2", "b3", "b4", "missing"]:
        response = client.post(URL, json={"bookIds": ["b1", key]})
        assert response.status_code == 409, response.text
        assert response.json()["error"]["code"] == "ORGANIZE_SELECTION_CHANGED"
    assert not db_session.scalar(select(OrganizeJob.id))
    db_session.get(Library, "test-library").enabled = False
    db_session.commit()
    assert client.get(URL, params={"mode": "all"}).json()["data"]["total"] == 0
    result = client.post(URL, json={"bookIds": ["b1"]})
    assert result.json()["error"]["code"] == "ORGANIZE_SELECTION_CHANGED"


def test_manual_selection_creates_real_job_and_tracks_the_exact_batch(
    client, db_session
):
    _login(client, db_session, admin=True)
    _enable_source(db_session)
    for number in (1, 2, 3):
        _with_resource(db_session, number, title=f"Book {number}")
    db_session.commit()
    response = client.post(URL, json={"bookIds": ["b1", "b2"]})
    assert response.status_code == 202, response.text
    result = response.json()["data"]
    assert result["queued"] == 2
    assert client.post(URL, json={"bookIds": ["b1"]}).status_code == 409
    assert client.get(URL, params={"mode": "all"}).json()["data"]["total"] == 1
    assert client.post(URL, json={"bookIds": ["b3"]}).status_code == 202
    response = client.get("/api/organize/jobs", params={"runId": result["runId"]})
    assert response.status_code == 200, response.text
    jobs = response.json()["data"]
    assert jobs["total"] == sum(jobs["statusCounts"].values()) == 2
    assert {job["book"]["id"] for job in jobs["jobs"]} == {"b1", "b2"}
    assert all(job["trigger"] == "MANUAL" for job in jobs["jobs"])
    assert set(
        db_session.execute(
            select(MetadataLookupTask.book_id, MetadataLookupTask.resource_id)
        )
    ) == {("b1", "r1"), ("b2", "r2"), ("b3", "r3")}
    assert set(db_session.scalars(select(LibraryImportTask.book_id))) == {
        "b1",
        "b2",
        "b3",
    }


def test_apply_rule_before_limit_search_and_manual_override(client, db_session):
    _login(client, db_session, admin=True)
    _enable_source(db_session)
    _with_resource(db_session, 1, title="First", author="Ada", days=3)
    db_session.get(LibraryBookMetadata, "b1").cover_path = "first.jpg"
    _with_resource(db_session, 2, title="Book 100%", author="Jane", days=1)
    db_session.commit()
    update_organize_policy(
        db_session, {"rules": {"unrecognized": False, "missingMetadata": True}}
    )
    assert [b["id"] for b in eligible_organize_books(db_session, limit=1)] == ["b2"]
    response = client.get(URL, params={"pageSize": 1})
    assert response.status_code == 200, response.text
    result = response.json()["data"]
    assert result["total"] == 1 and result["items"][0]["id"] == "b2"
    assert result["items"][0]["missingMetadata"]
    assert client.get(URL, params={"mode": "all"}).json()["data"]["total"] == 2
    assert (
        client.get(URL, params={"mode": "all", "search": "%"}).json()["data"]["total"]
        == 1
    )
    assert (
        client.get(URL, params={"mode": "all", "search": "ada"}).json()["data"][
            "items"
        ][0]["id"]
        == "b1"
    )
    assert client.post(URL, json={"bookIds": ["b1"]}).status_code == 202


def test_job_actions_and_counts_follow_current_library_scope(client, db_session):
    user = _login(client, db_session, manager=True)
    _enable_source(db_session)
    grant = UserLibraryAccess(user_id=user.id, library_id="test-library")
    db_session.add(grant)
    _with_resource(db_session, 1)
    db_session.commit()
    result = client.post(URL, json={"bookIds": ["b1"]}).json()["data"]
    path = "/api/organize/jobs"
    params = {"runId": result["runId"], "libraryId": "test-library"}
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



def test_candidates_last_pages_keep_order_and_partial_tail(client, db_session):
    _login(client, db_session, admin=True)
    for number in range(1, 12):
        _with_resource(db_session, number, title=f"Title {number}", days=number)
    db_session.commit()
    for mode in ("all", "rules"):
        params = {"mode": mode, "pageSize": 3}
        pages = [
            client.get(URL, params={**params, "page": i}).json()["data"]
            for i in range(1, 6)
        ]
        assert all(p["total"] == 11 for p in pages)
        assert [len(p["items"]) for p in pages] == [3, 3, 3, 2, 0]
        assert [item["id"] for p in pages for item in p["items"]] == [
            f"b{i}" for i in range(11, 0, -1)
        ]
