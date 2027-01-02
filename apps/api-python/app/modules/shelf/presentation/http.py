"""Shelf HTTP surface."""

from __future__ import annotations

import json
import logging
from datetime import UTC, datetime
from functools import partial
from time import time_ns
from typing import Any, cast

from fastapi import APIRouter, Depends, Query, Request
from fastapi.responses import Response
from sqlalchemy.orm import Session

from app.api.deps import require_user
from app.api.typed_route import TypedContractRoute
from app.bootstrap.library import bookshelf_items as get_bookshelf_items
from app.bootstrap.library import (
    get_book,
    mobile_shelf_queries,
    mobile_shelf_revision,
    shelf_books,
    smart_shelf_book_ids,
)
from app.bootstrap.shelf import mobile_shelf_headers, shelf_navigation, shelf_store
from app.contracts.mobile_catalog import (
    MobileShelf,
    MobileShelfPage,
    MobileShelfResponse,
)
from app.core.authorization import (
    AuthorizationContext,
    authorization_context,
)
from app.core.config import Settings, get_settings
from app.core.exception_diagnostics import capture_exception, record_exception
from app.db.session import get_db
from app.models.auth import User
from app.modules.library.public import (
    ReadingState,
    ShelfBookQuery,
    ShelfBookSort,
    SmartShelfCriteria,
)
from app.modules.mobile.public import SqlAlchemyServerIdentityReader
from app.modules.shelf.application import (
    ShelfReference,
    validate_collection_replacement,
    validate_member_replacement,
)
from app.modules.shelf.application.commands import ShelfWriteStore
from app.modules.shelf.application.smart_rules import (
    normalize_smart_shelf_rules as _normalize_smart_shelf_rules,
)
from app.modules.shelf.domain import (
    ShelfCollectionPolicyError,
    ShelfKind,
    validate_shelf_content,
)
from app.modules.shelf.presentation.schemas import (
    DeletedShelfResponse,
    ShelfNavigationResponse,
    ShelfResponse,
    ShelfWriteRequest,
    ShelvesResponse,
)
from app.modules.shelf.public import (
    CreateShelf,
    CreateShelfCommand,
    DeleteShelf,
    DeleteShelfCommand,
    UpdateShelf,
    UpdateShelfCommand,
)
from app.schemas.responses import fail, ok
from app.services.library_filters import normalize_filter_rules

normalize_smart_shelf_rules = partial(
    _normalize_smart_shelf_rules, normalize_filter_rules=normalize_filter_rules
)

router = APIRouter(tags=["shelf"], route_class=TypedContractRoute)

SMART_SHELF_RULE_KEYS = frozenset(
    {
        "search",
        "statuses",
        "tags",
        "authors",
        "combinator",
        "conditions",
        "includedBookIds",
    }
)


def _unsupported_rule_fields(rules: dict[str, Any]) -> list[str]:
    fields = {str(key) for key in rules if str(key) not in SMART_SHELF_RULE_KEYS}
    for condition in rules.get("conditions") or []:
        if not isinstance(condition, dict):
            continue
        _normalized, error = normalize_filter_rules(
            {"combinator": "ALL", "conditions": [condition]}
        )
        if error and error.startswith("不支持的筛选维度："):
            fields.add(str(condition.get("field") or ""))
    return sorted(fields)


def _now() -> datetime:
    return datetime.now(UTC)


def _auth(db: Session, request: Request, settings: Settings):
    return require_user(db, request, settings)


def _parse_json(value: Any, fallback: Any) -> Any:
    if value is None:
        return fallback
    if isinstance(value, (dict, list)):
        return value
    try:
        return json.loads(str(value))
    except ValueError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.shelf.presentation.http._parse_json.failed",
            error,
        )
        return fallback


def _json_text(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False)


def _validated_shelf_payload(payload: ShelfWriteRequest) -> dict[str, Any]:
    return payload.model_dump(
        by_alias=True,
        exclude_none=True,
        exclude_unset=True,
    )


def _shelf_write_store() -> ShelfWriteStore:
    """Adapt the concrete persistence module to the application port."""

    return cast(ShelfWriteStore, shelf_store)


def _get_book(db: Session, book_id: str) -> dict[str, Any] | None:
    return get_book(db, book_id)


_MOBILE_MEMBER_PAGE = 1000
_MOBILE_SMART_BATCH = 8


