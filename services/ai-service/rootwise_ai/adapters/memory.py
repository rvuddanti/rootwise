"""In-memory adapters for tests and offline evals (replayed incidents)."""
from __future__ import annotations

import copy
import json
from datetime import datetime

from rootwise_ai.application.ports import Completion
from rootwise_ai.domain.models import DeploymentInfo, KnowledgeHit, LogSignature, ServiceHealth


class FixedMetrics:
    def __init__(self, health: list[ServiceHealth]):
        self.health = health
        self.calls = 0

    def service_health(self, now: datetime, baseline_at: datetime) -> list[ServiceHealth]:
        self.calls += 1
        return self.health


class FixedLogs:
    def __init__(self, signatures: list[LogSignature]):
        self.signatures = signatures

    def error_signatures(self, start: datetime, end: datetime) -> list[LogSignature]:
        return self.signatures


class FixedDeployments:
    def __init__(self, deploys: list[DeploymentInfo]):
        self.deploys = deploys

    def since(self, start: datetime) -> list[DeploymentInfo]:
        return self.deploys


class FixedKnowledge:
    def __init__(self, hits: list[KnowledgeHit]):
        self.hits = hits
        self.added: list[tuple[str, str, str]] = []

    def search(self, embedding: list[float], k: int) -> list[KnowledgeHit]:
        return self.hits[:k]

    def add(self, kind: str, title: str, content: str, embedding: list[float]) -> None:
        self.added.append((kind, title, content))

    def count(self) -> int:
        return len(self.hits) + len(self.added)


class ConstantEmbedder:
    def embed(self, texts: list[str], kind: str) -> list[list[float]]:
        return [[0.1] * 8 for _ in texts]


class MemoryCheckpoints:
    def __init__(self) -> None:
        self.states: dict[str, dict] = {}

    def load(self, incident_id: str) -> dict | None:
        state = self.states.get(incident_id)
        return copy.deepcopy(state) if state is not None else None

    def save(self, incident_id: str, state: dict) -> None:
        # round-trip through JSON like the real store does
        self.states[incident_id] = json.loads(json.dumps(state))


class RecordingPublisher:
    def __init__(self) -> None:
        self.events: list[dict] = []

    def publish(self, event_type: str, incident_id: str, payload: dict, event_id: str) -> None:
        self.events.append({"eventId": event_id, "type": event_type, "occurredAt": "2026-01-01T00:00:00Z",
                            "incidentId": incident_id, "payload": copy.deepcopy(payload)})

    def of_type(self, event_type: str) -> list[dict]:
        return [e for e in self.events if e["type"] == event_type]


class ScriptedLLM:
    """Returns canned completions in order; for testing validation and retries."""

    model_name = "scripted"

    def __init__(self, responses: list[str]):
        self.responses = list(responses)
        self.prompts: list[str] = []
        self.schemas: list[dict] = []

    def complete_json(self, system: str, user: str, schema: dict) -> Completion:
        self.prompts.append(user)
        self.schemas.append(schema)
        return Completion(self.responses.pop(0), 100, 50)

    def complete_text(self, system: str, user: str) -> Completion:
        self.prompts.append(user)
        return Completion(self.responses.pop(0), 100, 50)
