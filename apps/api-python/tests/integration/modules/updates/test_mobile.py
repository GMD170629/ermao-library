import json
from hashlib import sha256
from io import BytesIO
from threading import Event, Thread
from urllib.response import addinfourl

import pytest

from app.core.auth import hash_password
from app.models.auth import User
from app.modules.updates.application.mobile import MobileUpdates
from app.modules.updates.application.models import REPOSITORY, UpdateError
from app.modules.updates.infrastructure import ghcr_source
from app.modules.updates.infrastructure.ghcr_source import blob_url
from app.modules.updates.infrastructure.official_source import (
    ASSET_ROOT,
    FEED_ROOT,
    FEED_URL,
    OfficialHTTP,
    OfficialRedirects,
    OfficialReleases,
)

A, B, C, D = (bytes([v]) * 16384 for v in range(4))


def digest(data):
    return sha256(data).hexdigest()


class MobileAssets:
    def __init__(self):
        self.files = {}
        self.calls = []
        self.releases = []
        for version, parts in (("2.1.0", [C, D, A, B, b"new"]), ("1.0.0", [A, B, C])):
            body = b"".join(parts)
            artifact = {"size": len(body), "sha256": digest(body)}
            blocks = json.dumps([[len(p), digest(p)] for p in parts]).encode()
            self.files[f"{FEED_ROOT}mobile-{digest(body)}.json"] = blocks
            self.releases.append(
                {
                    "version": version,
                    "tag": f"v{version}",
                    "publishedAt": "2026-12-01T00:00:00Z",
                    "notesPath": f"v{version}.md",
                    "releaseUrl": f"https://github.com/{REPOSITORY}/releases/tag/v{version}",
                    "ios": artifact,
                    "android": {
                        "code": 32,
                        "base": artifact,
                        "ocr": artifact,
                        "translate": artifact,
                    },
                    "mobileMaps": dict.fromkeys(
                        ["ipa", "base", "ocr", "translate"], digest(blocks)
                    ),
                }
            )
        self.body = C + D + A + B + b"new"

    def chunks(self, url, limit, seconds):
        self.calls.append(url)
        if url == FEED_URL:
            yield json.dumps(
                {
                    "schemaVersion": 1,
                    "repository": REPOSITORY,
                    "releases": self.releases,
                }
            ).encode()
        elif url.startswith(ASSET_ROOT) or url == blob_url(
            self.releases[0]["android"]["ocr"]["sha256"]
        ):
            for i in range(0, len(self.body), 5003):
                yield self.body[i : i + 5003]
        else:
            yield self.files[url]


def test_mobile_authenticated_deltas_and_resume(client, db_session, monkeypatch):
    assets = MobileAssets()
    monkeypatch.setattr(client.app.state.update_runtime.releases, "transport", assets)
    root = "/api/updates"
    for url in (
        "ios/latest",
        "mobile/2.1.0/ipa/full/plan",
        "mobile/2.1.0/base/full/data/" + "a" * 64,
    ):
        assert client.get(f"{root}/{url}").status_code == 401
    assert not assets.calls
    db_session.add(
        User(
            account="updater",
            name="Reader",
            role="member",
            password_hash=hash_password("mobile-test"),
        )
    )
    db_session.commit()
    assert client.post(
        "/api/auth/login", json={"account": "updater", "password": "mobile-test"}
    ).is_success
    assert client.get(f"{root}/ios/latest").json()["data"] == {
        "version": "2.1.0",
        "ipa": assets.releases[0]["ios"],
    }
    for part in ("ipa", "base", "ocr", "translate"):
        path = f"{root}/mobile/2.1.0/{part}/{digest(A + B + C)}"
        plan = client.get(f"{path}/plan").json()["data"]
        assert plan["size"] == len(assets.body)
        assert plan["sha256"] == digest(assets.body)
        assert plan["pieces"] == [
            {"offset": len(A + B), "size": len(C)},
            {"offset": -1, "size": len(D)},
            {"offset": 0, "size": len(A + B)},
            {"offset": -1, "size": 3},
        ]
        assert client.get(path + "/data/" + "0" * 64).status_code == 400
        data_url = f"{path}/data/{plan['id']}"
        data = client.get(data_url)
        assert data.content == D + b"new"
        assert data.headers["content-type"] == "application/octet-stream"
        assert data.headers["etag"] == f'"{plan["id"]}"'
        if part == "ipa":
            assert assets.calls[-1].endswith("/ermao-library-v2.1.0-ios-unsigned.ipa")
        for offset in (0, 17, len(D), len(D) + 2):
            resume = client.get(data_url, headers={"Range": f"bytes={offset}-"})
            assert resume.status_code == 206
            assert (
                resume.headers["content-range"]
                == f"bytes {offset}-{len(D) + 2}/{len(D) + 3}"
            )
            assert resume.content == data.content[offset:]
        for invalid in ("bytes=-1", "bytes=16387-", "bytes=0-5,7-"):
            assert client.get(data_url, headers={"Range": invalid}).status_code == 416
        changed = client.get(
            data_url, headers={"Range": "bytes=17-", "If-Range": '"old"'}
        )
        assert changed.status_code == 200 and changed.content == data.content
    unchanged = f"{root}/mobile/2.1.0/ipa/{digest(assets.body)}"
    plan = client.get(f"{unchanged}/plan").json()["data"]
    assert plan["pieces"] == [{"offset": 0, "size": len(assets.body)}]
    empty = client.get(f"{unchanged}/data/{plan['id']}")
    assert empty.status_code == 200 and empty.content == b""
    assert empty.headers["content-length"] == "0"
    for source in ("full", "1" * 64):
        path = f"{root}/mobile/2.1.0/ipa/{source}"
        plan = client.get(f"{path}/plan").json()["data"]
        assert plan["pieces"] == [{"offset": -1, "size": len(assets.body)}]
        assert client.get(f"{path}/data/{plan['id']}").content == assets.body
    assert client.get(f"{root}/mobile/2.1.0/ipa/bogus/plan").status_code == 422
    assert client.get(f"{root}/mobile/9.9.9/ipa/full/plan").status_code == 400


