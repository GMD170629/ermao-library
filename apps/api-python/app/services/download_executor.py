from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import unicodedata
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from urllib.parse import unquote, urlencode, urlparse
from urllib.request import Request as UrlRequest
from uuid import uuid4

import httpx
from sqlalchemy import select, update
from sqlalchemy.orm import Session

from app.bootstrap.download import (
    claim_download_task_command,
    finalize_download_task_command,
)
from app.bootstrap.imports import save_uploaded_files
from app.bootstrap.outbound_http import current_outbound_sessions, read_network_proxy
from app.bootstrap.outbound_http import open_outbound as urlopen
from app.bootstrap.system import prepare_system_event
from app.core.config import Settings
from app.core.exception_diagnostics import (
    capture_exception,
    diagnostic_text,
    exception_diagnostic_boundary,
    record_exception,
)
from app.core.setting_values import decode_setting_value
from app.models import DownloadTask as Task
from app.models import TransferFile as File
from app.models import TransferImportLink as Link
from app.models.common import cuid
from app.modules.download.infrastructure.http_stream import Receiver
from app.modules.download.infrastructure.tasks import (
    find_active_download_task as find_active_download_task_row,
)
from app.modules.download.infrastructure.tasks import (
    get_download_task,
    system_setting_value,
)
from app.modules.download.infrastructure.transfers import (
    Interrupted,
    Transfers,
    checked_update,
    destination,
    proof,
)
from app.modules.download.public import DownloadWriteTransaction, TransferTarget
from app.modules.imports.domain.reflowable_formats import (
    REFLOWABLE_SOURCE_EXTENSIONS,
)
from app.modules.imports.public import (
    SUPPORTED_AUDIO_EXTS,
    SaveUploadedFilesCommand,
    UploadSource,
    is_supported_import_filename,
    safe_upload_filename,
    validate_import_file_size,
)
from app.services.import_preferences import (
    extension_is_allowed,
    load_raw_import_preferences_projection,
    matches_ignore_patterns,
    prepare_import_preferences,
)

ALLOWED_EXTENSIONS = {
    ".epub",
    ".pdf",
    ".cbr",
    ".cbz",
    ".zip",
    ".rar",
    ".cb7",
    ".7z",
    ".torrent",
    *SUPPORTED_AUDIO_EXTS,
    *REFLOWABLE_SOURCE_EXTENSIONS,
}
BLOCKED_EXTENSIONS = {
    ".exe",
    ".sh",
    ".bat",
    ".cmd",
    ".js",
    ".php",
    ".msi",
    ".com",
    ".scr",
    ".ps1",
    ".vbs",
}
ACTIVE_DOWNLOAD_STATUSES = {"queued", "downloading", "downloaded", "completed"}


@dataclass(frozen=True)
class DownloadExecutionResult:
    task: dict[str, Any]
    import_result: Any = None


@dataclass(frozen=True)
class QbittorrentConfig:
    url: str | None = None
    username: str | None = None
    password: str | None = None
    category: str | None = None
    save_path: str | None = None


def now() -> datetime:
    return datetime.now(UTC)


def remote_ref(value: Any) -> dict[str, Any]:
    if isinstance(value, dict):
        return value
    if isinstance(value, str) and value.strip():
        try:
            parsed = json.loads(value)
            return parsed if isinstance(parsed, dict) else {}
        except json.JSONDecodeError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "services.download_executor.remote_ref.failed",
                error,
            )
            return {}
    return {}


def string_value(value: Any) -> str:
    return value.strip() if isinstance(value, str) else ""


def system_setting(db: Session, key: str) -> str | None:
    value = system_setting_value(db, key)
    if value is None:
        return None
    parsed = decode_setting_value(value)
    return string_value(parsed) or None


