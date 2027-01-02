from __future__ import annotations

import json
import logging
from collections.abc import Iterable
from dataclasses import asdict, dataclass
from datetime import UTC, datetime
from importlib import metadata as importlib_metadata
from typing import Any, Protocol
from urllib.parse import quote
from urllib.request import Request as UrlRequest

from sqlalchemy.orm import Session

from app.bootstrap.outbound_http import open_outbound as urlopen
from app.bootstrap.system import write_prepared_system_events
from app.contracts.metadata_identity import ExternalEntry, MetadataIdentity
from app.core.exception_diagnostics import capture_exception, record_exception
from app.core.i18n import configured_locale
from app.modules.metadata.application.commands import MetadataWriteTransaction
from app.modules.metadata.application.rate_limits import AutomaticMetadataRequestGate
from app.modules.metadata.domain.providers import (
    BUILTIN_MANIFESTS,
    ProviderManifest,
    douban_base_url,
)
from app.modules.metadata.infrastructure.ai_client import (
    identify_metadata,
    model_configured,
)
from app.modules.metadata.infrastructure.identity_context import identity_clues
from app.modules.metadata.infrastructure.providers import (
    PreparedMetadataProviderWrite,
    execute_prepared_provider_write,
    get_provider_source,
    list_enabled_provider_ids,
    list_metadata_sources,
    prepare_provider_order_write,
    prepare_provider_update_write,
    update_source_test_result,
)
from app.modules.system.public import PreparedSystemEvent

LOGGER = logging.getLogger(__name__)
ENTRY_POINT_GROUP = "shuku_starship.metadata_providers"


class MetadataProviderRequestError(ValueError):
    """A known provider selection or configuration rule rejected the request."""


@dataclass(frozen=True, slots=True)
class PreparedMetadataProviderOrderUpdate:
    provider_ids: tuple[str, ...]
    write: PreparedMetadataProviderWrite


@dataclass(frozen=True, slots=True)
class PreparedMetadataProviderUpdate:
    provider_id: str
    provider_name: str
    write: PreparedMetadataProviderWrite


def _persist_provider_write(
    db: Session,
    prepared: PreparedMetadataProviderWrite,
    event: PreparedSystemEvent | None,
) -> None:
    with MetadataWriteTransaction(db):
        execute_prepared_provider_write(db, prepared)
        if event is not None:
            write_prepared_system_events(db, (event,))


def _now() -> datetime:
    return datetime.now(UTC)


def _json_value(value: Any, fallback: Any = None) -> Any:
    if value is None:
        return fallback
    if isinstance(value, (dict, list, bool, int, float)):
        return value
    try:
        return json.loads(str(value))
    except (TypeError, ValueError, json.JSONDecodeError) as _caught_error:
        # diagnostics-control-flow: Provider preferences accept literal strings as well as structured JSON.
        capture_exception(_caught_error)
        return value


def _json_text(value: Any) -> str:
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


class MetadataProviderPlugin(Protocol):
    manifest: ProviderManifest

    def search(
        self,
        db: Session,
        context: dict[str, Any],
        query: str | None = None,
        *,
        config: dict[str, Any],
        force: bool = False,
        use_cache: bool = True,
    ) -> dict[str, Any]: ...

    def test(self, config: dict[str, Any]) -> dict[str, Any]: ...


