from __future__ import annotations

import re
from datetime import datetime, timezone

import httpx

from rootwise_ai.domain.models import LogSignature

_UUID = re.compile(r"\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b", re.I)
_HEX = re.compile(r"\b(?=[0-9a-f]*\d)[0-9a-f]{8,}\b", re.I)
_NUM = re.compile(r"\d+")


def normalise(message: str) -> str:
    """Collapses ids and numbers so identical log statements group into one signature."""
    message = _UUID.sub("<id>", message)
    message = _HEX.sub("<id>", message)
    return _NUM.sub("<N>", message).strip()


class LokiLogs:
    """Read-only log tool: groups WARN/ERROR lines into signatures with counts."""

    def __init__(self, base_url: str, services: tuple[str, ...], http: httpx.Client):
        self.base_url = base_url.rstrip("/")
        self.services = services
        self.http = http

    def error_signatures(self, start: datetime, end: datetime) -> list[LogSignature]:
        query = f'{{app=~"{"|".join(self.services)}", level=~"WARN|ERROR"}}'
        resp = self.http.get(f"{self.base_url}/loki/api/v1/query_range", params={
            "query": query,
            "start": int(start.timestamp() * 1e9),
            "end": int(end.timestamp() * 1e9),
            "limit": 3000,
            "direction": "backward",
        }, timeout=15)
        resp.raise_for_status()
        groups: dict[tuple[str, str, str], list] = {}
        for stream in resp.json()["data"]["result"]:
            labels = stream.get("stream", {})
            app, level = labels.get("app", "unknown"), labels.get("level", "")
            for ts, line in stream.get("values", []):
                message = line.split(" - ", 1)[1] if " - " in line else line
                key = (app, level, normalise(message))
                entry = groups.setdefault(key, [0, message.strip(), 0])
                entry[0] += 1
                entry[2] = max(entry[2], int(ts))
        signatures = [
            LogSignature(app, level, sig, count, sample[:300],
                         datetime.fromtimestamp(last_ns / 1e9, tz=timezone.utc).isoformat())
            for (app, level, sig), (count, sample, last_ns) in groups.items()
        ]
        signatures.sort(key=lambda s: -s.count)
        return signatures