def qbittorrent_config(db: Session, settings: Settings) -> QbittorrentConfig:
    return QbittorrentConfig(
        url=system_setting(db, "download.qbittorrent.url") or settings.qbittorrent_url,
        username=system_setting(db, "download.qbittorrent.username")
        or settings.qbittorrent_username,
        password=system_setting(db, "download.qbittorrent.password")
        or settings.qbittorrent_password,
        category=system_setting(db, "download.qbittorrent.category")
        or settings.qbittorrent_category,
        save_path=system_setting(db, "download.qbittorrent.savePath")
        or settings.qbittorrent_save_path,
    )


def infer_download_task_type(provider_type: str, download_meta: Any) -> str:
    meta = remote_ref(download_meta)
    if string_value(meta.get("downloadUrl")):
        return "http"
    if provider_type in {"pt_rss", "torrent"}:
        return (
            "blackhole"
            if meta.get("type") == "blackhole"
            or meta.get("kind") == "blackhole"
            or string_value(meta.get("blackholePath"))
            else "torrent"
        )
    if provider_type in {"http", "rss", "comic_api"}:
        return "http"
    return "manual"


def has_usable_download_meta(provider_type: str, download_meta: Any) -> bool:
    meta = remote_ref(download_meta)
    if string_value(meta.get("downloadUrl")):
        return True
    return provider_type == "pt_rss" and bool(
        string_value(meta.get("magnetUrl"))
        or string_value(meta.get("torrentUrl"))
        or string_value(meta.get("blackholePath"))
    )


def create_remote_ref_from_search_record(record: dict[str, Any]) -> dict[str, Any]:
    download_meta = remote_ref(record.get("downloadMeta"))
    return {
        "providerType": record.get("providerType"),
        "externalId": record.get("externalId"),
        "externalUrl": record.get("externalUrl"),
        "format": record.get("format"),
        "size": record.get("size"),
        "downloadMeta": download_meta,
        **download_meta,
    }


def sanitize_filename(value: str) -> str:
    base = unicodedata.normalize("NFKC", Path(value).name)
    base = re.sub(r'[<>:"/\\|?*\x00-\x1F]', "_", base)
    base = re.sub(r"^\.+", "", base)
    base = re.sub(r"\s+", " ", base).strip()
    return base[:180] or "download"


def assert_allowed_extension(filename: str) -> None:
    ext = Path(filename).suffix.lower()
    if not ext:
        raise ValueError("下载文件缺少扩展名")
    if ext in BLOCKED_EXTENSIONS or ext not in ALLOWED_EXTENSIONS:
        raise ValueError(f"不允许下载 {ext[1:]} 文件")


def filename_from_content_disposition(header: str | None) -> str:
    if not header:
        return ""
    utf8_match = re.search(r"filename\*\s*=\s*UTF-8''([^;]+)", header, re.IGNORECASE)
    if utf8_match:
        return unquote(utf8_match.group(1).strip('"'))
    plain_match = re.search(r'filename\s*=\s*("?)([^";]+)\1', header, re.IGNORECASE)
    return plain_match.group(2) if plain_match else ""


def filename_from_url(value: str) -> str:
    parsed = urlparse(value)
    return unquote(Path(parsed.path).name) if parsed.path else ""


def unique_download_path(filename: str, root: Path) -> Path:
    directory = root.expanduser().resolve()
    directory.mkdir(parents=True, exist_ok=True)
    sanitized = sanitize_filename(filename)
    parsed = Path(sanitized)
    stem = sanitize_filename(parsed.stem) or "download"
    suffix = parsed.suffix
    index = 0
    while True:
        candidate = (
            directory / f"{stem}{suffix}"
            if index == 0
            else directory / f"{stem}-{index}{suffix}"
        )
        resolved = candidate.resolve()
        if directory != resolved and directory not in resolved.parents:
            raise ValueError("下载路径越界")
        if not resolved.exists():
            return resolved
        index += 1


def task_save_root(task: dict[str, Any]) -> Path:
    raw = string_value(task.get("savePath"))
    if raw:
        root = Path(raw).expanduser().resolve()
        if root.exists() and root.is_dir():
            return root
    raise ValueError("下载任务缺少保存目录")


