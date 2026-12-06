"""Redis Streams adapter: publisher and consumer-group worker."""
from __future__ import annotations

import json
import logging
import threading
import time
from datetime import datetime, timezone
from typing import Callable

import redis

log = logging.getLogger(__name__)

INCIDENTS = "rootwise.incidents"
ANALYSIS = "rootwise.analysis"
MAX_ATTEMPTS = 3


class StreamPublisher:
    def __init__(self, client: redis.Redis, stream: str = ANALYSIS):
        self.client = client
        self.stream = stream

    def publish(self, event_type: str, incident_id: str, payload: dict, event_id: str) -> None:
        envelope = {
            "eventId": event_id,
            "type": event_type,
            "occurredAt": datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z"),
            "incidentId": incident_id,
            "payload": payload,
        }
        self.client.xadd(self.stream, {"event": json.dumps(envelope)}, maxlen=10000, approximate=True)


Handler = Callable[[str, dict], None]


class StreamWorker:
    """At-least-once consumer. Acks only after the handler returns; replays its own
    pending messages on start; gives up on a message after MAX_ATTEMPTS and reports it."""

    def __init__(self, client: redis.Redis, stream: str, group: str, consumer: str,
                 handlers: dict[str, Handler], on_poison: Callable[[str, str], None]):
        self.client = client
        self.stream = stream
        self.group = group
        self.consumer = consumer
        self.handlers = handlers
        self.on_poison = on_poison
        self.attempts: dict[str, int] = {}
        self.alive = False

    def run(self, stop: threading.Event) -> None:
        while not stop.is_set():
            try:
                self._ensure_group()
                self._loop(stop)
            except redis.RedisError as e:
                self.alive = False
                log.warning("stream worker error (%s), reconnecting in 3s", e)
                stop.wait(3)

    def _ensure_group(self) -> None:
        try:
            self.client.xgroup_create(self.stream, self.group, id="0", mkstream=True)
        except redis.ResponseError as e:
            if "BUSYGROUP" not in str(e):
                raise

    def _loop(self, stop: threading.Event) -> None:
        replay_pending = True
        self.alive = True
        log.info("consuming %s as %s/%s", self.stream, self.group, self.consumer)
        while not stop.is_set():
            start_id = "0" if replay_pending else ">"
            response = self.client.xreadgroup(self.group, self.consumer, {self.stream: start_id}, count=1,
                                              block=None if replay_pending else 5000)
            messages = response[0][1] if response else []
            if replay_pending and not messages:
                replay_pending = False
                continue
            for message_id, fields in messages:
                if self._handle(message_id, fields):
                    self.client.xack(self.stream, self.group, message_id)
                else:
                    replay_pending = True
                    stop.wait(5)

    def _handle(self, message_id: str, fields: dict) -> bool:
        raw = fields.get("event")
        if raw is None:
            return True
        try:
            event = json.loads(raw)
        except json.JSONDecodeError:
            log.error("dropping malformed message %s", message_id)
            return True
        handler = self.handlers.get(event.get("type"))
        if handler is None:
            return True
        try:
            handler(event["incidentId"], event.get("payload", {}))
            self.attempts.pop(message_id, None)
            return True
        except Exception as e:  # noqa: BLE001
            n = self.attempts.get(message_id, 0) + 1
            self.attempts[message_id] = n
            log.exception("handler for %s failed (attempt %d/%d)", event.get("type"), n, MAX_ATTEMPTS)
            if n >= MAX_ATTEMPTS:
                self.on_poison(event.get("incidentId", ""), f"{type(e).__name__}: {str(e)[:300]}")
                self.attempts.pop(message_id, None)
                return True
            time.sleep(1)
            return False
