"""Use case: deliver one notification to one channel, exactly once in effect.

RabbitMQ and the outbox are at-least-once, so the same event can arrive twice; the
ledger (Redis) turns that into an effectively-once send. A flapping alert can also
open and resolve incidents in a loop; "opened" notifications are therefore throttled
per channel and service. Approvals, failures and resolutions are never throttled.
"""
from __future__ import annotations

import enum
import logging

from rootwise_notify.application.ports import Channel, Ledger
from rootwise_notify.domain import Notification

log = logging.getLogger(__name__)

THROTTLED_KINDS = frozenset({"opened"})


class Outcome(str, enum.Enum):
    SENT = "sent"
    DUPLICATE = "duplicate"
    THROTTLED = "throttled"


class DeliverNotification:
    def __init__(self, channels: dict[str, Channel], ledger: Ledger, throttle_s: int, dedup_ttl_s: int):
        self.channels = channels
        self.ledger = ledger
        self.throttle_s = throttle_s
        self.dedup_ttl_s = dedup_ttl_s

    def __call__(self, channel_name: str, n: Notification) -> Outcome:
        channel = self.channels[channel_name]
        if self.ledger.already_sent(channel_name, n.event_id):
            return Outcome.DUPLICATE
        if n.kind in THROTTLED_KINDS:
            key = f"throttle:{channel_name}:{n.kind}:{n.service}"
            # The owner is the event id, so a retry of the same event is not throttled by itself.
            if not self.ledger.claim(key, n.event_id, self.throttle_s):
                suppressed = self.ledger.count_suppressed(key)
                log.info("throttled %s %s for %s (%d suppressed in window)", channel_name, n.kind, n.service, suppressed)
                return Outcome.THROTTLED
        channel.send(n)  # raises -> caller retries
        self.ledger.mark_sent(channel_name, n.event_id, self.dedup_ttl_s)
        return Outcome.SENT