def _temporary_download_path(target_path: Path) -> Path:
    return target_path.with_name(f".{target_path.name}.{uuid4().hex}.part")


def _publish_text_file(target_path: Path, content: str) -> Path:
    temporary_path = _temporary_download_path(target_path)
    try:
        temporary_path.write_text(content, encoding="utf-8")
        if temporary_path.stat().st_size <= 0:
            raise ValueError("下载文件为空")
        os.replace(temporary_path, target_path)
    finally:
        temporary_path.unlink(missing_ok=True)
    return target_path


def execute_http_download(settings: Settings, task: dict[str, Any]) -> Path:
    """Compatibility for standalone downloads, including torrent descriptors."""
    ref = remote_ref(task.get("remoteRef"))
    url = string_value(ref.get("downloadUrl"))
    root = task_save_root(task)
    part = _temporary_download_path(root / "download")
    name = ""

    def opened(
        response: httpx.Response, validator: str | None, total: int | None
    ) -> None:
        nonlocal name
        name = download_name(response, ref, task)
        assert_allowed_extension(name)

    with current_outbound_sessions()() as session:
        snapshot = read_network_proxy(session)
    try:
        size = asyncio.run(
            Receiver(
                snapshot, part, None, opened, lambda _: None, lambda: True
            ).receive(url)
        )
        with part.open("rb") as stream:
            return save_uploaded_files(
                SaveUploadedFilesCommand(root, (UploadSource(name, stream, size),))
            )[0].path
    finally:
        part.unlink(missing_ok=True)


def download_name(
    response: httpx.Response, ref: dict[str, Any], task: dict[str, Any]
) -> str:
    return safe_upload_filename(
        string_value(ref.get("filename"))
        or filename_from_content_disposition(
            response.headers.get("content-disposition")
        )
        or filename_from_url(str(response.url))
        or string_value(task.get("displayName"))
    )


def execute_blackhole(settings: Settings, task: dict[str, Any]) -> Path:
    filename = sanitize_filename(f"{task.get('displayName') or task.get('id')}.txt")
    target_path = unique_download_path(filename, task_save_root(task))
    note = "\n".join(
        [
            "Blackhole download placeholder",
            f"Task: {task.get('id')}",
            f"Title: {task.get('displayName')}",
            f"Created: {now().isoformat()}",
            "",
            "This task type is a placeholder. No external BT client was invoked.",
        ]
    )
    return _publish_text_file(target_path, note)


def qbittorrent_endpoint(config: QbittorrentConfig, path: str) -> str:
    base = string_value(config.url)
    if not base:
        raise ValueError("qBittorrent URL 未配置")
    return f"{base.rstrip('/')}/{path.lstrip('/')}"


def qbittorrent_request(
    config: QbittorrentConfig,
    path: str,
    payload: dict[str, str],
    cookie: str | None = None,
) -> tuple[int, str, str | None]:
    data = urlencode(payload).encode("utf-8")
    headers = {"Content-Type": "application/x-www-form-urlencoded"}
    if cookie:
        headers["Cookie"] = cookie
    request = UrlRequest(
        qbittorrent_endpoint(config, path), data=data, headers=headers, method="POST"
    )
    with urlopen(request, timeout=30) as response:
        body = response.read().decode("utf-8", "replace")
        return response.status, body, response.headers.get("set-cookie")


def qbittorrent_cookie(config: QbittorrentConfig) -> str | None:
    username = string_value(config.username)
    password = string_value(config.password)
    if not username and not password:
        return None
    status, body, cookie = qbittorrent_request(
        config, "/api/v2/auth/login", {"username": username, "password": password}
    )
    if status != 200 or body.strip().lower() not in {"ok", "ok.", ""}:
        raise ValueError("qBittorrent 登录失败")
    return cookie


