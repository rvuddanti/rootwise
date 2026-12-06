"""Retry policy for failed deliveries.

A failed message is rejected without requeue. The broker dead-letters it to a retry
queue whose TTL holds it for the retry delay, after which it is dead-lettered back to
the work queue. RabbitMQ records each pass in the `x-death` header. After
`max_attempts` the message is moved to the parking-lot queue for a human to inspect,
instead of looping forever.
"""
from __future__ import annotations

from typing import Any


def _text(value: Any) -> str:
    return value.decode() if isinstance(value, (bytes, bytearray)) else str(value)


def previous_failures(headers: dict | None, queue: str) -> int:
    """How many times this message was already rejected from `queue` (from x-death)."""
    total = 0
    for death in (headers or {}).get("x-death") or []:
        if _text(death.get("queue", "")) == queue and _text(death.get("reason", "")) == "rejected":
            total += int(death.get("count", 1))
    return total


def should_park(attempt: int, max_attempts: int) -> bool:
    """`attempt` is 1-based: the attempt that just failed."""
    return attempt >= max_attempts
