"""Common reading preference flows through real authenticated HTTP requests."""

import json
from pathlib import Path

from sqlalchemy.orm import Session

from app.models.auth import User
from tests.contract.api.test_reader_v5_progress import (
    _PASSWORD,
    _RESOURCE_ID,
    _seed_reader_resource,
)

_URL = f"/api/reader/v5/resources/{_RESOURCE_ID}/preferences"
_FILE = "/api/reader/v5/preference-files/font-id"


def test_reflowable_settings_round_trip_the_client_fixture(
    client, db_session: Session
) -> None:
    _seed_reader_resource(client, db_session)
    source = (
        Path(__file__).resolve().parents[5]
        / "packages/reader-contracts/fixtures/reader-preference-layers-v1.json"
    )
    sample = json.loads(source.read_text(encoding="utf-8"))
    assert client.put(_URL, json=sample).json()["data"] == sample
    assert client.get(_URL).json()["data"] == sample
    reset = {"book": dict.fromkeys(sample["book"])}
    assert client.put(_URL, json=reset).json()["data"] == {**sample, "book": {}}
    assert client.get(_URL).json()["data"]["book"] == {}


def test_reader_binding_profiles_replace_removed_shortcuts_and_zones(
    client, db_session: Session
) -> None:
    _seed_reader_resource(client, db_session)
    name = "epub.comfort.profiles"
    previous = {
        "pdf": {"preset": "vertical", "keys": {"j": "next"}, "zones": []},
        "comic": {"preset": "", "keys": {}, "zones": ["none"] + [""] * 8},
    }
    for profiles in (previous, {"comic": previous["comic"]}, {}):
        result = client.put(_URL, json={"defaults": {name: profiles}})
        assert result.status_code == 200, result.text
        assert client.get(_URL).json()["data"]["defaults"][name] == profiles


def test_reading_preferences_merge_only_edited_paths(
    client, db_session: Session
) -> None:
    assert client.get(_URL).status_code == 401
    _, resource = _seed_reader_resource(client, db_session)
    assert client.get(_URL).json()["data"] == {"book": None, "defaults": None}

    def update(**layers):
        result = client.put(_URL, json=layers)
        assert result.status_code == 200, result.text
        return result.json()["data"]

    phone = {"epub.fontSize": 20, "epub.comfort.keys": {"a": "previous", "d": "next"}}
    book = {"epub.fontFamily": "kaiti"}
    assert update(defaults=phone, book=book) == {"defaults": phone, "book": book}
    desktop = {"epub.lineHeight": 2.1, "epub.comfort.keys": {"d": "next"}}
    assert update(defaults=desktop) == {"defaults": {**phone, **desktop}, "book": book}
    expected = {"defaults": {**phone, **desktop}, "book": {}}
    assert update(book={"epub.fontFamily": None}) == expected
    assert client.get(_URL).json()["data"] == expected
    for field in ["appearance.eInk", "speech.voice", "interaction.volumeKeyPageTurn"]:
        assert client.put(_URL, json={"defaults": {field: True}}).status_code in (
            400,
            422,
        )
    resource.enablement_state = "DISABLED"
    db_session.commit()
    assert client.get(_URL).status_code == 404
    assert client.put(_URL, json={"defaults": phone}).status_code == 404


def test_preference_files_are_separate_from_settings(
    client, db_session: Session
) -> None:
    assert client.get(_FILE).status_code == 401
    first, _ = _seed_reader_resource(client, db_session)
    fonts = [{"id": "font-id", "name": "我的字体"}]
    settings = {
        "defaults": {
            "epub.personal.fonts": fonts,
            "epub.personal.chineseFont": "font-id",
        }
    }
    assert client.put(_URL, json=settings).status_code == 200
    assert client.get(_FILE).status_code == 404
    assert client.put(_FILE, files={"file": ("font", b"font bytes")}).status_code == 200
    assert client.get(_FILE).content == b"font bytes"
    assert client.get(_URL).json()["data"]["defaults"] == settings["defaults"]

    other = User(
        id="reader-other-user",
        account="another-reader@example.com",
        name="Another reader",
        password_hash=first.password_hash,
        role="admin",
    )
    db_session.add(other)
    db_session.commit()
    response = client.post(
        "/api/auth/login", json={"account": other.account, "password": _PASSWORD}
    )
    assert response.status_code == 200
    assert client.get(_FILE).status_code == 404
    assert client.get(_URL).json()["data"] == {"book": None, "defaults": None}


def test_device_settings_are_independent(client, db_session: Session) -> None:
    url = "/api/reader/v5/device-settings"
    assert client.get(url).status_code == 401
    _seed_reader_resource(client, db_session)
    phone = {
        "name": "Mobile",
        "values": {"epub.fontSize": 20, "epub.personal.paperImage": "font-id"},
    }
    tablet = {"name": "Tablet", "values": {"epub.fontSize": 24}}
    assert client.put(url + "/phone", json=phone).json()["data"] == ["font-id"]
    assert client.put(_FILE, files={"file": ("font-id", b"content")}).status_code == 200
    assert client.put(url + "/phone", json=phone).json()["data"] == []
    assert client.put(url + "/tablet", json=tablet).json()["data"] == []
    assert {item["id"] for item in client.get(url).json()["data"]} == {
        "phone",
        "tablet",
    }
    assert client.get(url + "/phone").json()["data"] == phone
    assert client.get(url + "/tablet").json()["data"] == tablet
    assert client.get(url + "/other").status_code == 404
    assert client.get(_URL).json()["data"] == {"defaults": None, "book": None}