def execute_qbittorrent_task(
    settings: Settings,
    config: QbittorrentConfig,
    task: dict[str, Any],
    torrent_ref: str,
    ref_type: str,
) -> Path:
    cookie = qbittorrent_cookie(config)
    payload = {"urls": torrent_ref, "paused": "false"}
    category = string_value(config.category)
    save_path = string_value(config.save_path)
    if category:
        payload["category"] = category
    if save_path:
        payload["savepath"] = save_path
    status, body, _cookie = qbittorrent_request(
        config, "/api/v2/torrents/add", payload, cookie
    )
    if status < 200 or status >= 300 or body.strip().lower() in {"fails.", "fail"}:
        raise ValueError(f"qBittorrent 提交失败：{body.strip() or status}")
    filename = ensure_suffix(
        string_value(task.get("displayName"))
        or string_value(task.get("id"))
        or "torrent",
        ".qbittorrent.json",
    )
    target_path = unique_download_path(filename, task_save_root(task))
    return _publish_text_file(
        target_path,
        json.dumps(
            {
                "type": "qbittorrent_submission",
                "taskId": task.get("id"),
                "title": task.get("displayName"),
                "refType": ref_type,
                "ref": torrent_ref,
                "category": category or None,
                "savePath": save_path or None,
                "expectedName": string_value(task.get("displayName")) or None,
                "submittedAt": now().isoformat(),
                "message": "任务已提交到 qBittorrent。下载完成后请从客户端保存目录导入成品文件。",
            },
            ensure_ascii=False,
            indent=2,
        ),
    )


def ensure_suffix(filename: str, suffix: str) -> str:
    return (
        filename if Path(filename).suffix.lower() == suffix else f"{filename}{suffix}"
    )


def execute_torrent_task(
    settings: Settings, task: dict[str, Any], qbit: QbittorrentConfig
) -> Path:
    ref = remote_ref(task.get("remoteRef"))
    torrent_url = string_value(ref.get("torrentUrl"))
    if torrent_url:
        if string_value(qbit.url):
            return execute_qbittorrent_task(
                settings, qbit, task, torrent_url, "torrentUrl"
            )
        return execute_http_download(
            settings,
            {
                **task,
                "remoteRef": {
                    **ref,
                    "downloadUrl": torrent_url,
                    "filename": ensure_suffix(
                        string_value(ref.get("filename"))
                        or string_value(task.get("displayName"))
                        or "download",
                        ".torrent",
                    ),
                },
            },
        )

    magnet_url = string_value(ref.get("magnetUrl"))
    if magnet_url:
        if not magnet_url.startswith("magnet:?"):
            raise ValueError("magnetUrl 格式不正确")
        if string_value(qbit.url):
            return execute_qbittorrent_task(
                settings, qbit, task, magnet_url, "magnetUrl"
            )
        filename = ensure_suffix(
            string_value(ref.get("filename"))
            or string_value(task.get("displayName"))
            or string_value(ref.get("externalId"))
            or str(task.get("id") or "torrent"),
            ".magnet",
        )
        target_path = unique_download_path(filename, task_save_root(task))
        return _publish_text_file(target_path, magnet_url)

    blackhole_path = string_value(ref.get("blackholePath"))
    if blackhole_path:
        return execute_blackhole(settings, task)
    raise ValueError("torrent 下载任务缺少 torrentUrl、magnetUrl 或 blackholePath")


def run_task(
    settings: Settings, task: dict[str, Any], qbit: QbittorrentConfig | None
) -> Path:
    task_type = task.get("type")
    if task_type == "http":
        return execute_http_download(settings, task)
    if task_type == "blackhole":
        return execute_blackhole(settings, task)
    if task_type == "torrent" and qbit is not None:
        return execute_torrent_task(settings, task, qbit)
    raise ValueError(f"下载类型 {task_type} 暂未支持")


def error_summary(error: Exception) -> str:
    return diagnostic_text(error)[:500]


