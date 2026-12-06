"""Domain model of an incident analysis. Pure data, no I/O."""
from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timezone

CATEGORIES = ("bad_deploy", "resource_exhaustion", "dependency_degradation", "downstream_symptom", "other")
ACTIONS = ("ROLLBACK", "RESTART", "SET_FLAG")


def parse_ts(value: str) -> datetime:
    dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
    return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)


@dataclass(frozen=True)
class ServiceHealth:
    service: str
    p99_s: float | None = None
    p99_baseline_s: float | None = None
    error_rate: float | None = None
    error_rate_baseline: float | None = None
    rps: float | None = None

    @property
    def anomalous(self) -> bool:
        p99 = self.p99_s or 0.0
        err = self.error_rate or 0.0
        if p99 > 1.0 or err > 0.05:
            return True
        base = self.p99_baseline_s
        return bool(base) and p99 > 0.5 and p99 > 3 * base


@dataclass(frozen=True)
class LogSignature:
    service: str
    level: str
    signature: str
    count: int
    sample: str = ""
    last_seen: str | None = None  # ISO-8601; None when the source cannot tell


@dataclass(frozen=True)
class DeploymentInfo:
    service: str
    version: str
    previous_version: str | None
    deployed_by: str
    deployed_at: str


@dataclass(frozen=True)
class KnowledgeHit:
    kind: str
    title: str
    content: str
    similarity: float


@dataclass(frozen=True)
class Evidence:
    id: str
    kind: str  # metric | log | deploy | knowledge
    service: str | None
    text: str


@dataclass(frozen=True)
class Hypothesis:
    title: str
    service: str
    category: str
    confidence: float
    evidence: tuple[str, ...]
    reasoning: str


@dataclass(frozen=True)
class CandidateAction:
    id: str
    action: str
    target_service: str
    parameter: str | None
    description: str


@dataclass
class AnalysisResult:
    mode: str  # llm | heuristic
    model: str | None
    evidence: list[Evidence]
    hypotheses: list[Hypothesis]
    action: CandidateAction | None
    action_rationale: str
    prompt_tokens: int = 0
    completion_tokens: int = 0
    duration_ms: int = 0
    invalid_citations: int = 0
    fallback_reason: str | None = None
    extra: dict = field(default_factory=dict)
