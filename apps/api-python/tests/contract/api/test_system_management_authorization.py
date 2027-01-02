from __future__ import annotations

from datetime import datetime, timedelta
from io import BytesIO
from typing import TYPE_CHECKING
from zipfile import ZipFile

import pytest

from app import main as app_main
from app.core.auth import hash_password
from app.models.auth import User
from app.modules.system.infrastructure import log_files
from tests.conftest import recreate_application_schema

if TYPE_CHECKING:
    from fastapi.testclient import TestClient
    from sqlalchemy.orm import Session


PASSWORD = "SystemContract123!"


def _create_user(
    db_session: Session,
    *,
    account: str,
    role: str = "member",
    can_manage_system: bool = False,
) -> User:
    user = User(
        account=account,
        name=account.split("@", 1)[0],
        password_hash=hash_password(PASSWORD),
        role=role,
        can_manage_system=can_manage_system,
    )
    db_session.add(user)
    db_session.commit()
    db_session.refresh(user)
    return user


def _login(client: TestClient, account: str) -> None:
    client.cookies.clear()
    response = client.post(
        "/api/auth/login",
        json={"account": account, "password": PASSWORD},
    )
    assert response.status_code == 200


def _request(
    client: TestClient,
    method: str,
    path: str,
    body: dict[str, object] | None,
):
    return client.request(method, path, json=body)


SYSTEM_MANAGEMENT_REQUESTS = (
    ("GET", "/api/system-settings", None),
    ("PUT", "/api/system-settings", {"settings": {"readerTheme": "dark"}}),
    ("PATCH", "/api/system-settings", {"settings": {"readerTheme": "dark"}}),
    ("GET", "/api/system-settings/library-scan", None),
    (
        "PUT",
        "/api/system-settings/library-scan",
        {"watchEnabled": True, "intervalMinutes": 1440},
    ),
    ("GET", "/api/management/events", None),
    ("GET", "/api/management/events/export", None),
    ("GET", "/api/management/events/missing-event", None),
    ("DELETE", "/api/management/events", None),
)


@pytest.mark.parametrize(("method", "path", "body"), SYSTEM_MANAGEMENT_REQUESTS)
def test_system_management_endpoints_reject_ordinary_members_with_stable_code(
    client: TestClient,
    db_session: Session,
    monkeypatch: pytest.MonkeyPatch,
    method: str,
    path: str,
    body: dict[str, object] | None,
) -> None:
    monkeypatch.setattr(app_main, "_requires_system_manager", lambda *_args: False)
    member = _create_user(db_session, account="ordinary-member@example.com")
    _login(client, member.account)

    response = _request(client, method, path, body)

    assert response.status_code == 403
    assert response.json() == {
        "ok": False,
        "error": {
            "message": "需要系统管理权限",
            "code": "SYSTEM_MANAGER_REQUIRED",
        },
    }


@pytest.mark.parametrize(("method", "path", "body"), SYSTEM_MANAGEMENT_REQUESTS)
def test_system_management_endpoints_still_require_authentication(
    client: TestClient,
    method: str,
    path: str,
    body: dict[str, object] | None,
) -> None:
    response = _request(client, method, path, body)

    assert response.status_code == 401


@pytest.mark.parametrize(
    ("role", "can_manage_system"),
    (("admin", False), ("member", True)),
)
def test_admin_and_delegated_system_manager_can_read_system_settings(
    client: TestClient,
    db_session: Session,
    role: str,
    can_manage_system: bool,
) -> None:
    user = _create_user(
        db_session,
        account=f"{role}-{can_manage_system}@example.com",
        role=role,
        can_manage_system=can_manage_system,
    )
    _login(client, user.account)

    response = client.get("/api/system-settings")

    assert response.status_code == 200
    assert response.json()["ok"] is True
    assert "settings" in response.json()["data"]


@pytest.mark.parametrize("role,can_manage_system", [("admin", False), ("member", True)])
def test_log_export_preserves_original_files(
    client, db_session, role, can_manage_system
):
    user = _create_user(
        db_session,
        account="log-export@example.com",
        role=role,
        can_manage_system=can_manage_system,
    )
    _login(client, user.account)
    today = datetime.now().astimezone().date()
    originals = {}
    for runtime in ("api", "web"):
        directory = log_files.log_directory() / runtime
        directory.mkdir(parents=True, exist_ok=True)
        for age in (0, 1, 2, 3):
            name = f"{today - timedelta(days=age)}.jsonl"
            # Deliberately includes noncanonical JSON, CRLF and an incomplete line.
            # Export must copy bytes, never parse/reformat/drop original evidence.
            raw = (
                '{ "message": "秘密-test-token", "stack": "'
                + "frame\\n" * 10000
                + '" }\r\npartial'
            ).encode()
            (directory / name).write_bytes(raw)
            if age < 3:
                originals[f"{runtime}/{name}"] = raw
    (log_files.log_directory() / "settings.json").write_text(
        '{"retentionDays":3,"minimumLevel":"error"}', encoding="utf-8"
    )
    response = client.get("/api/management/events/export?search=no-match&level=debug")
    assert response.status_code == 200
    assert response.headers["content-type"] == "application/zip"
    assert (
        response.headers["content-disposition"]
        == 'attachment; filename="shuku-system-logs.zip"'
    )
    with ZipFile(BytesIO(response.content)) as archive:
        assert set(archive.namelist()) == set(originals)
        for name, raw in originals.items():
            assert archive.read(name) == raw