def execute_download_task(
    db: Session,
    settings: Settings,
    task_id: str,
    *,
    stopping: Callable[[], bool] | None = None,
) -> DownloadExecutionResult:
    with exception_diagnostic_boundary(
        logging.getLogger(__name__), "download.task_failed"
    ):
        try:
            task = get_download_task(db, task_id)
            db.close()
            if not task:
                raise ValueError("下载任务不存在")
            if task.get("status") not in {"queued", "failed", "PENDING", "FAILED"}:
                return DownloadExecutionResult(task)
            qbit = (
                qbittorrent_config(db, settings) if task["type"] == "torrent" else None
            )
            db.close()
            claim_timestamp = now()
            claimed = claim_download_task_command(
                db, task_id, timestamp=claim_timestamp
            )
            if claimed is None:
                return DownloadExecutionResult(task)
            task = claimed
            if task["type"] == "http" and task.get("actorId"):
                return execute_transfer(db, settings, task, stopping)
            try:
                file_path = run_task(settings, {**task, "status": "downloading"}, qbit)
                prepared_event = prepare_system_event(
                    source="download",
                    action="completed",
                    message="下载完成，等待后台导入",
                    metadata={
                        "status": "downloaded",
                        "filePath": str(file_path),
                        "displayName": str(task.get("displayName") or ""),
                    },
                )
                completed_at = now()
                updated = finalize_download_task_command(
                    db,
                    task_id,
                    values={
                        "status": "downloaded",
                        "progress": 100,
                        "filePath": str(file_path),
                        "savePath": str(file_path.parent),
                        "errorMessage": None,
                        "updatedAt": completed_at,
                    },
                    event=prepared_event,
                )
                return DownloadExecutionResult(updated or task)
            except Exception as exc:  # noqa: BLE001 - task boundary persists failure state.
                capture_exception(exc, persist=False)
                record_exception(
                    logging.getLogger(__name__),
                    "services.download_executor.execute_download_task.failed",
                    exc,
                )
                summary = error_summary(exc)
                prepared_event = prepare_system_event(
                    source="download",
                    action="failed",
                    level="error",
                    message="下载失败",
                    metadata={
                        "status": "failed",
                        "errorMessage": summary,
                        "displayName": str(task.get("displayName") or ""),
                    },
                )
                failed_at = now()
                updated = finalize_download_task_command(
                    db,
                    task_id,
                    values={
                        "status": "failed",
                        "errorMessage": summary,
                        "updatedAt": failed_at,
                    },
                    event=prepared_event,
                )
                return DownloadExecutionResult(updated or task)
        finally:
            db.close()


def find_active_download_task(db: Session, record_id: str) -> dict[str, Any] | None:
    return find_active_download_task_row(db, record_id)


