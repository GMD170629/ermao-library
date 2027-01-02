"""Wire shape of account and book deltas. A null field restores inheritance."""

from __future__ import annotations

import re
from typing import Annotated, Literal, Self, get_args

from fastapi import Path
from pydantic import Field, StringConstraints, model_validator

from app.contracts.reader_progress import ReaderV5WireModel
from app.modules.reader.presentation.reader_preference_fields_generated import (
    BOUNDS,
    ENUMS,
    INPUT_ACTIONS,
    LIBRARY_FIELDS,
    SYNC_FIELDS,
)
from app.modules.reader.presentation.v5_schemas import ReaderV5JsonValue

_ID = r"^[A-Za-z0-9_-]+$"
FileId = Annotated[str, Path(pattern=_ID)]
Asset = Annotated[str, StringConstraints(pattern=_ID)]
Color = Annotated[str, StringConstraints(pattern=r"^#[0-9a-fA-F]{6}$")]
Texture = Literal[
    "none", "paper", "linen", "grid", "lines", "dots", "mist", "dusk", "aurora"
]


class _Font(ReaderV5WireModel):
    id: Asset
    name: str = Field(pattern=r"\S")


class _Theme(_Font):
    base: str
    background: Color
    color: Color
    link: Color
    texture: Texture
    background_id: Asset | Literal[""] = Field(alias="backgroundId")
    panel: Color | Literal[""] = ""
    panelText: Color | Literal[""] = ""
    accent: Color | Literal[""] = ""


def _valid(name: str, value: ReaderV5JsonValue) -> bool:
    kind = SYNC_FIELDS.get(name)
    if kind is None:
        return False
    if value is None:
        return True
    if kind == "Boolean":
        return isinstance(value, bool)
    if kind in ("Double", "Int"):
        if isinstance(value, bool) or not isinstance(value, (float, int)):
            return False
        if kind == "Int" and not isinstance(value, int):
            return False
        if name == "epub.fontWeight":
            return value in (400, 500, 700)
        low, high = BOUNDS[name]
        return value >= low and (high is None or value <= high)
    if kind == "String":
        if name == "epub.personal.paper":
            return value in ("theme", "image", *get_args(Texture))
        return isinstance(value, str) and (
            value == "" or re.fullmatch(_ID, value) is not None
        )
    if name == "epub.comfort.zones":
        return (
            isinstance(value, list)
            and len(value) in (0, 9)
            and all(
                isinstance(action, str) and (not action or action in INPUT_ACTIONS)
                for action in value
            )
        )
    if name == "epub.comfort.profiles":
        return isinstance(value, dict) and all(
            isinstance(profile, dict)
            and profile.keys() == {"preset", "zones", "keys"}
            and isinstance(profile["preset"], str)
            and (
                profile["preset"] == "" or profile["preset"] in ENUMS["ReaderTapZones"]
            )
            and profile["zones"] is not None
            and profile["keys"] is not None
            and _valid("epub.comfort.zones", profile["zones"])
            and _valid("epub.comfort.keys", profile["keys"])
            for profile in value.values()
        )
    if name == "epub.comfort.keys":
        return isinstance(value, dict) and all(
            key and isinstance(action, str) and action in INPUT_ACTIONS
            for key, action in value.items()
        )
    if name in LIBRARY_FIELDS:
        if not isinstance(value, list):
            return False
        ids: set[str] = set()
        for item in value:
            if name == "epub.personal.themes":
                theme = _Theme.model_validate(item)
                if theme.base not in ENUMS["ReaderTheme"]:
                    return False
                ids.add(theme.id)
            else:
                ids.add(_Font.model_validate(item).id)
        return len(ids) == len(value)
    return value in ENUMS[kind]


class ReaderPreferencePatch(ReaderV5WireModel):
    defaults: dict[str, ReaderV5JsonValue] | None = None
    book: dict[str, ReaderV5JsonValue] | None = None

    @model_validator(mode="after")
    def validate_layers(self) -> Self:
        if LIBRARY_FIELDS.intersection(self.book or {}):
            raise ValueError("Style libraries belong to the account")
        for layer in (self.defaults, self.book):
            for key, value in (layer or {}).items():
                if not _valid(key, value):
                    raise ValueError("Invalid reading preference")
        return self


class ReaderPreferenceResponse(ReaderV5WireModel):
    ok: Literal[True]
    data: ReaderPreferencePatch


class ReaderFileStored(ReaderV5WireModel):
    ok: Literal[True]
    data: bool


class ReaderDeviceSettings(ReaderV5WireModel):
    name: str = Field(pattern=r"\S")
    values: dict[str, ReaderV5JsonValue]

    @model_validator(mode="after")
    def validate_fields(self) -> Self:
        if not self.values or any(
            value is None or not _valid(key, value)
            for key, value in self.values.items()
        ):
            raise ValueError("Invalid device settings")
        return self


class ReaderDeviceInfo(ReaderV5WireModel):
    id: Asset
    name: str
    updated: int


class ReaderDevices(ReaderV5WireModel):
    ok: Literal[True]
    data: list[ReaderDeviceInfo]


class ReaderDeviceResponse(ReaderV5WireModel):
    ok: Literal[True]
    data: ReaderDeviceSettings


class ReaderDeviceMissingFiles(ReaderV5WireModel):
    ok: Literal[True]
    data: list[Asset]