class BuiltinMetadataProvider:
    def __init__(self, manifest: ProviderManifest) -> None:
        self.manifest = manifest

    def search(
        self,
        db: Session,
        context: dict[str, Any],
        query: str | None = None,
        *,
        config: dict[str, Any] | None = None,
        force: bool = False,
        use_cache: bool = True,
        automatic_request_gate: AutomaticMetadataRequestGate | None = None,
    ) -> dict[str, Any]:
        from app.services.organize_service import metadata_search_candidates

        if self.manifest.id == "ai":
            book = context["book"]
            identity = recognize_metadata_identity(
                db,
                book_id=str(book["id"]),
                title=str(book.get("title") or ""),
                author=str(book.get("author") or "") or None,
            )
            return {
                "provider": "ai",
                "enabled": identity is not None,
                "cacheHit": False,
                "candidates": [identity.candidate()] if identity else [],
                "identity": identity.payload() if identity else None,
            }
        return metadata_search_candidates(
            db,
            context,
            self.manifest.id,
            query,
            config=config or {},
            force=force,
            use_cache=use_cache,
            automatic_request_gate=automatic_request_gate,
        )

    def lookup(
        self,
        external_id: str,
        *,
        config: dict[str, Any],
        automatic_request_gate: AutomaticMetadataRequestGate | None = None,
    ) -> dict[str, Any] | None:
        from app.services.organize_service import (
            douban_crawler_headers,
            fetch_bangumi_subject,
            fetch_douban_subject,
            normalize_douban_candidate,
        )

        if self.manifest.id == "douban":
            result = fetch_douban_subject(
                douban_base_url(config),
                f"/subject/{external_id}/",
                douban_crawler_headers(config),
                {"id": external_id},
                automatic_request_gate=automatic_request_gate,
            )
            return normalize_douban_candidate(result) if result else None
        if self.manifest.id == "bangumi":
            return fetch_bangumi_subject(config, external_id, automatic_request_gate)
        return None

    def test(self, config: dict[str, Any]) -> dict[str, Any]:
        provider_id = self.manifest.id
        if provider_id == "douban":
            request = UrlRequest(
                f"{douban_base_url(config)}/",
                headers={
                    "Accept": "text/html,*/*",
                    "User-Agent": str(
                        config.get("userAgent")
                        or _default_config(self.manifest).get("userAgent")
                        or "ShukuStarship/0.1"
                    ),
                },
            )
        elif provider_id == "bangumi":
            base_url = str(config.get("baseUrl") or "https://api.bgm.tv").rstrip("/")
            headers = {
                "Accept": "application/json",
                "User-Agent": str(
                    config.get("userAgent")
                    or _default_config(self.manifest).get("userAgent")
                    or "ShukuStarship/0.1"
                ),
            }
            if str(config.get("accessToken") or "").strip():
                headers["Authorization"] = (
                    f"Bearer {str(config['accessToken']).strip()}"
                )
            request = UrlRequest(f"{base_url}/v0/subjects/1", headers=headers)
        else:
            if not model_configured(config):
                return {"ok": False, "message": "AI 服务地址或模型未配置"}
            identify_metadata(
                config,
                {
                    "title": None,
                    "author": None,
                    "fileNames": [],
                    "directories": [],
                    "embeddedMetadata": [],
                },
            )
            return {"ok": True, "message": "连接正常"}
        with urlopen(request, timeout=10) as response:
            status = int(getattr(response, "status", 200) or 200)
        return {
            "ok": 200 <= status < 400,
            "message": ("连接正常" if status < 400 else f"服务返回 HTTP {status}"),
        }


class MetadataProviderRegistry:
    def __init__(self) -> None:
        self._plugins: dict[str, MetadataProviderPlugin] = {}
        for manifest in BUILTIN_MANIFESTS:
            self.register(BuiltinMetadataProvider(manifest))
        self._load_entry_points()

    def register(self, plugin: MetadataProviderPlugin) -> None:
        manifest = plugin.manifest
        if not manifest.id or manifest.id in self._plugins:
            if manifest.id in self._plugins:
                raise ValueError(f"重复的元数据插件 id：{manifest.id}")
            raise ValueError("元数据插件 id 不能为空")
        self._plugins[manifest.id] = plugin

    def _load_entry_points(self) -> None:
        try:
            entry_points = importlib_metadata.entry_points()
            selected = entry_points.select(group=ENTRY_POINT_GROUP)
        except Exception as error:  # noqa: BLE001 - isolate third-party provider discovery failures
            capture_exception(error, persist=False)
            record_exception(LOGGER, "metadata_provider.discovery_failed", error)
            return
        for entry_point in selected:
            try:
                loaded = entry_point.load()
                plugin = loaded() if isinstance(loaded, type) else loaded
                self.register(plugin)
            except Exception as error:  # noqa: BLE001 - isolate third-party provider discovery failures
                capture_exception(error, persist=False)
                record_exception(LOGGER, "metadata_provider.load_failed", error)

    def get(self, provider_id: str) -> MetadataProviderPlugin | None:
        return self._plugins.get(provider_id)

    def require(self, provider_id: str) -> MetadataProviderPlugin:
        plugin = self.get(provider_id)
        if not plugin:
            raise MetadataProviderRequestError("不支持的元数据来源")
        return plugin

    def all(self) -> list[MetadataProviderPlugin]:
        return list(self._plugins.values())

    def ids(self) -> set[str]:
        return set(self._plugins)


