from __future__ import annotations

import os
from dataclasses import dataclass


def env(name: str, default: str) -> str:
    return os.environ.get(name, default)


@dataclass(frozen=True)
class Settings:
    rabbitmq_url: str
    redis_url: str
    smtp_host: str
    smtp_port: int
    mail_from: str
    mail_to: str
    max_attempts: int
    retry_delay_ms: int
    throttle_seconds: int
    dedup_ttl_seconds: int
    feed_size: int
    prefetch: int


def load_settings() -> Settings:
    return Settings(
        rabbitmq_url=env("RABBITMQ_URL", "amqp://rootwise:rootwise@rabbitmq:5672/"),
        redis_url=env("REDIS_URL", "redis://redis:6379/0"),
        smtp_host=env("SMTP_HOST", "mailpit"),
        smtp_port=int(env("SMTP_PORT", "1025")),
        mail_from=env("MAIL_FROM", "Rootwise <rootwise@rootwise.local>"),
        mail_to=env("MAIL_TO", "oncall@rootwise.local"),
        max_attempts=int(env("NOTIFY_MAX_ATTEMPTS", "4")),
        retry_delay_ms=int(env("NOTIFY_RETRY_DELAY_MS", "10000")),
        throttle_seconds=int(env("NOTIFY_THROTTLE_SECONDS", "300")),
        dedup_ttl_seconds=int(env("NOTIFY_DEDUP_TTL_SECONDS", str(7 * 24 * 3600))),
        feed_size=int(env("NOTIFY_FEED_SIZE", "200")),
        prefetch=int(env("NOTIFY_PREFETCH", "10")),
    )
