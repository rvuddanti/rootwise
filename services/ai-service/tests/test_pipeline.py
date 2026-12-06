"""Pipeline behaviour: contract conformance of every published event, checkpoint/resume,
idempotency, and postmortem drafting."""
import json
import os
from datetime import timedelta
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator

from evals.run_evals import FLAGS, SERVICES, fixtures
from rootwise_ai.adapters.memory import (
    ConstantEmbedder,
    FixedDeployments,
    FixedKnowledge,
    FixedLogs,
    FixedMetrics,
    MemoryCheckpoints,
    RecordingPublisher,
    ScriptedLLM,
)
from rootwise_ai.application.analyze_incident import AnalysisSettings, AnalyzeIncident
from rootwise_ai.application.postmortem import DraftPostmortem
from rootwise_ai.domain.models import DeploymentInfo, KnowledgeHit, LogSignature, ServiceHealth, parse_ts

CONTRACTS = Path(os.environ["CONTRACTS_DIR"]) if "CONTRACTS_DIR" in os.environ \
    else Path(__file__).resolve().parents[3] / "contracts"
SCHEMA_FILES = {
    "AgentStepRecorded": "agent-step-recorded.schema.json",
    "HypothesesProposed": "hypotheses-proposed.schema.json",
    "RemediationProposed": "remediation-proposed.schema.json",
    "PostmortemDrafted": "postmortem-drafted.schema.json",
    "AnalysisFailed": "analysis-failed.schema.json",
}
INCIDENT = "2b0d0c0e-6c1a-4f3e-9d43-5a0f3c1e9b10"


def validator(event_type: str) -> Draft202012Validator:
    schema = json.loads((CONTRACTS / "events" / SCHEMA_FILES[event_type]).read_text(encoding="utf-8"))
    return Draft202012Validator(schema)


class FlakyPublisher(RecordingPublisher):
    """Fails once when a given event type is published, simulating a crash mid-analysis."""

    def __init__(self, fail_on: str):
        super().__init__()
        self.fail_on = fail_on

    def publish(self, event_type, incident_id, payload, event_id):
        if event_type == self.fail_on and self.fail_on:
            self.fail_on = ""
            raise ConnectionError("redis went away")
        super().publish(event_type, incident_id, payload, event_id)


def make(fx, publisher, checkpoints, metrics=None, llm=None):
    opened = parse_ts(fx["opened_at"])
    from rootwise_ai.application.reasoning import LLMReasoner
    return AnalyzeIncident(
        metrics=metrics or FixedMetrics([ServiceHealth(**h) for h in fx["health"]]),
        logs=FixedLogs([LogSignature(**s) for s in fx["logs"]]),
        deployments=FixedDeployments([DeploymentInfo(**d) for d in fx["deploys"]]),
        knowledge=FixedKnowledge([KnowledgeHit(**k) for k in fx["knowledge"]]),
        embedder=ConstantEmbedder(),
        reasoner=LLMReasoner(llm, SERVICES) if llm else None,
        checkpoints=checkpoints,
        publisher=publisher,
        settings=AnalysisSettings(SERVICES, FLAGS, "llm" if llm else "heuristic"),
        clock=lambda: opened + timedelta(minutes=1),
    )


@pytest.mark.parametrize("fx", fixtures(), ids=lambda fx: fx["name"])
def test_every_published_event_matches_the_contract(fx):
    publisher = RecordingPublisher()
    make(fx, publisher, MemoryCheckpoints()).run(INCIDENT, {"openedAt": fx["opened_at"], "alerts": fx["alerts"]})
    assert publisher.of_type("HypothesesProposed")
    for event in publisher.events:
        errors = sorted(validator(event["type"]).iter_errors(event), key=str)
        assert not errors, f"{event['type']}: {[e.message for e in errors]}"


def test_published_hypotheses_only_cite_published_evidence():
    publisher = RecordingPublisher()
    fx = fixtures()[0]
    make(fx, publisher, MemoryCheckpoints()).run(INCIDENT, {"openedAt": fx["opened_at"], "alerts": fx["alerts"]})
    payload = publisher.of_type("HypothesesProposed")[0]["payload"]
    ids = {e["id"] for e in payload["evidence"]}
    for h in payload["hypotheses"]:
        assert set(h["evidence"]) <= ids