_REGISTRY: MetadataProviderRegistry | None = None


def metadata_provider_registry() -> MetadataProviderRegistry:
    global _REGISTRY
    if _REGISTRY is None:
        _REGISTRY = MetadataProviderRegistry()
    return _REGISTRY


def _default_config(manifest: ProviderManifest) -> dict[str, Any]:
    return {
        field.key: field.default
        for field in manifest.config_fields
        if field.default is not None
    }


def prepare_metadata_provider_order_update(
    db: Session, items: list[dict[str, Any]]
) -> PreparedMetadataProviderOrderUpdate:
    if not isinstance(items, list):
        raise MetadataProviderRequestError("数据源顺序格式不正确")
    registry = metadata_provider_registry()
    provider_ids = [
        str(item.get("providerId") or "").strip()
        for item in items
        if isinstance(item, dict)
    ]
    if (
        len(provider_ids) != len(items)
        or not all(provider_ids)
        or len(set(provider_ids)) != len(provider_ids)
    ):
        raise MetadataProviderRequestError("数据源列表包含无效或重复项目")
    expected_ids = {str(plugin.manifest.id) for plugin in registry.all()}
    if set(provider_ids) != expected_ids:
        raise MetadataProviderRequestError("数据源列表必须包含全部可用数据源")
    for item, provider_id in zip(items, provider_ids):
        plugin = registry.get(provider_id)
        if not plugin:
            raise MetadataProviderRequestError(f"不支持的数据源：{provider_id}")
        if bool(item.get("enabled")):
            source = _provider_source(db, provider_id)
            errors = _validate_config(
                plugin.manifest, _source_config(source, plugin.manifest), True
            )
            if errors:
                raise MetadataProviderRequestError(
                    f"{plugin.manifest.name}：{'；'.join(errors)}"
                )
    now = _now()
    provider_rows = tuple(
        {
            "provider_id": provider_id,
            "enabled": bool(item.get("enabled")),
            "priority": index * 100,
        }
        for index, (item, provider_id) in enumerate(zip(items, provider_ids), start=1)
    )
    return PreparedMetadataProviderOrderUpdate(
        provider_ids=tuple(provider_ids),
        write=prepare_provider_order_write(rows=provider_rows, now=now),
    )


def persist_metadata_provider_order_update(
    db: Session,
    prepared: PreparedMetadataProviderOrderUpdate,
    *,
    event: PreparedSystemEvent | None = None,
) -> list[dict[str, Any]]:
    _persist_provider_write(db, prepared.write, event)
    return list_metadata_providers(db)


def update_metadata_provider_order(
    db: Session, items: list[dict[str, Any]]
) -> list[dict[str, Any]]:
    prepared = prepare_metadata_provider_order_update(db, items)
    return persist_metadata_provider_order_update(db, prepared)


def _provider_source(db: Session, provider_id: str) -> dict[str, Any] | None:
    return get_provider_source(db, provider_id)


def _source_config(
    source: dict[str, Any] | None, manifest: ProviderManifest
) -> dict[str, Any]:
    value = _json_value((source or {}).get("config"), {})
    return {**_default_config(manifest), **(value if isinstance(value, dict) else {})}


def _secret_fields(manifest: ProviderManifest) -> set[str]:
    return {field.key for field in manifest.config_fields if field.secret}


