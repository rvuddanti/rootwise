from __future__ import annotations

from datetime import datetime, timezone

import httpx

from rootwise_ai.domain.models import DeploymentInfo


class IncidentApiDeployments:
    """Reads deployment history from incident-service with a read-only service identity."""

    def __init__(self, base_url: str, user: str, password: str, http: httpx.Client):
        self.base_url = base_url.rstrip("/")
        self.auth = (user, password)
        self.http = http

    def since(self, start: datetime) -> list[DeploymentInfo]:
        iso = start.astimezone(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        resp = self.http.get(f"{self.base_url}/api/deployments", params={"since": iso}, auth=self.auth, timeout=10)
        resp.raise_for_status()
        return [
            DeploymentInfo(
                service=d["service"],
                version=d["version"],
                previous_version=d.get("previousVersion"),
                deployed_by=d.get("deployedBy", "unknown"),
                deployed_at=d["deployedAt"],
            )
            for d in resp.json()
        ]
