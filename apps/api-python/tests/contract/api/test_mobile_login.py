"""Web approval, independent sessions and installation-scoped fnOS proof."""

import base64
import hmac
import secrets
import time
from concurrent.futures import ThreadPoolExecutor
from threading import Barrier

import pytest
from sqlalchemy import func, select, update
from sqlalchemy.orm import sessionmaker

from app.bootstrap.auth import build_mobile_login
from app.core.auth import COOKIE_NAME, hash_token
from app.db.seed import seed_baseline_data
from app.models.auth import Session, User
from app.models.mobile_login import LoginInvitation
from app.modules.auth.application.mobile_login import LoginError, challenge_for

PAIR = "/api/auth/pair/"
FN = "/api/auth/fnos/"


@pytest.fixture()
def owner(client, db_session):
    seed_baseline_data(db_session)
    db_session.commit()
    created = client.post(
        "/api/auth/setup", json={"account": "reader", "password": "TestOnly123"}
    )
    assert created.status_code == 201
    return created.json()["data"]["user"]["id"]


def start(client):
    res = client.post(PAIR + "start")
    assert res.headers["cache-control"] == "no-store"
    assert res.status_code == 200
    assert res.json()["data"]["fnosGateway"] == "/app/ermao-books"
    return res.json()["data"]


def join(client, invite, name):
    verifier = secrets.token_urlsafe(32)
    payload = {
        "invitationId": invite["invitationId"],
        "serverIdentity": invite["serverIdentity"],
        "device": name,
        "challenge": challenge_for(verifier),
    }
    result = client.post(PAIR + "join", json=payload)
    assert result.status_code == 200
    data = result.json()["data"]
    repeated = client.post(PAIR + "join", json=payload).json()["data"]
    assert 0 < repeated.pop("remainingMs") <= data.pop("remainingMs") <= 300_000
    assert data == repeated
    assert len(data["code"]) == 6
    return {
        "invitationId": invite["invitationId"],
        "applicationId": data["applicationId"],
        "verifier": verifier,
    }


def decision(phone, approve=True):
    return {
        "invitationId": phone["invitationId"],
        "applicationId": phone["applicationId"],
        "approve": approve,
    }


def status(client, invite, phone=None):
    headers = {"X-Ermao-Invitation": invite["invitationId"]}
    if phone:
        headers["X-Ermao-Application"] = phone["applicationId"]
    return client.get(PAIR + "status", headers=headers)


def test_pair_proof_owner_and_device_isolation(client, owner):
    invite = start(client)
    original = client.cookies[COOKIE_NAME]
    client.cookies.clear()
    assert client.post(PAIR + "start").status_code == 401
    assert (
        client.post(
            PAIR + "join",
            json={
                "invitationId": invite["invitationId"],
                "serverIdentity": "wrong",
                "challenge": secrets.token_urlsafe(32),
                "device": "phone",
            },
        ).status_code
        == 409
    )
    first = join(client, invite, "iPhone")
    second = join(client, invite, "Android")
    assert status(client, invite).status_code == 401
    assert status(client, invite, first).json()["data"] == {"state": "waiting"}
    assert client.post(PAIR + "approve", json=decision(first)).status_code == 401
    assert client.post(PAIR + "exchange", json=first).status_code == 409
    assert (
        client.post(
            "/api/auth/login", json={"account": "reader", "password": "TestOnly123"}
        ).status_code
        == 200
    )
    assert status(client, invite).status_code == 409
    assert client.post(PAIR + "approve", json=decision(first)).status_code == 409
    client.cookies.clear()
    client.cookies.set(COOKIE_NAME, original)
    phones = status(client, invite).json()["data"]["applications"]
    assert {a["device"] for a in phones} == {"iPhone", "Android"}
    assert len({a["code"] for a in phones}) == 2
    assert (
        client.post(PAIR + "approve", json=decision(second, False)).status_code == 200
    )
    assert status(client, invite, second).json()["data"] == {"state": "rejected"}
    assert client.post(PAIR + "approve", json=decision(first)).status_code == 200
    client.cookies.clear()
    assert client.post(PAIR + "exchange", json=second).status_code == 409
    denied = client.post(
        PAIR + "exchange", json={**first, "verifier": second["verifier"]}
    )
    assert denied.status_code == 409
    assert denied.headers["cache-control"] == "no-store"
    assert status(client, invite, first).json()["data"] == {"state": "approved"}
    res = client.post(PAIR + "exchange", json=first)
    assert res.json()["data"] == {"userId": owner}
    assert client.cookies[COOKIE_NAME] != original
    assert client.get("/api/auth/me").json()["data"]["user"]["id"] == owner
    assert status(client, invite, first).json()["data"] == {"state": "consumed"}
    assert client.post(PAIR + "exchange", json=first).status_code == 409
    assert client.post(PAIR + "cancel", json=first).status_code == 200
    assert client.get("/api/auth/me").status_code == 401
    client.cookies.clear()
    client.cookies.set(COOKIE_NAME, original)
    assert client.get("/api/auth/me").status_code == 200


