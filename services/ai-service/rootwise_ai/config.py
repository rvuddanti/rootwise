"""Settings from environment variables (12-factor)."""
from __future__ import annotations

import os
from dataclasses import dataclass


def _flags(raw: str) -> dict[str, list[str]]:
    """Parse "payment:fallback-gateway,other;inventory:x" into a dict."""
    out: dict[str, list[str]] = {}
    for part in filter(None, (p.strip() for p in raw.split(";"))):
        service, _, names = part.partition(":")
        out[service.strip()] = [n.strip() for n in names.split(",") if n.strip()]
    return out


@dataclass(frozen=True)
class Settings:
    redis_url: str
    db_dsn: str
    prometheus_url: str
    loki_url: str
    incident_api_url: str
    incident_api_user: str
    incident_api_password: str
    llm_provider: str
    ollama_url: str
    llm_model: str
    embed_model: str
    embed_dim: int
    openai_base_url: str
    openai_api_key: str
    openai_model: str
    analysis_mode: str
    llm_timeout_s: float
    num_ctx: int
    services: tuple[str, ...]
    flags: dict[str, list[str]]
    consumer_name: str
    knowledge_dir: str


def load_settings() -> Settings:
    env = os.environ.get
    return Settings(
        redis_url=env("REDIS_URL", "redis://redis:6379/0"),
        db_dsn=env("AI_DB_DSN", "postgresql://ai_svc:ai_svc@postgres:5432/rootwise"),
        prometheus_url=env("PROMETHEUS_URL", "http://prometheus:9090"),
        loki_url=env("LOKI_URL", "http://loki:3100"),
        incident_api_url=env("INCIDENT_API_URL", "http://incident-service:8080"),
        incident_api_user=env("INCIDENT_API_USER", "ai-service"),
        incident_api_password=env("INCIDENT_API_PASSWORD", "ai-service-secret"),
        llm_provider=env("LLM_PROVIDER", "ollama"),
        ollama_url=env("OLLAMA_URL", "http://ollama:11434"),
        llm_model=env("LLM_MODEL", "qwen2.5:3b"),
        embed_model=env("EMBED_MODEL", "nomic-embed-text"),
        embed_dim=int(env("EMBED_DIM", "768")),
        openai_base_url=env("OPENAI_BASE_URL", ""),
        openai_api_key=env("OPENAI_API_KEY", ""),
        openai_model=env("OPENAI_MODEL", ""),
        analysis_mode=env("ANALYSIS_MODE", "llm"),
        llm_timeout_s=float(env("LLM_TIMEOUT_S", "420")),
        num_ctx=int(env("LLM_NUM_CTX", "8192")),
        services=tuple(s.strip() for s in env("SERVICES", "checkout,payment,inventory").split(",") if s.strip()),
        flags=_flags(env("FLAGS", "payment:fallback-gateway")),
        consumer_name=env("CONSUMER_NAME", "ai-service-1"),
        knowledge_dir=env("KNOWLEDGE_DIR", "/app/knowledge"),
    )
