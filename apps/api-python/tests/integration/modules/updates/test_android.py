import hashlib
import json

import httpx
import pytest

from app.bootstrap.outbound_http import outbound_opener
from app.core.auth import hash_password
from app.models.auth import User
from app.modules.system.domain.network_proxy import NetworkProxy, ProxyConnection
from app.modules.updates.application.android import AndroidUpdates
from app.modules.updates.application.models import REPOSITORY, UpdateError
from app.modules.updates.infrastructure.ghcr_source import blob_url
from app.modules.updates.infrastructure.official_source import (
    ASSET_ROOT,
    FEED_URL,
    OfficialHTTP,
    OfficialRedirects,
    OfficialReleases,
)


class Packages:
    def __init__(self):
        self.calls = []
        self.artifact = {"size": 6, "sha256": hashlib.sha256(b"abcdef").hexdigest()}
        self.body = [b"abc", b"def"]

    def chunks(self, url, limit, seconds):
        self.calls.append((url, limit))
        if url == FEED_URL:
            releases = [
                {
                    "version": v,
                    "tag": f"v{v}",
                    "publishedAt": "2026-12-01T00:00:00Z",
                    "notesPath": f"v{v}.md",
                    "releaseUrl": f"https://github.com/{REPOSITORY}/releases/tag/v{v}",
                }
                for v in ["2.2.0", "2.1.0", "2.0.0"]
            ]
            for release, code in zip(releases[1:], (32, 31)):
                release["android"] = {
                    "code": code,
                    "base": self.artifact,
                    "ocr": self.artifact,
                    "translate": self.artifact,
                }
            yield json.dumps(
                {"schemaVersion": 1, "repository": REPOSITORY, "releases": releases}
            ).encode()
        else:
            yield from self.body


def test_member_downloads_only_published_parts_via_update_transport(
    client, db_session, monkeypatch
):
    packages = Packages()
    monkeypatch.setattr(client.app.state.update_runtime.releases, "transport", packages)
    root = "/api/updates/android"
    for path in ("latest", "2.0.0/translate"):
        assert client.get(f"{root}/{path}").status_code == 401
    db_session.add(
        User(
            account="mobile@example.com",
            name="Reader",
            role="member",
            password_hash=hash_password("reader-mobile"),
        )
    )
    db_session.commit()
    assert client.post(
        "/api/auth/login",
        json={"account": "mobile@example.com", "password": "reader-mobile"},
    ).is_success
    for path in ("latest/base", "2.0.0/unknown", "arbitrary", "2.0.0/file.apk"):
        assert client.get(f"{root}/{path}").status_code == 422
    assert not packages.calls
    release = client.get(f"{root}/latest").json()["data"]
    assert release["version"] == "2.1.0" and release["code"] == 32
    assert client.get(f"{root}/2.0.0").json()["data"]["code"] == 31
    assert client.get(f"{root}/2.2.0/ocr").status_code == 400
    for part in ("base", "ocr", "translate"):
        result = client.get(f"{root}/2.0.0/{part}")
        assert result.content == b"abcdef"
        assert (
            result.headers["content-type"] == "application/vnd.android.package-archive"
        )
        assert result.headers["content-length"] == "6"
        expected = (
            f"{ASSET_ROOT}v2.0.0/ermao-library-v2.0.0-android.apk"
            if part == "base"
            else blob_url(packages.artifact["sha256"])
        )
        assert packages.calls[-1] == (expected, 6)
    assert client.get("/api/updates/check").status_code == 403
    packages.body = [b"broken"]
    response = client.get(f"{root}/2.0.0/ocr")
    assert response.status_code == 400
    assert response.json()["error"]["code"] == "CHECKSUM_MISMATCH"


@pytest.mark.parametrize("end", [b"x", b"bad", b"defg"])
def test_stream_rejects_corruption_truncation_and_overflow(end):
    source = Packages()
    source.body[-1] = end
    updates = AndroidUpdates(OfficialReleases(source))
    with pytest.raises(UpdateError, match="UNAUTHORIZED"):
        updates.download("", "2.0.0", "base")
    assert not source.calls
    _, stream = updates.download("reader", "2.0.0", "base")
    assert next(stream) == b"abc"
    with pytest.raises(UpdateError, match="CHECKSUM_MISMATCH|SIZE_LIMIT"):
        list(stream)


def test_bad_digest_never_reaches_asset_host():
    source = Packages()
    source.artifact["sha256"] = "bad"
    with pytest.raises(UpdateError, match="INVALID_MANIFEST"):
        AndroidUpdates(OfficialReleases(source)).download("reader", "2.0.0", "ocr")
    assert [url for url, _ in source.calls] == [FEED_URL]


def test_update_proxy_is_used_for_catalog_asset_and_redirect(monkeypatch):
    packages = Packages()
    urls = []
    snapshot = NetworkProxy(
        ProxyConnection("http", "127.0.0.1", 3128), presets=("updates",)
    )
    http_client = httpx.Client

    def reply(request):
        urls.append(str(request.url))
        assert (
            "Cookie" not in request.headers and "Authorization" not in request.headers
        )
        if request.url.host == "github.com":
            return httpx.Response(
                302,
                headers={
                    "Location": "https://release-assets.githubusercontent.com/official"
                },
                stream=httpx.ByteStream(b""),
            )
        return httpx.Response(
            200,
            stream=httpx.ByteStream(b"".join(packages.chunks(str(request.url), 0, 0))),
        )

    def proxy_client(*, proxy, trust_env, verify):
        assert str(proxy.url) == "http://127.0.0.1:3128"
        assert not trust_env and verify.check_hostname
        return http_client(transport=httpx.MockTransport(reply))

    monkeypatch.setattr(httpx, "Client", proxy_client)
    opener = outbound_opener(OfficialRedirects(), snapshot=snapshot)
    updates = AndroidUpdates(OfficialReleases(OfficialHTTP(opener)))
    size, stream = updates.download("reader", "2.1.0", "base")
    assert size == 6 and b"".join(stream) == b"abcdef"
    assert urls == [
        FEED_URL,
        f"{ASSET_ROOT}v2.1.0/ermao-library-v2.1.0-android.apk",
        "https://release-assets.githubusercontent.com/official",
    ]
