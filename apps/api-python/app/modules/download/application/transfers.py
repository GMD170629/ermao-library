"""Stable acquisition boundary. No transport, filesystem or ORM dependencies."""

from dataclasses import dataclass
from typing import BinaryIO, Protocol, TypedDict

from app.modules.imports.public import SavedUploadFile, SaveUploadedFilesCommand


@dataclass(frozen=True, slots=True)
class TransferTarget:
    library_id: str
    directory: str = ""


@dataclass(frozen=True, slots=True)
class TransferSession:
    session_id: str
    actor_id: str
    target: TransferTarget


class SessionUpload(Protocol):
    def receive(
        self, session: TransferSession, filename: str, stream: BinaryIO
    ) -> str: ...


@dataclass(frozen=True, slots=True)
class DownloadDescriptor:
    url: str
    filename: str | None = None
    source_id: str | None = None
    record_id: str | None = None


@dataclass(frozen=True, slots=True)
class TransferFile:
    id: str
    relative_path: str
    directory: bool = False


class TransferRepository(Protocol):
    def enqueue(
        self,
        actor_id: str,
        target: TransferTarget,
        descriptor: DownloadDescriptor,
        request_id: str | None,
    ) -> str: ...


class TransferExecutor(Protocol):
    def execute(self, task_id: str) -> None: ...


class TransferPublisher(Protocol):
    def __call__(
        self, command: SaveUploadedFilesCommand
    ) -> tuple[SavedUploadFile, ...]: ...


class TransferImportPort(Protocol):
    def register(
        self, task_id: str, library_id: str, files: tuple[TransferFile, ...]
    ) -> str: ...


class TransferResultPort(Protocol):
    def files(self, task_id: str, library_id: str) -> list["FileResult"]: ...


@dataclass(frozen=True, slots=True)
class FileResult:
    relativePath: str
    publicationStatus: str
    scanTaskId: str | None
    scanStatus: str | None
    importStatus: str | None
    bookIds: tuple[str, ...]
    errorCode: str | None
    originalPath: str | None = None
    sizeBytes: int | None = None


class TransferTask(TypedDict):
    id: str
    origin: str
    displayName: str
    targetDirectory: str
    libraryName: str
    fileCount: int
    importStatus: str | None
    sessionId: str | None
    libraryId: str
    totalBytes: int | None
    transferredBytes: int
    errorCode: str | None
    transferStatus: str


def transition(task: TransferTask, action: str) -> tuple[tuple[str, ...], str]:
    if task["origin"] not in ("HTTP", "SOURCE", "LEGACY") or task["errorCode"] in (
        "PUBLICATION_UNCERTAIN",
        "SCAN_REGISTRATION_FAILED",
    ):
        raise ValueError("INVALID_TRANSFER_ACTION")
    rules = {
        "pause": (("queued", "downloading"), "paused"),
        "resume": (("paused",), "queued"),
        "cancel": (
            ("queued", "downloading", "paused", "failed", "transferred"),
            "cancelled",
        ),
        "retry": (("failed", "cancelled"), "queued"),
    }
    return rules[action]
