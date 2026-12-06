"""Redis adapters: the delivery ledger and the in-app notification feed.

Keys (all under "rootwise:notify:"):
  sent:<channel>:<eventId>          SET NX-style marker with TTL  -> idempotent delivery
  throttle:<channel>:<kind>:<svc>   SET NX EX, value = owning event id -> storm throttle
  throttle:...:suppressed           INCR with the same TTL         -> how many were dropped
  feed                              LPUSH + LTRIM (capped list)    -> newest-first in-app feed
"""
from __future__ import annotations

import json

import redis

from rootwise_notify.domain import Notification

PREFIX = "rootwise:notify:"


class RedisLedger:
    def __init__(self, client: redis.Redis):
        self.r = client

    def already_sent(self, channel: str, event_id: str) -> bool:
        return bool(self.r.exists(f"{PREFIX}sent:{channel}:{event_id}"))

    def mark_sent(self, channel: str, event_id: str, ttl_s: int) -> None:
        self.r.set(f"{PREFIX}sent:{channel}:{event_id}", "1", ex=ttl_s)

    def claim(self, key: str, owner: str, ttl_s: int) -> bool:
        full = PREFIX + key
        if self.r.set(full, owner, nx=True, ex=ttl_s):
            return True
        return self.r.get(full) == owner

    def count_suppressed(self, key: str) -> int:
        full = f"{PREFIX}{key}:suppressed"
        pipe = self.r.pipeline()
        pipe.incr(full)
        pipe.expire(full, max(1, self.r.ttl(PREFIX + key)))
        return int(pipe.execute()[0])


class InAppChannel:
    """The bell in the web UI: a capped, newest-first list in Redis."""

    name = "inapp"

    def __init__(self, client: redis.Redis, size: int):
        self.r = client
        self.size = size

    def send(self, n: Notification) -> None:
        pipe = self.r.pipeline()  # MULTI/EXEC: push and trim together
        pipe.lpush(PREFIX + "feed", json.dumps(n.to_feed_item()))
        pipe.ltrim(PREFIX + "feed", 0, self.size - 1)
        pipe.execute()

    def recent(self, limit: int) -> list[dict]:
        return [json.loads(x) for x in self.r.lrange(PREFIX + "feed", 0, max(0, limit - 1))]