def test_pair_cancel_expire_logout_disable_and_race(client, db_session, owner):
    invite = start(client)
    phone = join(client, invite, "phone")
    assert (
        client.post(
            PAIR + "cancel", json={"invitationId": invite["invitationId"]}
        ).status_code
        == 200
    )
    assert status(client, invite, phone).json()["data"]["state"] == "cancelled"
    assert client.post(PAIR + "approve", json=decision(phone)).status_code == 409
    invite = start(client)
    phone = join(client, invite, "phone")
    db_session.execute(update(LoginInvitation).values(expires=0))
    db_session.commit()
    assert status(client, invite, phone).json()["data"]["state"] == "expired"
    assert client.post(PAIR + "approve", json=decision(phone)).status_code == 409

    invite = start(client)
    phone = join(client, invite, "phone")
    rival = join(client, invite, "another")
    assert client.post(PAIR + "approve", json=decision(phone)).status_code == 200
    assert status(client, invite, rival).json()["data"] == {"state": "rejected"}
    factory = sessionmaker(bind=db_session.get_bind())
    ready = Barrier(2)

    def exchange(_):
        with factory() as db:
            ready.wait(timeout=10)
            try:
                return (
                    build_mobile_login(db, "", time.time_ns() // 1_000_000)
                    .exchange(
                        phone["invitationId"], phone["applicationId"], phone["verifier"]
                    )
                    .user_id
                )
            except LoginError as exc:
                return str(exc)

    with ThreadPoolExecutor(max_workers=2) as pool:
        assert sorted(pool.map(exchange, range(2))) == sorted([owner, "PAIR_CLOSED"])
    assert db_session.scalar(select(func.count()).select_from(Session)) == 2
    invite = start(client)
    phone = join(client, invite, "phone")
    assert client.post(PAIR + "approve", json=decision(phone)).status_code == 200
    db_session.execute(update(User).where(User.id == owner).values(status="disabled"))
    db_session.commit()
    assert client.post(PAIR + "exchange", json=phone).status_code == 409
    db_session.execute(update(User).where(User.id == owner).values(status="active"))
    db_session.commit()
    assert client.post("/api/auth/logout").status_code == 200
    assert client.post(PAIR + "exchange", json=phone).status_code == 409


def test_fnos_proof_binding_user_change_and_unlink(
    client, owner, test_settings, tmp_path, db_session
):
    assert (
        client.get(FN + "status", headers={"X-Trim-Userid": "1000"}).json()["data"][
            "supported"
        ]
        is False
    )
    assert (
        client.post(
            FN + "login", json={"subject": "0" * 64}, headers={"X-Trim-Userid": "1000"}
        ).status_code
        == 403
    )
    test_settings.fnos_identity_dir = tmp_path
    key = secrets.token_bytes(32)
    (tmp_path / "gateway.key").write_bytes(key)

    def headers(action, uid=1000, age=0):
        method = "GET" if action == "status" else "POST"
        token = client.cookies.get(COOKIE_NAME)
        digest = hash_token(token) if token else ""
        name = base64.urlsafe_b64encode("读者".encode()).decode().rstrip("=")
        message = f"v1.{time.time_ns() // 1_000_000 - age}.{secrets.token_hex(16)}.{uid}.{name}"
        data = "\n".join([method, FN + action, digest, message])
        return {
            "X-Ermao-Fnos": message
            + "."
            + hmac.new(key, data.encode(), "sha256").hexdigest(),
            "X-Trim-Isadmin": "1",
        }

    def info():
        return client.get(FN + "status", headers=headers("status")).json()["data"]

    initial = info()
    assert (
        initial["supported"] and not initial["bound"] and initial["username"] == "读者"
    )
    payload = {"subject": initial["subject"]}
    assert (
        client.post(FN + "login", json=payload, headers=headers("status")).status_code
        == 403
    )
    assert (
        client.post(
            FN + "login", json=payload, headers=headers("login", age=60000)
        ).status_code
        == 403
    )
    assert (
        client.post(FN + "login", json=payload, headers=headers("login")).status_code
        == 409
    )
    assert (
        client.post(
            FN + "bind", json={**payload, "userId": "wrong"}, headers=headers("bind")
        ).status_code
        == 409
    )
    assert (
        client.post(
            FN + "bind", json={**payload, "userId": owner}, headers=headers("bind")
        ).status_code
        == 200
    )
    assert info()["bound"]
    prior = key
    (tmp_path / "gateway.key").write_bytes(secrets.token_bytes(32))
    assert client.get(FN + "status", headers=headers("status")).status_code == 403
    key = (tmp_path / "gateway.key").read_bytes()
    assert not info()["bound"] and info()["subject"] != initial["subject"]
    key = prior
    (tmp_path / "gateway.key").write_bytes(key)
    assert client.post("/api/auth/logout").status_code == 200
    assert (
        client.post(
            FN + "login", json=payload, headers=headers("login", uid=1001)
        ).status_code
        == 409
    )
    proof = headers("login")
    assert client.post(FN + "login", json=payload, headers=proof).json()["data"] == {
        "userId": owner
    }
    client.cookies.clear()
    assert client.post(FN + "login", json=payload, headers=proof).status_code == 403
    db_session.execute(update(User).where(User.id == owner).values(status="disabled"))
    db_session.commit()
    assert (
        client.post(FN + "login", json=payload, headers=headers("login")).status_code
        == 403
    )
    db_session.execute(update(User).where(User.id == owner).values(status="active"))
    db_session.commit()
    assert (
        client.post(FN + "login", json=payload, headers=headers("login")).status_code
        == 200
    )
    links = client.get(FN + "bindings").json()["data"]["bindings"]
    assert len(links) == 1
    assert (
        client.post(
            FN + "unbind", json={"bindingId": links[0]["bindingId"]}
        ).status_code
        == 200
    )
    assert not info()["bound"]
    assert client.get("/api/auth/me").status_code == 200
    assert (
        client.post(FN + "login", json=payload, headers=headers("login")).status_code
        == 409
    )