def test_missing_map_full_download_and_corrupt_map_or_payload_is_rejected():
    assets = MobileAssets()
    service = MobileUpdates(OfficialReleases(assets))
    maps = assets.releases[0].pop("mobileMaps")
    prepared = service.prepare("me", "2.1.0", "ocr", digest(A + B + C))
    assert b"".join(prepared.payload(service.source, 17)) == assets.body[17:]
    assets.releases[0]["mobileMaps"] = maps
    prepared = service.prepare("me", "2.1.0", "ocr", digest(A + B + C))
    assets.body = C + C + A + B + b"new"
    with pytest.raises(UpdateError, match="CHECKSUM_MISMATCH"):
        next(prepared.payload(service.source, 50))
    maps["ocr"] = "0" * 64
    with pytest.raises(UpdateError, match="CHECKSUM_MISMATCH"):
        service.prepare("me", "2.1.0", "ocr", "full")


def test_first_verified_block_is_consumed_before_origin_finishes():
    assets = MobileAssets()
    consumed = Event()
    arrived = Event()

    def ranged(url, size, windows):
        assert list(windows) == [(len(C), size)]
        yield len(C), D
        arrived.set()
        assert consumed.wait(3)
        yield len(C + D), A + B + b"new"

    assets.ranged_chunks = ranged
    service = MobileUpdates(OfficialReleases(assets))
    delivery = service.prepare("reader", "2.1.0", "ipa", digest(A + B + C))
    stream = delivery.payload(service.source, 0)
    assert next(stream) == D and not arrived.is_set()
    tail = []
    reader = Thread(target=lambda: tail.extend(stream))
    reader.start()
    try:
        assert arrived.wait(3) and not tail
    finally:
        consumed.set()
        reader.join(3)
    assert tail == [b"new"]


@pytest.mark.parametrize(
    ("code", "returned", "body", "error"),
    [
        (200, None, b"abcde", None),
        (206, "bytes 1-3/5", b"bcd", None),
        (206, "bytes 0-2/5", b"abc", "INVALID_RANGE"),
        (206, "bytes 1-3/6", b"bcd", "INVALID_RANGE"),
        (206, None, b"bcd", "INVALID_RANGE"),
        (206, "bytes 1-3/5", b"bc", "DOWNLOAD_INTERRUPTED"),
        (206, "bytes 1-3/5", b"bcde", "SIZE_LIMIT"),
    ],
)
def test_range_request_to_official_source_and_origin_fallback(
    code, returned, body, error
):
    class Opener:
        def open(self, request, timeout):
            url = "https://release-assets.githubusercontent.com/test.apk"
            redirected = OfficialRedirects().redirect_request(
                request, None, 302, "Found", {}, url
            )
            assert redirected.get_header("Range") == "bytes=1-3"
            assert redirected.get_header("Accept-encoding") == "identity"
            headers = {"Content-Range": returned} if returned else {}
            return addinfourl(BytesIO(body), headers, url, code)

    chunks = OfficialHTTP(Opener()).ranged_chunks(
        ASSET_ROOT + "v1.0.0/test.apk", 5, iter([(1, 4)])
    )
    if error:
        with pytest.raises(UpdateError, match=error):
            list(chunks)
    else:
        assert list(chunks) == ([(0, b"abcde")] if code == 200 else [(1, b"bcd")])


def test_component_range_keeps_offset_but_strips_registry_token(monkeypatch):
    url = blob_url("a" * 64)

    class Opener:
        def open(self, request, timeout):
            if request == ghcr_source.TOKEN_URL:
                return BytesIO(b'{"token":"anonymous"}')
            assert request.full_url == url
            assert request.get_header("Authorization") == "Bearer anonymous"
            target = "https://pkg-containers.githubusercontent.com/component"
            redirected = ghcr_source.RegistryRedirects().redirect_request(
                request, None, 307, "Temporary Redirect", {}, target
            )
            assert redirected.get_header("Authorization") is None
            assert redirected.get_header("Range") == "bytes=1-3"
            headers = {"Content-Range": "bytes 1-3/5"}
            return addinfourl(BytesIO(b"bcd"), headers, target, 206)

    monkeypatch.setattr(ghcr_source, "outbound_opener", lambda *_: Opener())
    assert list(OfficialHTTP().ranged_chunks(url, 5, iter([(1, 4)]))) == [(1, b"bcd")]
