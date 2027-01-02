"""Authenticate an account password without creating a browser session."""

from __future__ import annotations

from dataclasses import dataclass

from app.modules.auth.application.ports import (
    PasswordVerificationGateway,
    PasswordVerificationRequest,
    UserCredentialReader,
)


@dataclass(frozen=True)
class PasswordCredentials:
    account: str
    password: str
    client_address: str


@dataclass(frozen=True)
class AuthenticatedPrincipal:
    user_id: str
    account: str


@dataclass(frozen=True)
class PasswordAuthenticated:
    principal: AuthenticatedPrincipal


@dataclass(frozen=True)
class PasswordAuthenticationInvalid:
    pass


@dataclass(frozen=True)
class PasswordAuthenticationThrottled:
    retry_after_seconds: int


PasswordAuthenticationResult = (
    PasswordAuthenticated
    | PasswordAuthenticationInvalid
    | PasswordAuthenticationThrottled
)


MAX_ACCOUNT_LENGTH = 16


def normalize_login_account(account: str) -> str:
    """Preserve the normalization contract used by the existing login route."""

    return account.strip().lower()


class AuthenticatePassword:
    def __init__(
        self,
        credential_reader: UserCredentialReader,
        password_verification: PasswordVerificationGateway,
    ) -> None:
        self._credential_reader = credential_reader
        self._password_verification = password_verification

    def execute(self, credentials: PasswordCredentials) -> PasswordAuthenticationResult:
        normalized_account = normalize_login_account(credentials.account)
        try:
            stored = self._credential_reader.find_by_normalized_account(
                normalized_account
            )
        finally:
            self._credential_reader.finish_read()
        is_active = stored is not None and stored.status == "active"
        verification = self._password_verification.verify(
            PasswordVerificationRequest(
                normalized_account=normalized_account,
                password=credentials.password,
                stored_password_hash=(
                    stored.password_hash if stored is not None and is_active else None
                ),
                client_address=credentials.client_address,
                cache_allowed=is_active,
            )
        )
        if verification.retry_after_seconds is not None:
            return PasswordAuthenticationThrottled(
                retry_after_seconds=verification.retry_after_seconds
            )
        if stored is None or not is_active or not verification.matched:
            return PasswordAuthenticationInvalid()
        return PasswordAuthenticated(
            principal=AuthenticatedPrincipal(
                user_id=stored.user_id, account=stored.account
            )
        )