@router.get("/mobile/shelves", response_model=MobileShelfResponse)
def mobile_shelves(
    request: Request,
    response: Response,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
    batch: int = Query(default=0, ge=0),
    offset: int = Query(default=0, ge=0),
) -> MobileShelfResponse:
    """Batch zero carries the catalog and static links. Later batches contain smart results."""
    response.headers["Cache-Control"] = "private, no-store"
    user, auth_error = _auth(db, request, settings)
    if auth_error or user is None:
        return cast(MobileShelfResponse, auth_error)
    identity = SqlAlchemyServerIdentityReader(db).read_server_identity()
    if not identity:
        return cast(
            MobileShelfResponse,
            fail("MOBILE_COMPATIBILITY_UNAVAILABLE", status_code=503),
        )
    context = authorization_context(db, user)
    revision = mobile_shelf_revision(db, user.id)
    headers: list[MobileShelf] = []
    rules: list[tuple[str, SmartShelfCriteria]] = []
    for item, description, encoded in mobile_shelf_headers(db, user.id):
        supported = True
        if item.kind == ShelfKind.SMART:
            value = _parse_json(encoded, {})
            supported = isinstance(value, dict) and not _unsupported_rule_fields(value)
            if supported:
                rules.append((item.id, SmartShelfCriteria.from_external(value)))
        headers.append(
            MobileShelf(
                id=item.id,
                name=item.name,
                description=description,
                kind=item.kind,
                collection_ids=list(item.collection_ids),
                rules_supported=supported,
            )
        )
    start = (batch - 1) * _MOBILE_SMART_BATCH
    group = rules[start : start + _MOBILE_SMART_BATCH] if batch else None
    pairs = mobile_shelf_queries(db).mobile_shelf_members(
        context,
        group,
        offset,
        _MOBILE_MEMBER_PAGE + 1,
    )
    members: dict[str, list[str]] = {}
    for shelf_id, book_id in pairs[:_MOBILE_MEMBER_PAGE]:
        members.setdefault(shelf_id, []).append(book_id)
    more = len(pairs) > _MOBILE_MEMBER_PAGE
    another = batch * _MOBILE_SMART_BATCH < len(rules)
    return MobileShelfResponse(
        data=MobileShelfPage(
            server_identity=identity,
            user_id=context.user_id,
            authz_version=context.authz_version,
            revision=revision,
            shelves=headers if not (batch or offset) else None,
            members=members,
            next_batch=batch if more else (batch + 1 if another else None),
            next_offset=offset + _MOBILE_MEMBER_PAGE if more else 0,
        )
    )


