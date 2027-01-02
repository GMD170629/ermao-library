"""Stable metadata provider descriptors shared by bootstrap and runtime."""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass


@dataclass(frozen=True)
class ProviderConfigField:
    key: str
    label: str
    kind: str = "text"
    required: bool = False
    secret: bool = False
    placeholder: str | None = None
    help: str | None = None
    default: object = None


@dataclass(frozen=True)
class AutomaticRateLimit:
    requests: int
    period_seconds: float

    def __post_init__(self) -> None:
        if self.requests <= 0:
            raise ValueError("requests must be greater than zero")
        if self.period_seconds <= 0:
            raise ValueError("period_seconds must be greater than zero")

    @property
    def minimum_interval_seconds(self) -> float:
        return self.period_seconds / self.requests


@dataclass(frozen=True)
class ProviderManifest:
    id: str
    name: str
    version: str
    description: str
    mode: str
    fields: tuple[str, ...]
    capabilities: tuple[str, ...]
    config_fields: tuple[ProviderConfigField, ...]
    default_priority: int
    enabled_by_default: bool = False
    automatic_rate_limit: AutomaticRateLimit | None = None
    entry_url_template: str | None = None


DOUBAN_DEFAULT_URL = "https://book.douban.com"


def douban_base_url(config: Mapping[str, object]) -> str:
    value = config.get("baseUrl")
    address = value.strip().rstrip("/") if isinstance(value, str) else ""
    return address or DOUBAN_DEFAULT_URL


BUILTIN_MANIFESTS: tuple[ProviderManifest, ...] = (
    ProviderManifest(
        id="douban",
        entry_url_template="https://book.douban.com/subject/{id}/",
        name="豆瓣图书",
        version="builtin",
        description="通过豆瓣读书网页获取图书信息。",
        mode="search",
        fields=(
            "title",
            "author",
            "description",
            "tags",
            "seriesName",
            "coverUrl",
        ),
        capabilities=("automatic", "manual-search", "cover"),
        config_fields=(
            ProviderConfigField(
                key="baseUrl",
                label="站点地址",
                required=True,
                default=DOUBAN_DEFAULT_URL,
            ),
            ProviderConfigField(
                key="userAgent",
                label="User-Agent",
                required=True,
                default="ShukuStarship/0.1 (+https://github.com/GMD170629/ermao-library)",
                help="豆瓣网页请求使用的客户端标识。",
            ),
        ),
        default_priority=100,
        enabled_by_default=True,
        # Douban's robots policy publishes Crawl-delay: 5 guidance.
        # https://www.douban.com/robots.txt
        automatic_rate_limit=AutomaticRateLimit(requests=1, period_seconds=5.0),
    ),
    ProviderManifest(
        id="bangumi",
        entry_url_template="https://bgm.tv/subject/{id}",
        name="Bangumi",
        version="builtin",
        description="通过 Bangumi 官方 API 获取条目与别名。",
        mode="search",
        fields=(
            "title",
            "author",
            "description",
            "tags",
            "seriesName",
            "coverUrl",
        ),
        capabilities=("automatic", "manual-search", "cover", "aliases"),
        config_fields=(
            ProviderConfigField(
                key="baseUrl",
                label="API 地址",
                required=True,
                default="https://api.bgm.tv",
            ),
            ProviderConfigField(
                key="userAgent",
                label="User-Agent",
                required=True,
                default="ShukuStarship/0.1 (https://github.com/GMD170629/ermao-library)",
            ),
            ProviderConfigField(
                key="accessToken",
                label="Access Token",
                kind="password",
                secret=True,
                help="可选；用于提高 API 可用性。",
            ),
        ),
        default_priority=110,
        enabled_by_default=True,
        # Bangumi's server defaults to 3,000 requests per 10 minutes. Keep
        # 20% headroom below that published implementation ceiling.
        # https://github.com/bangumi/server/blob/master/config/config.go
        automatic_rate_limit=AutomaticRateLimit(requests=4, period_seconds=1.0),
    ),
    ProviderManifest(
        id="ai",
        name="AI 增强识别",
        version="builtin",
        description="先分析并纠正标题作者，再用于来源查询；关闭后不调用模型。",
        mode="infer",
        fields=("title", "author", "description", "tags"),
        capabilities=("automatic", "manual-search"),
        config_fields=(
            ProviderConfigField(
                key="generateEnabled",
                label="AI 模拟补全",
                kind="boolean",
                default=False,
                help="仅在身份确定且本地和网站均缺少内容时生成简介、标签，生成内容标明来源。",
            ),
            ProviderConfigField(
                key="baseUrl",
                label="API 地址",
                required=True,
                placeholder="https://api.openai.com/v1",
            ),
            ProviderConfigField(
                key="model", label="模型", required=True, placeholder="gpt-4.1-mini"
            ),
            ProviderConfigField(
                key="apiKey",
                label="API Key",
                kind="password",
                help="无鉴权的本地模型可留空。",
                secret=True,
            ),
        ),
        default_priority=900,
    ),
)
