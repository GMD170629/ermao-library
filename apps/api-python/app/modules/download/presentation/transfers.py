from collections.abc import Callable
from dataclasses import replace
from typing import Annotated

from fastapi import APIRouter, Depends, Query, Request
from pydantic import AnyHttpUrl
from sqlalchemy.orm import Session

from app.api.deps import require_user
from app.api.typed_route import TypedContractRoute
from app.bootstrap.download import Transfers, WifiGrants, wifi_digest
from app.contracts.http import HttpContractModel, SuccessEnvelope
from app.core.config import Settings, get_settings
from app.core.exception_diagnostics import capture_exception
from app.core.i18n import configured_locale
from app.db.session import get_db
from app.models.common import db_timestamp
from app.modules.download.application.transfers import (
    DownloadDescriptor,
    FileResult,
    TransferTarget,
)
from app.schemas.responses import fail

router = APIRouter(tags=["transfers"], route_class=TypedContractRoute)


class CreateHttp(HttpContractModel):
    libraryId: str
    targetDirectory: str = ""
    url: AnyHttpUrl
    filename: str | None = None
    requestId: str | None = None


class Summary(HttpContractModel):
    id: str
    origin: str
    displayName: str
    targetDirectory: str
    libraryName: str
    fileCount: int
    importStatus: str | None
    sessionId: str | None
    transferStatus: str
    libraryId: str
    totalBytes: int | None
    transferredBytes: int
    errorCode: str | None


class Detail(Summary):
    bookTitles: dict[str, str]
    files: list[FileResult]


class Page(HttpContractModel):
    items: list[Summary]
    page: int
    pageSize: int


class Context:
    def __init__(
        self,
        request: Request,
        db: Session = Depends(get_db),
        settings: Settings = Depends(get_settings),
    ):
        user, self.error = require_user(db, request, settings)
        self.actor = user.id if user else ""
        self.store = Transfers(db)
        self.db = db
        self.storage = settings.resolved_storage_root
        db.close()

    def detail(self, tid: str):
        details: dict[str, list[FileResult]] = {}
        items = self.store.summaries(self.actor, tid, details=details)
        if not items:
            raise LookupError("TRANSFER_NOT_FOUND")
        return SuccessEnvelope(
            data=Detail(
                **items[0],
                files=details[tid],
                bookTitles=self.store.book_titles(details[tid]),
            )
        )

    def run(self, operation: Callable):
        if self.error:
            return self.error
        try:
            return operation()
        except (LookupError, ValueError) as exc:
            capture_exception(exc)
            messages = {
                "WIFI_SESSION_NOT_FOUND": (
                    "传书链接已失效",
                    "Transfer link unavailable",
                ),
                "LIBRARY_NOT_FOUND": ("书库不存在或无权访问", "Library unavailable"),
                "TRANSFER_NOT_FOUND": ("未找到传输任务", "Transfer not found"),
                "INVALID_TARGET_DIRECTORY": (
                    "目标目录无效",
                    "Invalid target directory",
                ),
                "TRANSFER_REQUEST_CONFLICT": (
                    "请求标识已用于其他文件或目录",
                    "Request ID already used for another file or directory",
                ),
                "NO_PUBLISHED_FILES": (
                    "没有可扫描的已保存文件",
                    "No published files to scan",
                ),
                "INVALID_TRANSFER_ACTION": (
                    "该任务不支持此操作",
                    "Action unavailable for this transfer",
                ),
                "INVALID_TRANSFER_STATE": (
                    "当前任务状态不支持此操作",
                    "Action unavailable in the current state",
                ),
            }
            code = str(exc)
            if code not in messages:
                raise
            return fail(
                messages[code][1 if configured_locale(self.db) == "en-US" else 0],
                404 if isinstance(exc, LookupError) else 400,
                code=code,
            )


Ctx = Annotated[Context, Depends()]


@router.get("/transfers", response_model=SuccessEnvelope[Page])
def listing(ctx: Ctx, page: int = Query(1, ge=1), pageSize: int = Query(30, ge=1)):
    return ctx.run(
        lambda: SuccessEnvelope(
            data=Page(
                items=[
                    Summary.model_validate(item)
                    for item in ctx.store.summaries(ctx.actor, page=page, size=pageSize)
                ],
                page=page,
                pageSize=pageSize,
            )
        )
    )


@router.post("/transfers/http", response_model=SuccessEnvelope[Detail], status_code=201)
def create(body: CreateHttp, ctx: Ctx):
    return ctx.run(
        lambda: ctx.detail(
            ctx.store.enqueue(
                ctx.actor,
                TransferTarget(body.libraryId, body.targetDirectory),
                DownloadDescriptor(str(body.url), body.filename),
                body.requestId,
            )
        )
    )


@router.get("/transfers/{tid}", response_model=SuccessEnvelope[Detail])
def detail(tid: str, ctx: Ctx):
    return ctx.run(lambda: ctx.detail(tid))


