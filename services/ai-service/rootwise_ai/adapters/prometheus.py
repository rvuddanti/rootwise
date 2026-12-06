from __future__ import annotations

import math
from datetime import datetime

import httpx

from rootwise_ai.domain.models import ServiceHealth


class PrometheusMetrics:
    """Read-only metrics tool. Queries Spring Boot's http_server_requests histograms."""

    def __init__(self, base_url: str, services: tuple[str, ...], http: httpx.Client):
        self.base_url = base_url.rstrip("/")
        self.services = services
        self.http = http
        sel = f'application=~"{"|".join(services)}", uri!~"/actuator.*|/admin.*"'
        self.p99 = f"histogram_quantile(0.99, sum by (le, application) (rate(http_server_requests_seconds_bucket{{{sel}}}[2m])))"
        self.errors = (f'sum by (application) (rate(http_server_requests_seconds_count{{{sel}, status=~"5.."}}[2m]))'
                       f" / sum by (application) (rate(http_server_requests_seconds_count{{{sel}}}[2m]))")
        self.rps = f"sum by (application) (rate(http_server_requests_seconds_count{{{sel}}}[2m]))"

    def service_health(self, now: datetime, baseline_at: datetime) -> list[ServiceHealth]:
        p99, p99_base = self._query(self.p99, now), self._query(self.p99, baseline_at)
        err, err_base = self._query(self.errors, now), self._query(self.errors, baseline_at)
        rps = self._query(self.rps, now)
        return [
            ServiceHealth(
                service=s,
                p99_s=p99.get(s),
                p99_baseline_s=p99_base.get(s),
                error_rate=err.get(s, 0.0 if s in rps else None),
                error_rate_baseline=err_base.get(s, 0.0 if s in p99_base else None),
                rps=rps.get(s),
            )
            for s in self.services
        ]

    def _query(self, promql: str, at: datetime) -> dict[str, float]:
        resp = self.http.get(f"{self.base_url}/api/v1/query", params={"query": promql, "time": at.timestamp()}, timeout=10)
        resp.raise_for_status()
        out: dict[str, float] = {}
        for item in resp.json()["data"]["result"]:
            value = float(item["value"][1])
            if not math.isnan(value) and not math.isinf(value):
                out[item["metric"].get("application", "")] = round(value, 4)
        return out
