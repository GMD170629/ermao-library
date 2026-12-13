"""Application ports for password authentication."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Protocol


@dataclass(frozen=True)
class StoredPasswordCredential:
    user_id: str
    account: str
    password_hash: str
    status: str


@dataclass(frozen=True)
class PasswordVerificationRequest:
    normalized_account: str
    password: str
    stored_password_hash: str | None
    client_address: str
    cache_allowed: bool


@dataclass(frozen=True)
class PasswordVerificationResult:
    matched: bool
    retry_after_seconds: int | None = None


class UserCredentialReader(Protocol):
    def find_by_normalized_account(
        self, normalized_account: str
    ) -> StoredPasswordCredential | None: ...

    def finish_read(self) -> None: ...


class PasswordVerificationGateway(Protocol):
    def verify(
        self, request: PasswordVerificationRequest
    ) -> PasswordVerificationResult: ...