@pytest.mark.parametrize("minutes", [0, 1440])
def test_library_scan_settings_default_save_and_restore(
    client: TestClient,
    db_session: Session,
    minutes: int,
) -> None:
    admin = _create_user(
        db_session,
        account="scan-settings-admin@example.com",
        role="admin",
    )
    _login(client, admin.account)

    initial = client.get("/api/system-settings/library-scan")
    assert initial.status_code == 200
    assert initial.json()["data"] == {
        "watchEnabled": True,
        "intervalMinutes": 1440,
    }

    saved = client.put(
        "/api/system-settings/library-scan",
        json={"watchEnabled": False, "intervalMinutes": minutes},
    )
    assert saved.status_code == 200
    assert saved.json()["data"] == {
        "watchEnabled": False,
        "intervalMinutes": minutes,
    }
    assert (
        client.get("/api/system-settings/library-scan").json()["data"]
        == saved.json()["data"]
    )


@pytest.mark.parametrize(
    "minutes", [-1, 1, 4, 5, 30, 60, 180, 1439, 1441, 30.5, False, 0.0, 1440.0, "1440"]
)
def test_library_scan_settings_validate_interval(
    client: TestClient,
    db_session: Session,
    minutes: float | str,
) -> None:
    admin = _create_user(
        db_session,
        account=f"scan-validation-{minutes}@example.com",
        role="admin",
    )
    _login(client, admin.account)
    response = client.put(
        "/api/system-settings/library-scan",
        json={"watchEnabled": True, "intervalMinutes": minutes},
    )
    assert response.status_code == 422


def test_delegated_system_manager_keeps_system_management_success_contracts(
    client: TestClient,
    db_session: Session,
) -> None:
    db_session.rollback()
    recreate_application_schema(db_session.get_bind())
    manager = _create_user(
        db_session,
        account="delegated-manager@example.com",
        can_manage_system=True,
    )
    _login(client, manager.account)

    flat_update = client.put(
        "/api/system-settings",
        json={"readerTheme": "dark"},
    )
    assert flat_update.status_code == 200
    assert flat_update.json()["data"]["settings"]["readerTheme"] == "dark"

    wrapped_update = client.patch(
        "/api/system-settings",
        json={"settings": {"readerTheme": "light"}},
    )
    assert wrapped_update.status_code == 200
    assert wrapped_update.json()["data"]["settings"]["readerTheme"] == "light"

    events = client.get("/api/management/events")
    assert events.status_code == 200
    assert events.json()["ok"] is True

    cleared = client.delete("/api/management/events")
    assert cleared.status_code == 200
    assert cleared.json()["ok"] is True
    assert client.get("/api/management/events").json()["data"]["total"] == 0


def _schema_references(value: object) -> set[str]:
    if isinstance(value, dict):
        references = {
            item
            for key, item in value.items()
            if key == "$ref" and isinstance(item, str)
        }
        for item in value.values():
            references.update(_schema_references(item))
        return references
    if isinstance(value, list):
        references: set[str] = set()
        for item in value:
            references.update(_schema_references(item))
        return references
    return set()


def test_system_management_openapi_documents_requests_and_forbidden_contracts(
    client: TestClient,
) -> None:
    document = client.get("/openapi.json").json()

    update_operation = document["paths"]["/api/system-settings"]["put"]
    assert "#/components/schemas/UpdateSystemSettingsRequest" in _schema_references(
        update_operation["requestBody"]
    )

    protected_operations = (
        ("/api/system-settings", "get"),
        ("/api/system-settings", "put"),
        ("/api/system-settings", "patch"),
        ("/api/management/events", "get"),
        ("/api/management/events/{event_id}", "get"),
        ("/api/management/events", "delete"),
    )
    for path, method in protected_operations:
        operation = document["paths"][path][method]
        assert "403" in operation["responses"], (method, path)
        assert any(
            "SystemManagerRequiredBody" in reference
            for reference in _schema_references(operation["responses"]["403"])
        ), (method, path)

    assert not any(path.startswith("/api/backups") for path in document["paths"])
    assert not any(
        name.startswith(("Backup", "LibraryAdminMigration"))
        for name in document["components"]["schemas"]
    )


def test_retired_archive_endpoints_do_not_read_or_change_existing_files(
    client: TestClient, test_settings, db_session: Session
) -> None:
    admin = _create_user(
        db_session, account="retired-archives@example.com", role="admin"
    )
    _login(client, admin.account)
    directory = test_settings.resolved_storage_root / "backups"
    directory.mkdir(parents=True, exist_ok=True)
    retained = directory / "previous.zip"
    retained.write_bytes(b"keep")
    for method, suffix in (
        ("GET", ""),
        ("POST", ""),
        ("POST", "/upload"),
        ("GET", "/previous"),
        ("GET", "/previous/download"),
        ("POST", "/previous/preview"),
        ("POST", "/previous/restore"),
        ("DELETE", "/previous"),
    ):
        response = client.request(method, "/api/backups" + suffix)
        assert response.status_code == 404, (method, suffix)
    assert client.delete("/api/system/storage/backups").status_code in (400, 422)
    assert list(directory.iterdir()) == [retained]
    assert retained.read_bytes() == b"keep"
