"""Ports: what the use cases need from the outside world. Adapters implement them."""
from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime
from typing import Literal, Protocol

from rootwise_ai.domain.models import DeploymentInfo, KnowledgeHit, LogSignature, ServiceHealth


@dataclass(frozen=True)
class Completion:
    text: str
    prompt_tokens: int = 0
    completion_tokens: int = 0


class LLMPort(Protocol):
    model_name: str

    def complete_json(self, system: str, user: str, schema: dict) -> Completion: ...

    def complete_text(self, system: str, user: str) -> Completion: ...


class EmbeddingPort(Protocol):
    def embed(self, texts: list[str], kind: Literal["query", "document"]) -> list[list[float]]: ...


class MetricsPort(Protocol):
    def service_health(self, now: datetime, baseline_at: datetime) -> list[ServiceHealth]: ...


class LogsPort(Protocol):
    def error_signatures(self, start: datetime, end: datetime) -> list[LogSignature]: ...


class DeploymentsPort(Protocol):
    def since(self, start: datetime) -> list[DeploymentInfo]: ...


class KnowledgePort(Protocol):
    def search(self, embedding: list[float], k: int) -> list[KnowledgeHit]: ...

    def add(self, kind: str, title: str, content: str, embedding: list[float]) -> None: ...

    def count(self) -> int: ...


class CheckpointPort(Protocol):
    def load(self, incident_id: str) -> dict | None: ...

    def save(self, incident_id: str, state: dict) -> None: ...


class EventPublisher(Protocol):
    def publish(self, event_type: str, incident_id: str, payload: dict, event_id: str) -> None: ...