def _provider_public_view(
    source: dict[str, Any], plugin: MetadataProviderPlugin
) -> dict[str, Any]:
    manifest = plugin.manifest
    config = _source_config(source, manifest)
    secrets = _secret_fields(manifest)
    public_config = {key: value for key, value in config.items() if key not in secrets}
    configured_secrets = {
        key: bool(str(config.get(key) or "").strip()) for key in secrets
    }
    return {
        "id": manifest.id,
        "sourceId": source.get("id"),
        "name": manifest.name,
        "version": manifest.version,
        "description": manifest.description,
        "mode": manifest.mode,
        "fields": list(manifest.fields),
        "capabilities": list(manifest.capabilities),
        "automaticRateLimit": (
            asdict(manifest.automatic_rate_limit)
            if manifest.automatic_rate_limit is not None
            else None
        ),
        "configFields": [asdict(field) for field in manifest.config_fields],
        "config": public_config,
        "configuredSecrets": configured_secrets,
        "enabled": bool(source.get("enabled")),
        "priority": int(source.get("priority") or manifest.default_priority),
        "lastTestAt": source.get("lastTestAt"),
        "lastTestStatus": source.get("lastTestStatus"),
        "lastError": source.get("lastError"),
    }


def list_metadata_providers(db: Session) -> list[dict[str, Any]]:
    sources = list_metadata_sources(db)
    registry = metadata_provider_registry()
    result = []
    for source in sources:
        plugin = registry.get(str(source.get("providerType") or ""))
        if plugin:
            result.append(_provider_public_view(source, plugin))
    return result


def get_metadata_provider(db: Session, provider_id: str) -> dict[str, Any] | None:
    plugin = metadata_provider_registry().get(provider_id)
    source = _provider_source(db, provider_id) if plugin else None
    return _provider_public_view(source, plugin) if source and plugin else None


def _validate_config(
    manifest: ProviderManifest,
    config: dict[str, Any],
    enabled: bool,
    locale: str = "zh-CN",
) -> list[str]:
    errors: list[str] = []
    if "generateEnabled" in config and not isinstance(config["generateEnabled"], bool):
        errors.append(
            "AI generation toggle must be boolean"
            if locale == "en-US"
            else "AI 模拟补全开关必须为布尔值"
        )
    allowed = {field.key for field in manifest.config_fields}
    unknown = sorted(set(config) - allowed)
    if unknown:
        errors.append(f"包含未知配置项：{', '.join(unknown)}")
    if enabled:
        for field in manifest.config_fields:
            if field.required and not str(config.get(field.key) or "").strip():
                errors.append(f"{field.label}不能为空")
    return errors


def prepare_metadata_provider_update(
    db: Session, provider_id: str, payload: dict[str, Any]
) -> PreparedMetadataProviderUpdate:
    plugin = metadata_provider_registry().require(provider_id)
    source = _provider_source(db, provider_id)
    if not source:
        raise MetadataProviderRequestError("元数据插件配置不存在")
    current_config = _source_config(source, plugin.manifest)
    incoming = payload.get("config")
    if incoming is not None and not isinstance(incoming, dict):
        raise MetadataProviderRequestError("插件配置格式不正确")
    next_config = {**current_config}
    if isinstance(incoming, dict):
        for field in plugin.manifest.config_fields:
            if field.key not in incoming:
                continue
            value = incoming[field.key]
            if field.secret and (value is None or str(value).strip() == ""):
                continue
            next_config[field.key] = value
    clear_secrets = payload.get("clearSecrets") or []
    if not isinstance(clear_secrets, list):
        # Preserve the established provider-validation error contract.
        raise MetadataProviderRequestError("清除凭据格式不正确")
    for key in clear_secrets:
        if str(key) in _secret_fields(plugin.manifest):
            next_config.pop(str(key), None)
    enabled = bool(source.get("enabled"))
    errors = _validate_config(
        plugin.manifest, next_config, enabled, configured_locale(db)
    )
    if errors:
        raise MetadataProviderRequestError("；".join(errors))
    now = _now()
    write = prepare_provider_update_write(
        source_id=str(source["id"]),
        config_json=_json_text(next_config),
        changed=next_config != current_config,
        now=now,
    )
    return PreparedMetadataProviderUpdate(
        provider_id=provider_id,
        provider_name=plugin.manifest.name,
        write=write,
    )


