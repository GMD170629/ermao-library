"""End-to-end Reader note revisions with the same anchor used by the clients."""

import json
from pathlib import Path

from sqlalchemy.orm import Session

from tests.contract.api.test_reader_v5_progress import (
    _RESOURCE_ID,
    _seed_reader_resource,
)

_URL = f"/api/reader/v5/resources/{_RESOURCE_ID}/annotations"
_CENTER = "/api/reader/v5/annotations"
_FIXTURE = (
    Path(__file__).resolve().parents[5]
    / "packages/reader-contracts/fixtures/reader-annotations-v1.json"
)


def test_annotation_sync_preserves_locator_and_rejects_stale_replacements(
    client, db_session: Session
) -> None:
    _seed_reader_resource(client, db_session)
    original = json.loads(_FIXTURE.read_text(encoding="utf-8"))

    def save(change):
        response = client.put(_URL, json=change)
        assert response.status_code == 200, response.text
        return response.json()["data"]["items"][0]

    first = save(original)
    assert first == {**original, "revision": 1}
    assert save(original) == first
    second = save({**original, "id": "second", "mutationId": "add-second"})
    assert second["revision"] == 2
    changed = save(
        {
            **first,
            "mutationId": "edit",
            "value": {**first["value"], "style": "wavy", "color": "green"},
        }
    )
    assert changed["revision"] == 3
    assert save({**first, "mutationId": "offline-edit"}) == changed
    assert client.get(_URL + "?after=2").json()["data"]["items"] == [changed]
    center = client.get(_CENTER).json()["data"]["items"]
    assert len(center) == 2
    assert center[0]["title"] == "Reader v5"
    assert "anchor" not in center[0]
    removed = save({**changed, "mutationId": "delete", "value": None})
    assert removed["revision"] == 4 and removed["value"] is None
    assert save(original) == removed
    assert save({**changed, "mutationId": "late"}) == removed
    assert client.get(_URL + "?after=3").json()["data"]["items"] == [removed]
    assert [entry["id"] for entry in client.get(_CENTER).json()["data"]["items"]] == [
        "second"
    ]


def test_annotation_access_follows_resource_visibility_and_validates_styles(
    client, db_session: Session
) -> None:
    assert client.get(_URL).status_code == 401
    assert client.get(_CENTER).status_code == 401
    _user, resource = _seed_reader_resource(client, db_session)
    change = json.loads(_FIXTURE.read_text(encoding="utf-8"))
    assert client.put(_URL, json=change).status_code == 200
    change["value"]["style"] = "bogus"
    assert client.put(_URL, json=change).status_code in (400, 422)
    change["value"]["style"] = "underline"
    resource.enablement_state = "DISABLED"
    db_session.commit()
    assert client.get(_URL).status_code == 404
    assert client.put(_URL, json=change).status_code == 404
    assert client.get(_CENTER).json()["data"]["items"] == []
