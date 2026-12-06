"""NotificationRequested, as defined by contracts/events/notification-requested.schema.json."""
from __future__ import annotations

import json
import re
from dataclasses import dataclass, field

KINDS = ("opened", "approval_required", "executed", "failed", "resolved", "digest")
SEVERITIES = ("critical", "warning", "info")
_SERVICE = re.compile(r"^[a-z0-9-]+$")


class InvalidMessage(ValueError):
    """A message that can never be delivered (poison): parked at once, never retried."""


@dataclass(frozen=True)
class Notification:
    event_id: str
    occurred_at: str
    incident_id: str | None
    kind: str
    severity: str
    service: str
    title: str
    message: str
    url: str
    facts: dict = field(default_factory=dict)

    @property
    def routing_key(self) -> str:
        return f"{self.kind}.{self.severity}.{self.service}"

    def to_feed_item(self) -> dict:
        return {"eventId": self.event_id, "occurredAt": self.occurred_at, "incidentId": self.incident_id,
                "kind": self.kind, "severity": self.severity, "service": self.service, "title": self.title,
                "message": self.message, "url": self.url}


def parse(body: bytes | str) -> Notification:
    """Parses and checks an envelope; raises InvalidMessage for anything malformed."""
    try:
        env = json.loads(body)
        p = env["payload"]
        if env.get("type") != "NotificationRequested":
            raise InvalidMessage(f"unexpected type {env.get('type')!r}")
        n = Notification(
            event_id=str(env["eventId"]), occurred_at=str(env["occurredAt"]), incident_id=env.get("incidentId"),
            kind=p["kind"], severity=p["severity"], service=p["service"], title=str(p["title"]),
            message=str(p["message"]), url=str(p["url"]), facts=dict(p.get("facts") or {}))
    except InvalidMessage:
        raise
    except (ValueError, KeyError, TypeError, AttributeError) as e:
        raise InvalidMessage(f"malformed notification: {type(e).__name__}: {e}") from e
    if n.kind not in KINDS or n.severity not in SEVERITIES or not _SERVICE.match(n.service):
        raise InvalidMessage(f"invalid kind/severity/service: {n.kind}/{n.severity}/{n.service}")
    return n