def test_resumes_from_checkpoint_after_crash_without_redoing_completed_steps():
    fx = fixtures()[0]
    checkpoints = MemoryCheckpoints()
    metrics = FixedMetrics([ServiceHealth(**h) for h in fx["health"]])
    payload = {"openedAt": fx["opened_at"], "alerts": fx["alerts"]}

    crashing = FlakyPublisher(fail_on="HypothesesProposed")
    with pytest.raises(ConnectionError):
        make(fx, crashing, checkpoints, metrics).run(INCIDENT, payload)
    assert metrics.calls == 1

    retry = RecordingPublisher()
    make(fx, retry, checkpoints, metrics).run(INCIDENT, payload)
    assert metrics.calls == 1, "metrics step must come from the checkpoint"
    assert retry.of_type("HypothesesProposed") and retry.of_type("RemediationProposed")


def test_event_ids_are_deterministic_so_redelivery_is_deduplicated_downstream():
    fx = fixtures()[0]
    payload = {"openedAt": fx["opened_at"], "alerts": fx["alerts"]}
    a, b = RecordingPublisher(), RecordingPublisher()
    make(fx, a, MemoryCheckpoints()).run(INCIDENT, payload)
    make(fx, b, MemoryCheckpoints()).run(INCIDENT, payload)
    assert [e["eventId"] for e in a.events] == [e["eventId"] for e in b.events]


def test_second_delivery_after_completion_is_a_no_op():
    fx = fixtures()[0]
    checkpoints = MemoryCheckpoints()
    payload = {"openedAt": fx["opened_at"], "alerts": fx["alerts"]}
    make(fx, RecordingPublisher(), checkpoints).run(INCIDENT, payload)
    again = RecordingPublisher()
    assert make(fx, again, checkpoints).run(INCIDENT, payload) is None
    assert again.events == []


RESOLVED = {
    "title": "p99 latency above 1s on payment",
    "primaryService": "payment",
    "openedAt": "2026-01-01T10:05:00Z",
    "resolvedAt": "2026-01-01T10:14:00Z",
    "alerts": [{"alertname": "HighLatencyP99", "service": "payment", "status": "RESOLVED",
                "startsAt": "2026-01-01T10:04:30Z", "endsAt": "2026-01-01T10:13:40Z"}],
    "hypotheses": [{"title": "Bad deploy of payment", "service": "payment", "category": "bad_deploy",
                    "confidence": 0.86, "reasoning": "Latency began right after 2.3.1. Contact ops@example.com"}],
    "actions": [{"action": "ROLLBACK", "targetService": "payment", "parameter": "2.3.0", "status": "EXECUTED",
                 "decidedBy": "responder", "decidedAt": "2026-01-01T10:09:00Z"}],
    "steps": [],
}


def test_postmortem_template_fallback_is_redacted_and_indexed():
    publisher, knowledge = RecordingPublisher(), FixedKnowledge([])
    md = DraftPostmortem(llm=ScriptedLLM(["too short"]), embedder=ConstantEmbedder(), knowledge=knowledge,
                         checkpoints=MemoryCheckpoints(), publisher=publisher).run(INCIDENT, RESOLVED)
    assert "## Root cause" in md and "ROLLBACK payment 2.3.0" in md
    assert "ops@example.com" not in md
    event = publisher.of_type("PostmortemDrafted")[0]
    assert event["payload"]["mode"] == "template"
    assert not list(validator("PostmortemDrafted").iter_errors(event))
    assert knowledge.added and knowledge.added[0][0] == "postmortem"


@pytest.mark.parametrize("actions", [
    [],  # recovered without a Rootwise action
    [{**RESOLVED["actions"][0], "decidedAt": "2026-01-01T10:06:00Z"}],  # 8 min later: the action did not fix it
    [{**RESOLVED["actions"][0], "status": "REJECTED"}],
])
def test_unverified_postmortem_is_published_but_not_fed_back(actions):
    """Regression: a wrong diagnosis from a failed run was indexed and misled the next analysis."""
    publisher, knowledge = RecordingPublisher(), FixedKnowledge([])
    DraftPostmortem(llm=None, embedder=ConstantEmbedder(), knowledge=knowledge, checkpoints=MemoryCheckpoints(),
                    publisher=publisher).run(INCIDENT, {**RESOLVED, "actions": actions})
    assert publisher.of_type("PostmortemDrafted")
    assert knowledge.added == []


def test_postmortem_uses_llm_text_when_well_formed():
    text = "## Summary\nx\n## Impact\nx\n## Timeline\nx\n## Root cause\nx\n## Resolution\nx\n## Follow-ups\nx"
    publisher = RecordingPublisher()
    DraftPostmortem(llm=ScriptedLLM([text]), embedder=None, knowledge=None, checkpoints=MemoryCheckpoints(),
                    publisher=publisher).run(INCIDENT, RESOLVED)
    assert publisher.of_type("PostmortemDrafted")[0]["payload"]["mode"] == "llm"
