"""In-memory adapters for tests."""
from __future__ import annotations

from rootwise_notify.domain import Notification


class MemoryLedger:
    def __init__(self):
        self.sent: set[tuple[str, str]] = set()
        self.claims: dict[str, str] = {}
        self.suppressed: dict[str, int] = {}

    def already_sent(self, channel: str, event_id: str) -> bool:
        return (channel, event_id) in self.sent

    def mark_sent(self, channel: str, event_id: str, ttl_s: int) -> None:
        self.sent.add((channel, event_id))

    def claim(self, key: str, owner: str, ttl_s: int) -> bool:
        return self.claims.setdefault(key, owner) == owner

    def count_suppressed(self, key: str) -> int:
        self.suppressed[key] = self.suppressed.get(key, 0) + 1
        return self.suppressed[key]


class RecordingChannel:
    def __init__(self, name: str, failures: int = 0):
        self.name = name
        self.failures = failures
        self.delivered: list[Notification] = []

    def send(self, n: Notification) -> None:
        if self.failures > 0:
            self.failures -= 1
            raise ConnectionError(f"{self.name} unavailable")
        self.delivered.append(n)