def persist_metadata_provider_update(
    db: Session,
    prepared: PreparedMetadataProviderUpdate,
    *,
    event: PreparedSystemEvent | None = None,
) -> dict[str, Any]:
    _persist_provider_write(db, prepared.write, event)
    provider_id = prepared.provider_id
    plugin = metadata_provider_registry().require(provider_id)
    updated = _provider_source(db, provider_id)
    if not updated:
        raise MetadataProviderRequestError("元数据插件配置不存在")
    return _provider_public_view(updated, plugin)


def update_metadata_provider(
    db: Session, provider_id: str, payload: dict[str, Any]
) -> dict[str, Any]:
    prepared = prepare_metadata_provider_update(db, provider_id, payload)
    return persist_metadata_provider_update(db, prepared)


class MetadataProviderTestRejected(RuntimeError):
    """Observed provider/configuration rejection, with no invented lower cause."""


def _provider_test_message(locale: str, chinese: str, english: str) -> str:
    return english if locale == "en-US" else chinese


def test_metadata_provider(
    db: Session, provider_id: str
) -> tuple[dict[str, Any], dict[str, Any]]:
    plugin = metadata_provider_registry().require(provider_id)
    source = _provider_source(db, provider_id)
    if not source:
        raise MetadataProviderRequestError("元数据插件配置不存在")
    config = _source_config(source, plugin.manifest)
    validation = _validate_config(plugin.manifest, config, True)
    source_id = str(source["id"])
    source_updated_at = source.get("updatedAt")
    locale = configured_locale(db)
    failure_message = _provider_test_message(
        locale, "连接测试失败", "Provider test failed"
    )
    configuration_message = _provider_test_message(
        locale, "插件配置校验失败", "Provider configuration rejected"
    )
    if not isinstance(source_updated_at, datetime):
        # Treat malformed persisted configuration as a domain validation error.
        raise TypeError("METADATA_PROVIDER_UPDATED_AT_MISSING")

    # The provider test may block on DNS, TLS, or the remote service. End the
    # read transaction before performing that external work so no database
    # transaction spans the network call.
    db.close()
    if validation:
        reason = "；".join(validation)
        record_exception(
            LOGGER,
            "metadata_provider.configuration_rejected",
            MetadataProviderTestRejected(reason),
        )
        result = {"ok": False, "message": configuration_message}
    else:
        try:
            result = plugin.test(config)
            if not result.get("ok"):
                record_exception(
                    LOGGER,
                    "metadata_provider.test_rejected",
                    MetadataProviderTestRejected(
                        str(
                            result.get("message")
                            or "Provider returned ok=false; further reason not provided"
                        )
                    ),
                )
                result = {"ok": False, "message": failure_message}
        except Exception as exc:  # noqa: BLE001 - contains provider failures.
            capture_exception(exc, persist=False)
            record_exception(
                logging.getLogger(__name__),
                "services.metadata_provider_registry.test_metadata_provider.failed",
                exc,
            )
            result = {"ok": False, "message": failure_message}
    now = _now()
    status = "ok" if result.get("ok") else "failed"
    error = None if result.get("ok") else str(result.get("message") or "连接测试失败")
    expected_config = source.get("config")
    with MetadataWriteTransaction(db):
        recorded = update_source_test_result(
            db,
            source_id,
            expected_updated_at=source_updated_at,
            expected_config=expected_config,
            status=status,
            error=error,
            now=now,
        )
    provider = get_metadata_provider(db, provider_id)
    if not recorded:
        message = _provider_test_message(
            locale,
            "测试期间数据源已更新，请重新测试",
            "Source settings changed during the test. Run it again.",
        )
        return {"ok": False, "message": message}, provider or {}
    return result, provider or {}


def enabled_metadata_provider_ids(db: Session) -> list[str]:
    return list_enabled_provider_ids(db)


