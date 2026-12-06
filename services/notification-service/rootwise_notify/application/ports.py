from __future__ import annotations

from typing import Protocol

from rootwise_notify.domain import Notification


class Channel(Protocol):
    """A delivery channel (email, in-app feed, ...). Raises on failure so the message is retried."""

    name: str

    def send(self, n: Notification) -> None: ...


class Ledger(Protocol):
    """Shared delivery state, so redeliveries and alert storms are handled across replicas."""

    def already_sent(self, channel: str, event_id: str) -> bool: ...

    def mark_sent(self, channel: str, event_id: str, ttl_s: int) -> None: ...

    def claim(self, key: str, owner: str, ttl_s: int) -> bool:
        """True if `owner` holds `key` (newly claimed, or already held by the same owner)."""
        ...

    def count_suppressed(self, key: str) -> int: ...
