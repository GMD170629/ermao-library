"""Authenticate per-installation assertions from the fnOS Unix socket adapter."""

from __future__ import annotations

import base64
import hashlib
import hmac
import re
from pathlib import Path

from app.core.exception_diagnostics import capture_exception
from app.modules.auth.application.mobile_login import FnosIdentity, LoginError

_PROOF = re.compile(
    r"v1\.([0-9]{13})\.([0-9a-f]{32})\.([0-9]+)\.([a-zA-Z0-9_-]+)\.([0-9a-f]{64})"
)
_LIFETIME_MS = 30_000


def verify_fnos_identity(
    directory: Path | None,
    proof: str | None,
    method: str,
    path: str,
    session_hash: str,
    now: int,
) -> FnosIdentity | None:
    if directory is None or not proof:
        return None
    match = _PROOF.fullmatch(proof)
    if not match:
        raise LoginError("FNOS_INVALID_PROOF")
    created, nonce, uid, encoded_name, signature = match.groups()
    expires = int(created) + _LIFETIME_MS
    key = (directory / "gateway.key").read_bytes()
    message = "\n".join((method, path, session_hash, proof.rsplit(".", 1)[0]))
    if (
        len(key) != 32
        or not int(created) <= now < expires
        or not hmac.compare_digest(
            hmac.new(key, message.encode(), "sha256").hexdigest(), signature
        )
    ):
        raise LoginError("FNOS_INVALID_PROOF")
    try:
        name = base64.urlsafe_b64decode(encoded_name + "===").decode("utf-8")
    except ValueError as error:
        capture_exception(error, persist=False)
        raise LoginError("FNOS_INVALID_PROOF") from error
    if not name.strip():
        raise LoginError("FNOS_INVALID_PROOF")
    return FnosIdentity(hashlib.sha256(key).hexdigest(), uid, name, nonce, expires)