@router.get("/transfers/{tid}/files", response_model=SuccessEnvelope[list[FileResult]])
def files(tid: str, ctx: Ctx):
    return ctx.run(
        lambda: SuccessEnvelope(
            data=ctx.store.files(tid, ctx.store.one(ctx.actor, tid)["libraryId"])
        )
    )


def operation(action: str):
    def perform(tid: str, ctx: Ctx):
        def execute():
            ctx.store.change(ctx.actor, tid, action, ctx.storage)
            return ctx.detail(tid)

        return ctx.run(execute)

    perform.__name__ = action + "_transfer"
    return perform


for name in ("pause", "resume", "retry", "cancel", "rescan"):
    router.add_api_route(
        "/transfers/{tid}/" + name,
        operation(name),
        methods=["POST"],
        response_model=SuccessEnvelope[Detail],
    )


class WifiTarget(HttpContractModel):
    libraryId: str
    targetDirectory: str = ""
    replaceId: str | None = None


class WifiLink(HttpContractModel):
    id: str
    token: str


class OpenSession(HttpContractModel):
    id: str
    libraryName: str
    targetDirectory: str


@router.get(
    "/transfers/wifi/sessions", response_model=SuccessEnvelope[list[OpenSession]]
)
def open_sessions(ctx: Ctx):
    return ctx.run(
        lambda: SuccessEnvelope(
            data=[
                OpenSession(id=r.id, libraryName=r.name, targetDirectory=r.directory)
                for r in WifiGrants(ctx.db).open_sessions(ctx.actor)
            ]
        )
    )


class WifiState(HttpContractModel):
    ended: bool
    device: str | None = None
    connected: bool = False
    libraryId: str
    targetDirectory: str


class SenderState(HttpContractModel):
    libraryName: str
    targetDirectory: str
    ended: bool
    items: list[Summary]
    files: list[FileResult] | None = None


@router.post(
    "/transfers/wifi/sessions",
    response_model=SuccessEnvelope[WifiLink],
    status_code=201,
)
def create_wifi(body: WifiTarget, ctx: Ctx):
    def create_link():
        sid, token = WifiGrants(ctx.db).create(
            ctx.actor,
            TransferTarget(body.libraryId, body.targetDirectory),
            body.replaceId,
        )
        return SuccessEnvelope(data=WifiLink(id=sid, token=token))

    return ctx.run(create_link)


@router.get("/transfers/wifi/sessions/{sid}", response_model=SuccessEnvelope[WifiState])
def wifi_status(sid: str, ctx: Ctx):
    def status():
        row = WifiGrants(ctx.db).owner(ctx.actor, sid)
        return SuccessEnvelope(
            data=WifiState(
                ended=bool(row.ended_at),
                device=row.device,
                connected=bool(
                    not row.ended_at
                    and row.last_seen_at
                    and (db_timestamp() - row.last_seen_at).total_seconds() < 15
                ),
                libraryId=row.library_id,
                targetDirectory=row.directory,
            )
        )

    return ctx.run(status)


@router.delete("/transfers/wifi/sessions/{sid}", response_model=SuccessEnvelope[bool])
def end_wifi(sid: str, ctx: Ctx):
    def finish():
        WifiGrants(ctx.db).end(ctx.actor, sid)
        return SuccessEnvelope(data=True)

    return ctx.run(finish)


@router.get("/wifi/sender", response_model=SuccessEnvelope[SenderState])
def sender(request: Request, taskId: str | None = None, db: Session = Depends(get_db)):
    token = request.headers.get("X-Wifi-Token", "")
    client = request.headers.get("X-Wifi-Client", "")
    try:
        row, session = WifiGrants(db).visit(
            token, client, request.headers.get("X-Wifi-Device", "Mobile")
        )
        details: dict[str, list[FileResult]] = {}
        items = Transfers(db).summaries(
            session.actor_id,
            size=None,
            session_id=session.session_id,
            client_prefix=wifi_digest(client) + ":",
            details=details,
        )
        if row.ended_at and not items:
            raise LookupError("WIFI_SESSION_NOT_FOUND")
        # A sender sees its upload names, never the recipient's later moves.
        files = details.get(taskId) if taskId else None
        return SuccessEnvelope(
            data=SenderState(
                libraryName=row.name,
                targetDirectory=row.directory,
                ended=bool(row.ended_at),
                items=[Summary.model_validate(item) for item in items],
                files=[
                    replace(file, relativePath=file.originalPath or file.relativePath)
                    for file in files
                ]
                if files is not None
                else None,
            )
        )
    except (LookupError, ValueError) as exc:
        capture_exception(exc)
        return fail(
            "传书链接已失效 / Transfer link unavailable",
            404,
            code="WIFI_SESSION_NOT_FOUND",
        )