def provider_entry(provider_id: str, external_id: str) -> ExternalEntry | None:
    """Only persist catalogue identities. Search placeholders and AI have no entry."""
    plugin = metadata_provider_registry().get(provider_id)
    if not plugin or plugin.manifest.mode == "infer" or not external_id.strip():
        return None
    if provider_id in ("douban", "bangumi") and not (
        external_id.isascii() and external_id.isdecimal()
    ):
        return None
    return ExternalEntry(provider_id, external_id)


def selected_provider_entries(
    source: str,
    candidate_id: str,
    related: Iterable[tuple[str, str]],
) -> tuple[ExternalEntry, ...]:
    """Strip the candidate namespace once, preserving the site's original identifier."""
    primary = provider_entry(source, candidate_id.removeprefix(f"{source}:"))
    if primary is None:
        return ()
    entries = [primary]
    for provider_id, identifier in related:
        entry = provider_entry(provider_id, identifier)
        if entry is not None and entry not in entries:
            entries.append(entry)
    return tuple(entries)


def external_entry_views(
    entries: Iterable[dict[str, str]],
) -> list[dict[str, str | None]]:
    """Resolve public links without exposing configured API hosts or credentials."""
    views: list[dict[str, str | None]] = []
    for entry in entries:
        provider_id, external_id = entry["providerId"], entry["externalId"]
        plugin = metadata_provider_registry().get(provider_id)
        template = (
            getattr(plugin.manifest, "entry_url_template", None) if plugin else None
        )
        url = (
            template.replace("{id}", quote(external_id, safe="")) if template else None
        )
        views.append(
            {
                "providerId": provider_id,
                "externalId": external_id,
                "providerName": plugin.manifest.name if plugin else provider_id,
                "url": url if url and url.startswith(("https://", "http://")) else None,
            }
        )
    return views


def metadata_provider_runtime_config(
    db: Session, provider_id: str
) -> dict[str, Any] | None:
    """Return the canonical configuration only when the provider is enabled."""

    plugin = metadata_provider_registry().require(provider_id)
    source = _provider_source(db, provider_id)
    if not source:
        return None
    return _source_config(source, plugin.manifest) if source.get("enabled") else None


def search_with_metadata_provider(
    db: Session,
    context: dict[str, Any],
    provider_id: str,
    query: str | None = None,
    *,
    force: bool = False,
    use_cache: bool = True,
    automatic_request_gate: AutomaticMetadataRequestGate | None = None,
) -> dict[str, Any]:
    plugin = metadata_provider_registry().require(provider_id)
    config = metadata_provider_runtime_config(db, provider_id)
    if config is None:
        return {
            "provider": provider_id,
            "enabled": False,
            "added": 0,
            "cacheHit": False,
            "message": f"{plugin.manifest.name}未启用",
            "candidates": [],
            "suggestions": [],
        }
    if isinstance(plugin, BuiltinMetadataProvider):
        return plugin.search(
            db,
            context,
            query,
            config=config,
            force=force,
            use_cache=use_cache,
            automatic_request_gate=automatic_request_gate,
        )
    db.close()
    return plugin.search(
        db, context, query, config=config, force=force, use_cache=use_cache
    )


def reset_metadata_provider_registry_for_tests() -> None:
    global _REGISTRY
    _REGISTRY = None


def recognize_metadata_identity(
    db: Session,
    *,
    book_id: str,
    title: str,
    author: str | None,
    source_node_id: str | None = None,
) -> MetadataIdentity | None:
    config = metadata_provider_runtime_config(db, "ai")
    if config is None:
        return None
    locale = configured_locale(db)
    if not model_configured(config):
        reason = (
            "AI endpoint or model is not configured"
            if locale == "en-US"
            else "AI 服务地址或模型未配置"
        )
        return MetadataIdentity(None, None, True, reason)
    clues = identity_clues(db, book_id, source_node_id)
    db.close()
    return identify_metadata(
        config,
        {
            "title": title[:500],
            "author": (author or "")[:500],
            "language": locale,
            **clues,
        },
    )
