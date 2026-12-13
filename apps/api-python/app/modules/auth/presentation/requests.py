from typing import Annotated, Literal

from pydantic import AfterValidator, BaseModel, ConfigDict, Field, field_validator

from app.modules.auth.application.password_authentication import (
    MAX_ACCOUNT_LENGTH,
    normalize_login_account,
)


def _required_account(value: str) -> str:
    account = normalize_login_account(value)
    if not account:
        raise ValueError("请输入账号")
    return account


def _new_account(value: str) -> str:
    if len(value) > MAX_ACCOUNT_LENGTH:
        raise ValueError("账号长度不能超过 16 个字符")
    return value


LoginAccount = Annotated[str, AfterValidator(_required_account)]
NewAccount = Annotated[LoginAccount, AfterValidator(_new_account)]
NewPassword = Annotated[str, Field(min_length=6, max_length=128)]


class LoginRequest(BaseModel):
    account: LoginAccount
    password: str = Field(min_length=1, max_length=128)


class SetupRequest(BaseModel):
    name: str = Field(default="管理员", min_length=1, max_length=40)
    account: NewAccount
    password: NewPassword
    locale: Literal["zh-CN", "en-US"] = "zh-CN"

    @field_validator("name", mode="before")
    @classmethod
    def normalize_name(cls, value: str) -> str:
        return value.strip()


class UpdateNameRequest(BaseModel):
    name: str = Field(min_length=1, max_length=40)

    @field_validator("name", mode="before")
    @classmethod
    def normalize_name(cls, value: str) -> str:
        return value.strip()


class UpdateAccountRequest(BaseModel):
    account: NewAccount
    current_password: str = Field(alias="currentPassword", min_length=1, max_length=128)


class UpdatePasswordRequest(BaseModel):
    current_password: str = Field(alias="currentPassword", min_length=1, max_length=128)
    new_password: NewPassword = Field(alias="newPassword")


class PasswordResetRequest(BaseModel):
    account: LoginAccount


class PasswordResetConfirmRequest(BaseModel):
    token: str = Field(min_length=32, max_length=256)
    new_password: NewPassword = Field(alias="newPassword")


class AdminCreateUserRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    name: str = Field(min_length=1, max_length=40)
    account: NewAccount
    password: NewPassword
    role: Literal["admin", "member"] = "member"
    can_manage_system: bool = Field(default=False, alias="canManageSystem")
    can_view_manual_imports: bool = Field(default=False, alias="canViewManualImports")
    library_ids: list[str] = Field(
        default_factory=list, alias="libraryIds", max_length=500
    )
    locale: Literal["zh-CN", "en-US"] = "zh-CN"

    @field_validator("name", mode="before")
    @classmethod
    def normalize_admin_name(cls, value: str) -> str:
        return value.strip()

    @field_validator("library_ids")
    @classmethod
    def normalize_folder_ids(cls, value: list[str]) -> list[str]:
        return list(
            dict.fromkeys(str(item).strip() for item in value if str(item).strip())
        )


class AdminUpdateUserRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    name: str | None = Field(default=None, min_length=1, max_length=40)
    account: LoginAccount | None = None
    role: Literal["admin", "member"] | None = None
    status: Literal["active", "disabled"] | None = None
    can_manage_system: bool | None = Field(default=None, alias="canManageSystem")
    can_view_manual_imports: bool | None = Field(
        default=None, alias="canViewManualImports"
    )
    library_ids: list[str] | None = Field(
        default=None, alias="libraryIds", max_length=500
    )
    locale: Literal["zh-CN", "en-US"] | None = None

    @field_validator("name", mode="before")
    @classmethod
    def normalize_optional_admin_name(cls, value: str | None) -> str | None:
        return value.strip() if isinstance(value, str) else value

    @field_validator("library_ids")
    @classmethod
    def normalize_optional_folder_ids(cls, value: list[str] | None) -> list[str] | None:
        if value is None:
            return None
        return list(
            dict.fromkeys(str(item).strip() for item in value if str(item).strip())
        )


class AdminSetPasswordRequest(BaseModel):
    password: NewPassword


class AdminDeleteUserRequest(BaseModel):
    confirmation: str = Field(min_length=1, max_length=191)


class UpdateUserPreferencesRequest(BaseModel):
    model_config = ConfigDict(populate_by_name=True)

    preferences: dict[str, object]