def execute_transfer(
    db: Session,
    settings: Settings,
    task: dict[str, Any],
    stopping: Callable[[], bool] | None,
) -> DownloadExecutionResult:
    tid = task["id"]
    target = TransferTarget(task["libraryId"], task["targetDirectory"] or "")
    actor = task["actorId"]
    ref = remote_ref(task.get("remoteRef"))
    part = settings.resolved_storage_root / "transfers" / "downloads" / (tid + ".part")
    try:
        base, directory = destination(db, actor, target)
        if str(directory) != task["savePath"]:
            raise ValueError("TRANSFER_TARGET_CHANGED")
        snapshot = read_network_proxy(db)
        preferences = prepare_import_preferences(
            load_raw_import_preferences_projection(db)
        )
        file = db.execute(
            select(
                File.id,
                File.relative_path,
            ).where(File.task_id == tid)
        ).one_or_none()
        db.close()
        part.parent.mkdir(parents=True, exist_ok=True)
        fid = file.id if file else cuid()
        name = file.relative_path if file else ""
        total = task.get("totalBytes")

        def running() -> bool:
            if stopping and stopping():
                return False
            try:
                return (
                    db.scalar(select(Task.status).where(Task.id == tid))
                    == "downloading"
                )
            finally:
                db.close()

        def opened(
            response: httpx.Response, validator: str | None, length: int | None
        ) -> None:
            nonlocal name, total
            name = download_name(response, ref, task)
            total = length
            if not is_supported_import_filename(Path(name)):
                raise ValueError("UNSUPPORTED_IMPORT_FILE")
            if not extension_is_allowed(
                Path(name), preferences
            ) or matches_ignore_patterns(directory / name, preferences.ignore_patterns):
                raise ValueError("IMPORT_FILE_IGNORED")
            if total is not None:
                validate_import_file_size(total)
            file_update = (
                update(File)
                .where(File.id == fid)
                .values(relative_path=name, status="TRANSFERRING", error_code=None)
            )
            new_file = (
                None
                if file
                else File(
                    id=fid,
                    task_id=tid,
                    relative_path=name,
                    status="TRANSFERRING",
                    staging_path=str(part),
                )
            )
            started = task.get("startedAt") or now()
            with DownloadWriteTransaction(db):
                checked_update(
                    db,
                    tid,
                    "downloading",
                    display_name=name,
                    total_bytes=length,
                    resume_data={"validator": validator},
                    started_at=started,
                )
                if new_file is None:
                    db.execute(file_update)
                else:
                    db.add(new_file)

        def checkpoint(count: int) -> None:
            validate_import_file_size(count)
            with DownloadWriteTransaction(db):
                checked_update(
                    db,
                    tid,
                    "downloading",
                    transferred_bytes=count,
                    progress=count * 100 / total if total else None,
                )

        resume = task.get("resumeData") or {}
        if (
            file
            and resume.get("complete")
            and part.is_file()
            and resume.get("proof") == proof(part)
        ):
            size = part.stat().st_size
        else:
            receiver = Receiver(
                snapshot, part, resume.get("validator"), opened, checkpoint, running
            )
            size = asyncio.run(receiver.receive(string_value(ref.get("downloadUrl"))))
        evidence = proof(part)
        file_update = (
            update(File)
            .where(File.id == fid)
            .values(status="TRANSFERRED", size_bytes=size)
        )
        with DownloadWriteTransaction(db):
            checked_update(
                db,
                tid,
                "downloading",
                status="transferred",
                resume_data={"complete": True, "proof": evidence},
            )
            db.execute(file_update)
        if destination(db, actor, target) != (base, directory):
            raise ValueError("TRANSFER_TARGET_CHANGED")
        directory.mkdir(exist_ok=True, parents=True)
        with DownloadWriteTransaction(db):
            checked_update(db, tid, "transferred", status="publishing")
        with part.open("rb") as stream:
            Transfers(db).publish(
                tid,
                target.library_id,
                base,
                directory,
                (UploadSource(name, stream, size),),
                (fid,),
            )
        part.unlink(missing_ok=True)
    except Interrupted as exc:
        capture_exception(exc)
        db.close()
        status = db.scalar(select(Task.status).where(Task.id == tid))
        db.close()
        if status == "downloading" and stopping and stopping():
            with DownloadWriteTransaction(db):
                checked_update(db, tid, "downloading", status="queued")
        if status == "cancelled":
            part.unlink(missing_ok=True)
        if status == "paused" and part.exists():
            count = part.stat().st_size
            task_update = (
                update(Task)
                .where(Task.id == tid, Task.status == "paused")
                .values(transferred_bytes=count)
            )
            with DownloadWriteTransaction(db):
                db.execute(task_update)
    except Exception as exc:  # noqa: BLE001 - isolate a transfer and retain the publication boundary
        capture_exception(exc, persist=False)
        record_exception(logging.getLogger(__name__), "transfer.execution_failed", exc)
        db.close()
        state = db.scalar(select(Task.status).where(Task.id == tid))
        db.close()
        if state in ("downloading", "transferred", "publishing"):
            code = (
                "PUBLICATION_UNCERTAIN"
                if state == "publishing"
                else getattr(exc, "code", "TRANSFER_FAILED")
            )
            task_update = (
                update(Task)
                .where(Task.id == tid, Task.status == state)
                .values(status="failed", error_code=code, error_message=str(exc))
                .returning(Task.id)
            )
            file_update = (
                update(File)
                .where(File.task_id == tid, File.status != "PUBLISHED")
                .values(status="FAILED", error_code=code)
            )
            with DownloadWriteTransaction(db):
                if db.scalar(task_update) is not None:
                    db.execute(file_update)
        if state == "downloaded":
            part.unlink(missing_ok=True)
    result = get_download_task(db, tid) or task
    db.close()
    return DownloadExecutionResult(result)