@router.get("/shelves", response_model=ShelvesResponse)
def list_shelves(
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> ShelvesResponse | Response:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    shelves = shelf_store.list_shelves_for_user(db, user.id)
    context = authorization_context(db, user)
    collection_ids_by_shelf_id = shelf_store.list_collection_ids_by_shelf_ids(
        db,
        [str(shelf["id"]) for shelf in shelves],
    )
    collection_member_count_by_id = shelf_store.collection_member_counts(
        db,
        [
            str(shelf["id"])
            for shelf in shelves
            if str(shelf.get("kind") or "").upper() == ShelfKind.COLLECTION
        ],
    )
    return ok(
        {
            "shelves": [
                _shelf_summary_view(
                    db,
                    shelf,
                    user,
                    collection_ids=collection_ids_by_shelf_id.get(
                        str(shelf["id"]),
                        [],
                    ),
                    collection_member_count=collection_member_count_by_id.get(
                        str(shelf["id"])
                    ),
                    context=context,
                )
                for shelf in shelves
            ]
        }
    )


def _owned_shelf(db: Session, shelf_id: str, user_id: str) -> dict[str, Any] | None:
    return shelf_store.get_owned_shelf(db, shelf_id, user_id)


def _shelf_book_ids(
    db: Session,
    shelf: dict[str, Any],
    user: User,
    *,
    context: AuthorizationContext | None = None,
) -> list[str]:
    kind = str(shelf.get("kind") or "STATIC").upper()
    if kind == ShelfKind.COLLECTION:
        return []
    rules = _parse_json(shelf.get("rulesJson"), {})
    if kind == "SMART" and _unsupported_rule_fields(rules):
        return []
    if kind == "SMART":
        return smart_shelf_book_ids(db, rules, user_id=user.id)
    book_ids = shelf_store.list_static_shelf_book_ids(db, str(shelf["id"]))
    if not book_ids:
        return []
    visibility = context or authorization_context(db, user)
    return shelf_store.filter_visible_book_ids(db, book_ids, visibility)


def _shelf_book_page(
    db: Session,
    shelf: dict[str, Any],
    context: AuthorizationContext,
    *,
    page: int,
    page_size: int | None,
    sort: ShelfBookSort | None = None,
    status: ReadingState | None = None,
) -> tuple[list[str], int]:
    members: str | SmartShelfCriteria = str(shelf["id"])
    if str(shelf.get("kind")).upper() == ShelfKind.SMART:
        rules = _parse_json(shelf.get("rulesJson"), {})
        if _unsupported_rule_fields(rules):
            return [], 0
        members = SmartShelfCriteria.from_external(rules)
    return shelf_books(db).execute(
        context,
        ShelfBookQuery(
            members, page=page, page_size=page_size, sort=sort, status=status
        ),
    )


def _shelf_book_views(
    db: Session,
    book_ids: list[str],
    context: AuthorizationContext,
) -> list[dict[str, Any]]:
    summaries = get_bookshelf_items(db).execute(
        context=context,
        book_ids=tuple(book_ids),
    )
    return [
        {
            "id": summary.id,
            "title": summary.title,
            "author": summary.author,
            "coverUrl": f"/api/books/{summary.id}/cover?size=medium",
            "progress": float(summary.progress),
        }
        for summary in summaries
    ]


def _shelf_base_view(shelf: dict[str, Any]) -> dict[str, Any]:
    kind = str(shelf.get("kind") or "STATIC").upper()
    rules = _parse_json(shelf.get("rulesJson"), {})
    unsupported_fields = _unsupported_rule_fields(rules) if kind == "SMART" else []
    return {
        **shelf,
        "kind": kind,
        "rules": rules,
        "rulesStatus": "UNSUPPORTED" if unsupported_fields else "VALID",
        "unsupportedRuleFields": unsupported_fields,
    }


def _shelf_summary_view(
    db: Session,
    shelf: dict[str, Any],
    user: User,
    *,
    collection_ids: list[str] | None = None,
    collection_member_count: int | None = None,
    context: AuthorizationContext | None = None,
) -> dict[str, Any]:
    kind = str(shelf.get("kind") or "STATIC").upper()
    if kind == ShelfKind.COLLECTION:
        return {
            **_shelf_base_view(shelf),
            "shelfCount": collection_member_count
            if collection_member_count is not None
            else len(shelf_store.list_member_shelf_ids(db, str(shelf["id"]))),
            "shelves": [],
        }
    context = context or authorization_context(db, user)
    book_ids, total = _shelf_book_page(db, shelf, context, page=1, page_size=3)
    return {
        **_shelf_base_view(shelf),
        "bookCount": total,
        "books": _shelf_book_views(
            db,
            book_ids,
            context,
        ),
        "collectionIds": collection_ids
        if collection_ids is not None
        else shelf_store.list_collection_ids_by_shelf_ids(
            db,
            [str(shelf["id"])],
        ).get(str(shelf["id"]), []),
    }


def _shelf_member_view(
    db: Session,
    shelf: dict[str, Any],
    user: User,
    *,
    collection_ids: list[str],
    context: AuthorizationContext | None = None,
) -> dict[str, Any]:
    summary = _shelf_summary_view(
        db,
        shelf,
        user,
        collection_ids=collection_ids,
        context=context,
    )
    return {
        key: summary[key]
        for key in (
            "id",
            "name",
            "description",
            "kind",
            "pinned",
            "bookCount",
            "books",
            "collectionIds",
            "createdAt",
            "updatedAt",
        )
    }


def _shelf_detail_view(
    db: Session,
    shelf: dict[str, Any],
    user: User,
    *,
    page: int = 1,
    page_size: int = 24,
    include_book_ids: bool = True,
    sort: ShelfBookSort | None = None,
    status: ReadingState | None = None,
) -> dict[str, Any]:
    if str(shelf.get("kind") or "STATIC").upper() == ShelfKind.COLLECTION:
        return _collection_detail_view(
            db,
            shelf,
            user,
            page=page,
            page_size=page_size,
            include_member_shelf_ids=include_book_ids,
        )
    page = max(1, page)
    page_size = min(100, max(1, page_size))
    context = authorization_context(db, user)
    if include_book_ids and sort is None and status is None:
        book_ids = _shelf_book_ids(db, shelf, user, context=context)
        total = len(book_ids)
    else:
        book_ids, total = _shelf_book_page(
            db,
            shelf,
            context,
            page=page,
            page_size=None if include_book_ids else page_size,
            sort=sort,
            status=status,
        )
    if include_book_ids:
        start = (page - 1) * page_size
        page_ids = book_ids[start : start + page_size]
    else:
        page_ids = book_ids
    total_pages = max(1, (total + page_size - 1) // page_size)
    result = {
        **_shelf_base_view(shelf),
        "bookCount": total,
        "books": _shelf_book_views(db, page_ids, context),
        "collectionIds": shelf_store.list_collection_ids_by_shelf_ids(
            db,
            [str(shelf["id"])],
        ).get(str(shelf["id"]), []),
        "page": page,
        "pageSize": page_size,
        "total": total,
        "totalPages": total_pages,
    }
    if include_book_ids:
        result["bookIds"] = book_ids
    return result


def _collection_detail_view(
    db: Session,
    shelf: dict[str, Any],
    user: User,
    *,
    page: int,
    page_size: int,
    include_member_shelf_ids: bool,
) -> dict[str, Any]:
    member_shelf_ids = shelf_store.list_member_shelf_ids(db, str(shelf["id"]))
    members = shelf_store.list_owned_shelves_by_ids(
        db,
        member_shelf_ids,
        user.id,
    )
    page = max(1, page)
    page_size = min(100, max(1, page_size))
    total = len(members)
    total_pages = max(1, (total + page_size - 1) // page_size)
    start = (page - 1) * page_size
    page_members = members[start : start + page_size]
    collection_ids_by_shelf_id = shelf_store.list_collection_ids_by_shelf_ids(
        db,
        [str(member["id"]) for member in page_members],
    )
    context = authorization_context(db, user)
    result = {
        **_shelf_base_view(shelf),
        "shelfCount": total,
        "shelves": [
            _shelf_member_view(
                db,
                member,
                user,
                collection_ids=collection_ids_by_shelf_id.get(
                    str(member["id"]),
                    [],
                ),
                context=context,
            )
            for member in page_members
        ],
        "page": page,
        "pageSize": page_size,
        "total": total,
        "totalPages": total_pages,
    }
    if include_member_shelf_ids:
        result["memberShelfIds"] = member_shelf_ids
    return result


def _normalized_shelf_book_ids(
    db: Session, value: Any, user: User
) -> tuple[list[str], str | None]:
    if not isinstance(value, list):
        return [], "图书列表格式不正确"
    book_ids: list[str] = []
    seen: set[str] = set()
    for item in value:
        book_id = str(item or "").strip()
        if book_id and book_id not in seen:
            seen.add(book_id)
            book_ids.append(book_id)
    if not book_ids:
        return [], None
    visible_ids = shelf_store.filter_visible_book_ids(
        db,
        book_ids,
        authorization_context(db, user),
    )
    if len(visible_ids) != len(book_ids):
        return [], "选择的图书不存在，请刷新后重试"
    return book_ids, None


def _normalized_ids(value: object) -> list[str] | None:
    if not isinstance(value, list):
        return None
    result: list[str] = []
    seen: set[str] = set()
    for item in value:
        item_id = str(item or "").strip()
        if item_id and item_id not in seen:
            seen.add(item_id)
            result.append(item_id)
    return result


def _owned_shelves_for_membership(
    db: Session,
    *,
    shelf_ids: list[str],
    user_id: str,
) -> list[dict[str, Any]]:
    shelves = shelf_store.list_owned_shelves_by_ids(db, shelf_ids, user_id)
    if len(shelves) != len(shelf_ids):
        raise ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
    return shelves


def _validate_collection_member_shelves(
    db: Session,
    *,
    shelf_ids: list[str],
    owner_id: str,
) -> None:
    shelves = _owned_shelves_for_membership(
        db,
        shelf_ids=shelf_ids,
        user_id=owner_id,
    )
    validate_member_replacement(
        owner_id=owner_id,
        members=tuple(
            ShelfReference(
                id=str(shelf["id"]),
                kind=ShelfKind.parse(shelf.get("kind")),
                owner_id=(
                    str(shelf["ownerUserId"])
                    if shelf.get("ownerUserId") is not None
                    else None
                ),
            )
            for shelf in shelves
        ),
    )


def _validate_collection_ids(
    db: Session,
    *,
    collection_ids: list[str],
    owner_id: str,
) -> None:
    collections = _owned_shelves_for_membership(
        db,
        shelf_ids=collection_ids,
        user_id=owner_id,
    )
    validate_collection_replacement(
        owner_id=owner_id,
        collections=tuple(
            ShelfReference(
                id=str(collection["id"]),
                kind=ShelfKind.parse(collection.get("kind")),
                owner_id=(
                    str(collection["ownerUserId"])
                    if collection.get("ownerUserId") is not None
                    else None
                ),
            )
            for collection in collections
        ),
    )


def _collection_policy_response(
    error: ShelfCollectionPolicyError,
    *,
    status_code: int = 400,
) -> Response:
    messages = {
        "INVALID_SHELF_KIND": "书架类型无效",
        "INVALID_SHELF_KIND_TRANSITION": "合集类型创建后不能转换",
        "INVALID_COLLECTION_MEMBER": "合集只能包含当前用户的普通或智能书架",
        "COLLECTION_CANNOT_CONTAIN_BOOKS": "合集不能包含图书",
        "COLLECTION_CANNOT_HAVE_RULES": "合集不能设置智能书架规则",
        "SHELF_COLLECTION_NOT_EMPTY": "合集仍有书架，请先移除全部书架",
    }
    return fail(
        messages.get(error.code, "书架合集操作无效"),
        status_code=status_code,
        code=error.code,
    )


@router.get("/shelves/navigation", response_model=ShelfNavigationResponse)
def get_shelf_navigation(
    request: Request,
    book_id: str | None = Query(
        default=None, alias="bookId", min_length=1, max_length=191, pattern=r"\S"
    ),
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> ShelfNavigationResponse | Response:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    navigation = shelf_navigation(db)
    if book_id is not None:
        memberships = navigation.for_book(
            context=authorization_context(db, user), book_id=book_id
        )
        if memberships is None:
            return fail("图书不存在", status_code=404, code="BOOK_NOT_FOUND")
        return ok(
            {
                "memberships": [
                    {
                        "id": item.id,
                        "name": item.name,
                        "containsBook": item.contains_book,
                    }
                    for item in memberships
                ]
            }
        )
    items = navigation.execute(user_id=user.id)
    return ok(
        {
            "shelves": [
                {
                    "id": item.id,
                    "name": item.name,
                    "kind": item.kind,
                    "collectionIds": list(item.collection_ids),
                }
                for item in items
            ]
        }
    )


@router.get("/shelves/{shelf_id}", response_model=ShelfResponse)
def get_shelf(
    shelf_id: str,
    request: Request,
    page: int = 1,
    pageSize: int = 24,
    includeBookIds: bool = True,
    sort: ShelfBookSort | None = None,
    status: ReadingState | None = None,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> ShelfResponse | Response:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    shelf = _owned_shelf(db, shelf_id, user.id)
    if not shelf:
        return fail("书架不存在", status_code=404)
    return ok(
        {
            "shelf": _shelf_detail_view(
                db,
                shelf,
                user,
                page=page,
                page_size=pageSize,
                include_book_ids=includeBookIds,
                sort=sort,
                status=status,
            )
        }
    )


@router.post("/shelves", status_code=201, response_model=ShelfResponse)
def create_shelf(
    request_payload: ShelfWriteRequest,
    request: Request,
    includeBookIds: bool = True,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> ShelfResponse | Response:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    payload = _validated_shelf_payload(request_payload)
    name = str(payload.get("name") or "").strip()
    if not name:
        return fail("请填写书架名称", status_code=400)
    try:
        kind = ShelfKind.parse(payload.get("kind"))
    except ShelfCollectionPolicyError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.shelf.presentation.http.create_shelf.failed",
            error,
        )
        return _collection_policy_response(error)
    rules, rules_error = normalize_smart_shelf_rules(payload.get("rules"))
    if rules_error:
        return fail(
            rules_error,
            status_code=400,
            code=(
                "UNSUPPORTED_FILTER_DIMENSION"
                if rules_error.startswith("不支持的筛选维度：")
                else "INVALID_SHELF_RULES"
            ),
        )
    raw_book_ids = payload.get("bookIds", payload.get("bookIds", []))
    if kind is ShelfKind.COLLECTION:
        supplied_book_ids = _normalized_ids(raw_book_ids)
        try:
            validate_shelf_content(
                kind=kind,
                book_ids=tuple(supplied_book_ids or ()),
                has_smart_rules=bool(rules),
            )
        except ShelfCollectionPolicyError as error:
            capture_exception(error, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "modules.shelf.presentation.http.create_shelf.failed",
                error,
            )
            return _collection_policy_response(error)
        book_ids: list[str] = []
    else:
        book_ids, book_error = _normalized_shelf_book_ids(
            db,
            raw_book_ids,
            user,
        )
        if book_error:
            return fail(book_error, status_code=400)
    member_shelf_ids = _normalized_ids(payload.get("memberShelfIds", []))
    collection_ids = _normalized_ids(payload.get("collectionIds", []))
    if member_shelf_ids is None or collection_ids is None:
        return _collection_policy_response(
            ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
        )
    try:
        if kind is ShelfKind.COLLECTION:
            if collection_ids:
                raise ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
            _validate_collection_member_shelves(
                db,
                shelf_ids=member_shelf_ids,
                owner_id=user.id,
            )
        else:
            if member_shelf_ids:
                raise ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
            _validate_collection_ids(
                db,
                collection_ids=collection_ids,
                owner_id=user.id,
            )
    except ShelfCollectionPolicyError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.shelf.presentation.http.create_shelf.failed",
            error,
        )
        return _collection_policy_response(error)

    now = _now()
    shelf = CreateShelf(_shelf_write_store(), db).execute(
        CreateShelfCommand(
            values={
                "id": f"py_{time_ns()}",
                "ownerUserId": user.id,
                "name": name,
                "description": str(payload.get("description") or "").strip() or None,
                "kind": kind.value,
                "rulesJson": _json_text(rules),
                "pinned": bool(payload.get("pinned")),
                "createdAt": now,
                "updatedAt": now,
            },
            kind=kind,
            book_ids=tuple(book_ids),
            member_shelf_ids=tuple(member_shelf_ids),
            collection_ids=tuple(collection_ids),
            now=now,
        )
    )
    return ok(
        {"shelf": _shelf_detail_view(db, shelf, user, include_book_ids=includeBookIds)},
        status_code=201,
    )


@router.patch("/shelves/{shelf_id}", response_model=ShelfResponse)
def update_shelf(
    shelf_id: str,
    request_payload: ShelfWriteRequest,
    request: Request,
    includeBookIds: bool = True,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> ShelfResponse | Response:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    payload = _validated_shelf_payload(request_payload)
    values: dict[str, Any] = {
        key: payload[key] for key in ("name", "description", "pinned") if key in payload
    }
    if "name" in values:
        values["name"] = str(values["name"] or "").strip()
        if not values["name"]:
            return fail("请填写书架名称", status_code=400)
    if "description" in values:
        values["description"] = str(values["description"] or "").strip() or None
    existing_shelf = _owned_shelf(db, shelf_id, user.id)
    if not existing_shelf:
        return fail("书架不存在", status_code=404)
    try:
        existing_kind = ShelfKind.parse(existing_shelf.get("kind"))
        kind = ShelfKind.parse(payload.get("kind", existing_kind.value))
        if (existing_kind is ShelfKind.COLLECTION) != (kind is ShelfKind.COLLECTION):
            raise ShelfCollectionPolicyError("INVALID_SHELF_KIND_TRANSITION")
    except ShelfCollectionPolicyError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.shelf.presentation.http.update_shelf.failed",
            error,
        )
        return _collection_policy_response(error)
    rules, rules_error = normalize_smart_shelf_rules(
        payload.get("rules", _parse_json(existing_shelf.get("rulesJson"), {}))
    )
    if rules_error:
        return fail(
            rules_error,
            status_code=400,
            code=(
                "UNSUPPORTED_FILTER_DIMENSION"
                if rules_error.startswith("不支持的筛选维度：")
                else "INVALID_SHELF_RULES"
            ),
        )
    values.update({"kind": kind.value, "rulesJson": _json_text(rules)})
    books = payload.get("bookIds", payload.get("bookIds"))
    book_ids: list[str] | None = None
    if books is not None:
        if kind is ShelfKind.COLLECTION:
            book_ids = _normalized_ids(books)
            if book_ids is None:
                return fail("图书列表格式不正确", status_code=400)
        else:
            book_ids, book_error = _normalized_shelf_book_ids(db, books, user)
            if book_error:
                return fail(book_error, status_code=400)
    try:
        validate_shelf_content(
            kind=kind,
            book_ids=tuple(book_ids or ()),
            has_smart_rules=bool(rules),
        )
    except ShelfCollectionPolicyError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.shelf.presentation.http.update_shelf.failed",
            error,
        )
        return _collection_policy_response(error)
    member_shelf_ids = (
        _normalized_ids(payload["memberShelfIds"])
        if "memberShelfIds" in payload
        else None
    )
    collection_ids = (
        _normalized_ids(payload["collectionIds"])
        if "collectionIds" in payload
        else None
    )
    if member_shelf_ids is None and "memberShelfIds" in payload:
        return _collection_policy_response(
            ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
        )
    if collection_ids is None and "collectionIds" in payload:
        return _collection_policy_response(
            ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
        )
    try:
        if kind is ShelfKind.COLLECTION:
            if collection_ids:
                raise ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
            if member_shelf_ids is not None:
                _validate_collection_member_shelves(
                    db,
                    shelf_ids=member_shelf_ids,
                    owner_id=user.id,
                )
        else:
            if member_shelf_ids:
                raise ShelfCollectionPolicyError("INVALID_COLLECTION_MEMBER")
            if collection_ids is not None:
                _validate_collection_ids(
                    db,
                    collection_ids=collection_ids,
                    owner_id=user.id,
                )
    except ShelfCollectionPolicyError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.shelf.presentation.http.update_shelf.failed",
            error,
        )
        return _collection_policy_response(error)
    updated_at = _now()
    values["updatedAt"] = updated_at
    previous_member_shelf_ids = (
        shelf_store.list_member_shelf_ids(db, shelf_id)
        if kind is ShelfKind.COLLECTION
        else []
    )
    previous_collection_ids = (
        shelf_store.list_collection_ids_by_shelf_ids(db, [shelf_id]).get(
            shelf_id,
            [],
        )
        if kind is not ShelfKind.COLLECTION
        else []
    )

    shelf = UpdateShelf(_shelf_write_store(), db).execute(
        UpdateShelfCommand(
            shelf_id=shelf_id,
            values=values,
            existing_kind=existing_kind,
            kind=kind,
            book_ids=tuple(book_ids) if book_ids is not None else None,
            member_shelf_ids=(
                tuple(member_shelf_ids) if member_shelf_ids is not None else None
            ),
            collection_ids=(
                tuple(collection_ids) if collection_ids is not None else None
            ),
            previous_member_shelf_ids=tuple(previous_member_shelf_ids),
            previous_collection_ids=tuple(previous_collection_ids),
            now=updated_at,
        )
    )
    if not shelf:
        return fail("书架不存在", status_code=404)
    return ok(
        {"shelf": _shelf_detail_view(db, shelf, user, include_book_ids=includeBookIds)}
    )


@router.delete("/shelves/{shelf_id}", response_model=DeletedShelfResponse)
def delete_shelf(
    shelf_id: str,
    request: Request,
    db: Session = Depends(get_db),
    settings: Settings = Depends(get_settings),
) -> DeletedShelfResponse | Response:
    user, auth_error = _auth(db, request, settings)
    if auth_error:
        return auth_error
    shelf = _owned_shelf(db, shelf_id, user.id)
    if not shelf:
        return fail("书架不存在", status_code=404)
    if ShelfKind.parse(
        shelf.get("kind")
    ) is ShelfKind.COLLECTION and shelf_store.collection_has_members(db, shelf_id):
        return _collection_policy_response(
            ShelfCollectionPolicyError("SHELF_COLLECTION_NOT_EMPTY"),
            status_code=409,
        )

    try:
        deleted = DeleteShelf(_shelf_write_store(), db).execute(
            DeleteShelfCommand(
                shelf_id=shelf_id,
                is_collection=(
                    ShelfKind.parse(shelf.get("kind")) is ShelfKind.COLLECTION
                ),
                now=_now(),
            )
        )
    except ValueError as error:
        capture_exception(error, persist=False)
        record_exception(
            logging.getLogger(__name__),
            "modules.shelf.presentation.http.delete_shelf.failed",
            error,
        )
        if str(error) != "SHELF_COLLECTION_NOT_EMPTY":
            raise
        return _collection_policy_response(
            ShelfCollectionPolicyError("SHELF_COLLECTION_NOT_EMPTY"),
            status_code=409,
        )
    return ok({"deleted": deleted, "id": shelf_id})