def recover_transfers(db: Session, settings: Settings) -> None:
    rows = db.execute(
        select(
            Task.id,
            Task.status,
            Task.library_id,
            Task.actor_id,
            Task.target_directory,
            Task.save_path,
        ).where(
            Task.actor_id.is_not(None),
            Task.library_id.is_not(None),
            Task.status.in_(
                ("receiving", "downloading", "transferred", "publishing", "downloaded")
            ),
            Task.error_code.is_(None),
        )
    ).all()
    db.close()
    for row in rows:
        if row.status == "receiving":
            with DownloadWriteTransaction(db):
                checked_update(
                    db,
                    row.id,
                    row.status,
                    status="failed",
                    error_code="UPLOAD_INTERRUPTED",
                )
            continue
        if row.status in ("downloading", "transferred"):
            with DownloadWriteTransaction(db):
                checked_update(db, row.id, row.status, status="queued")
            continue
        files = db.execute(
            select(File.id, File.published_path, File.publication_proof).where(
                File.task_id == row.id,
                ~select(Link.id).where(Link.transfer_file_id == File.id).exists(),
            )
        ).all()
        db.close()
        if not files:
            continue
        try:
            base, directory = destination(
                db,
                row.actor_id,
                TransferTarget(row.library_id, row.target_directory or ""),
            )
            if str(directory) != row.save_path:
                raise ValueError("TRANSFER_TARGET_CHANGED")
            confirmed = []
            for file in files:
                if file.published_path and file.publication_proof:
                    path = (base / file.published_path).resolve()
                    if (
                        path.is_relative_to(base)
                        and path.is_file()
                        and proof(path) == file.publication_proof
                    ):
                        confirmed.append(file.id)
            file_update = (
                update(File)
                .where(File.id.in_(confirmed))
                .values(status="PUBLISHED", published_at=now())
            )
            timestamp = now()
            with DownloadWriteTransaction(db):
                db.execute(file_update)
                if len(confirmed) == len(files):
                    checked_update(
                        db,
                        row.id,
                        row.status,
                        status="downloaded",
                        completed_at=timestamp,
                        progress=100,
                    )
                else:
                    checked_update(
                        db,
                        row.id,
                        row.status,
                        status="failed",
                        error_code="PUBLICATION_UNCERTAIN",
                    )
            if confirmed:
                Transfers(db).rescan(row.id, row.library_id)
                if len(confirmed) == len(files):
                    (
                        settings.resolved_storage_root
                        / "transfers"
                        / "downloads"
                        / (row.id + ".part")
                    ).unlink(missing_ok=True)
        except Exception as exc:  # noqa: BLE001 - retain uncertain results without blocking other tasks
            capture_exception(exc, persist=False)
            record_exception(
                logging.getLogger(__name__), "transfer.recovery_failed", exc
            )
            db.close()
            task_update = (
                update(Task)
                .where(Task.id == row.id, Task.error_code.is_(None))
                .values(
                    status="failed",
                    error_code="PUBLICATION_UNCERTAIN",
                    error_message=str(exc),
                )
            )
            with DownloadWriteTransaction(db):
                db.execute(task_update)
