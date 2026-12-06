"""Use case: analyse an incident.

Evidence-first pipeline (see docs/adr/002):
    collect_metrics -> search_logs -> recent_deploys -> retrieve_knowledge -> reason -> propose

Each step is checkpointed. If the process dies mid-analysis, redelivery of the same
IncidentOpened event resumes after the last completed step and re-publishes events
with the same deterministic ids, which the consumer de-duplicates.
"""
from __future__ import annotations

import logging
import time
import uuid
from dataclasses import asdict, dataclass
from datetime import datetime, timedelta, timezone
from typing import Any, Callable

from rootwise_ai import telemetry
from rootwise_ai.application import heuristics
from rootwise_ai.application.evidence import (
    active_signatures,
    build_candidates,
    build_evidence,
    describe_health,
    net_deploys,
)
from rootwise_ai.application.ports import (
    CheckpointPort,
    DeploymentsPort,
    EmbeddingPort,
    EventPublisher,
    KnowledgePort,
    LogsPort,
    MetricsPort,
)
from rootwise_ai.application.reasoning import LLMReasoner, ReasoningError
from rootwise_ai.domain.models import (
    AnalysisResult,
    CandidateAction,
    DeploymentInfo,
    Evidence,
    Hypothesis,
    KnowledgeHit,
    LogSignature,
    ServiceHealth,
    parse_ts,
)

log = logging.getLogger(__name__)
NAMESPACE = uuid.UUID("6f1c3e1e-6b0a-4c55-9a51-5e2a1d1c0b7a")


def event_id(incident_id: str, name: str) -> str:
    return str(uuid.uuid5(NAMESPACE, f"{incident_id}/{name}"))


@dataclass(frozen=True)
class AnalysisSettings:
    services: tuple[str, ...]
    flags: dict[str, list[str]]
    mode: str = "llm"  # llm | heuristic
    deploy_lookback_min: int = 45
    log_lookback_min: int = 10
    baseline_offset_min: int = 15


class AnalyzeIncident:
    def __init__(self, *, metrics: MetricsPort, logs: LogsPort, deployments: DeploymentsPort,
                 knowledge: KnowledgePort | None, embedder: EmbeddingPort | None, reasoner: LLMReasoner | None,
                 checkpoints: CheckpointPort, publisher: EventPublisher, settings: AnalysisSettings,
                 clock: Callable[[], datetime] = lambda: datetime.now(timezone.utc)):
        self.metrics = metrics
        self.logs = logs
        self.deployments = deployments
        self.knowledge = knowledge
        self.embedder = embedder
        self.reasoner = reasoner
        self.checkpoints = checkpoints
        self.publisher = publisher
        self.settings = settings
        self.clock = clock

    # ------------------------------------------------------------------ pipeline

    def run(self, incident_id: str, payload: dict) -> AnalysisResult | None:
        state = self.checkpoints.load(incident_id) or {}
        if state.get("analysis_done"):
            log.info("incident %s already analysed, skipping", incident_id)
            return None
        state.setdefault("steps", {})
        started = time.monotonic()
        opened_at = parse_ts(payload["openedAt"])
        alerts = payload.get("alerts", [])
        now = self.clock()

        health = [ServiceHealth(**h) for h in self._step(
            incident_id, state, "collect_metrics", "Querying Prometheus for latency and error rates",
            lambda: self._metrics(now, opened_at), default=[])]
        signatures = [LogSignature(**s) for s in self._step(
            incident_id, state, "search_logs", "Searching Loki for warning and error signatures",
            lambda: self._logs(opened_at, now), default=[])]
        deploys = [DeploymentInfo(**d) for d in self._step(
            incident_id, state, "recent_deploys", "Checking recent deployments",
            lambda: self._deploys(opened_at), default=[])]
        hits = [KnowledgeHit(**k) for k in self._step(
            incident_id, state, "retrieve_knowledge", "Retrieving similar past incidents and runbooks",
            lambda: self._knowledge(alerts, health, signatures), default=[])]

        evidence = build_evidence(health, signatures, deploys, hits, opened_at)
        candidates = build_candidates(health, deploys, self.settings.flags, self.settings.services)

        result_dict = self._step(
            incident_id, state, "reason", "Reasoning about root cause",
            lambda: self._reason(alerts, health, evidence, candidates), default=None)
        result = self._result_from(result_dict, evidence)
        result.duration_ms = int((time.monotonic() - started) * 1000) + state.get("prior_duration_ms", 0)

        self._publish_results(incident_id, result)
        state["analysis_done"] = True
        self.checkpoints.save(incident_id, state)

        telemetry.ANALYSES.labels(result.mode).inc()
        telemetry.ANALYSIS_DURATION.observe(result.duration_ms / 1000)
        return result

    def _step(self, incident_id: str, state: dict, name: str, description: str,
              fn: Callable[[], tuple[Any, str]], default: Any) -> Any:
        if name in state["steps"]:
            return state["steps"][name]["data"]
        self.publisher.publish("AgentStepRecorded", incident_id,
                               {"step": name, "status": "started", "summary": description, "durationMs": None},
                               event_id(incident_id, f"{name}/started"))
        t0 = time.monotonic()
        try:
            data, summary = fn()
            status = "completed"
        except Exception as e:  # a failing tool degrades the analysis, it does not stop it
            log.warning("step %s failed for %s: %s", name, incident_id, e)
            data, summary, status = default, f"{description} failed: {type(e).__name__}: {str(e)[:200]}", "failed"
        duration = int((time.monotonic() - t0) * 1000)
        state["steps"][name] = {"data": data, "status": status}
        self.checkpoints.save(incident_id, state)
        self.publisher.publish("AgentStepRecorded", incident_id,
                               {"step": name, "status": status, "summary": summary, "durationMs": duration},
                               event_id(incident_id, f"{name}/{status}"))
        return data

    # ------------------------------------------------------------------ tools

    def _metrics(self, now: datetime, opened_at: datetime) -> tuple[list[dict], str]:
        baseline_at = opened_at - timedelta(minutes=self.settings.baseline_offset_min)
        health = self.metrics.service_health(now, baseline_at)
        anomalous = [h for h in health if h.anomalous]
        summary = ("; ".join(describe_health(h) for h in anomalous) if anomalous
                   else f"No anomalous service among {len(health)} checked")
        return [asdict(h) for h in health], summary

    def _logs(self, opened_at: datetime, now: datetime) -> tuple[list[dict], str]:
        start = opened_at - timedelta(minutes=self.settings.log_lookback_min)
        sigs, stale = active_signatures(self.logs.error_signatures(start, now), opened_at)
        services = sorted({s.service for s in sigs})
        note = f"; {stale} stale signature(s) that stopped before the incident omitted" if stale else ""
        return [asdict(s) for s in sigs], (f"Found {len(sigs)} active warning/error signatures across "
                                           f"{len(services)} services ({', '.join(services) or 'none'}){note}")

    def _deploys(self, opened_at: datetime) -> tuple[list[dict], str]:
        deploys, reverted = net_deploys(
            self.deployments.since(opened_at - timedelta(minutes=self.settings.deploy_lookback_min)))
        note = f" ({reverted} later reverted, omitted)" if reverted else ""
        if not deploys:
            return [], f"No deployments with a net change in the {self.settings.deploy_lookback_min} min before the incident{note}"
        listing = ", ".join(f"{d.service} {d.previous_version}->{d.version}" for d in deploys)
        return [asdict(d) for d in deploys], f"{len(deploys)} recent deployment(s): {listing}{note}"

    def _knowledge(self, alerts: list[dict], health: list[ServiceHealth], sigs: list[LogSignature]) -> tuple[list[dict], str]:
        if self.knowledge is None or self.embedder is None:
            return [], "Knowledge base not configured"
        query = " ".join([a.get("summary") or a.get("alertname", "") for a in alerts]
                         + [describe_health(h) for h in health if h.anomalous]
                         + [s.signature for s in sigs[:5]])
        vector = self.embedder.embed([query], "query")[0]
        hits = [h for h in self.knowledge.search(vector, 3) if h.similarity >= 0.55][:2]
        if not hits:
            return [], "No similar past incidents found"
        return [asdict(h) for h in hits], "Similar: " + "; ".join(f"{h.title} ({h.similarity:.2f})" for h in hits)

    # ------------------------------------------------------------------ reasoning

    def _reason(self, alerts: list[dict], health: list[ServiceHealth], evidence: list[Evidence],
                candidates: list[CandidateAction]) -> tuple[dict, str]:
        fallback_reason = None
        if self.settings.mode == "llm" and self.reasoner is not None:
            try:
                r = self.reasoner.reason(alerts, evidence, candidates)
                telemetry.LLM_TOKENS.labels("prompt").inc(r.prompt_tokens)
                telemetry.LLM_TOKENS.labels("completion").inc(r.completion_tokens)
                telemetry.INVALID_CITATIONS.inc(r.invalid_citations)
                result = AnalysisResult("llm", self.reasoner.llm.model_name, evidence, r.hypotheses, r.action,
                                        r.rationale, r.prompt_tokens, r.completion_tokens, invalid_citations=r.invalid_citations)
                return self._result_dict(result), self._summary(result)
            except (ReasoningError, Exception) as e:  # noqa: BLE001 - any model failure falls back
                fallback_reason = f"{type(e).__name__}: {str(e)[:200]}"
                telemetry.LLM_FAILURES.labels(type(e).__name__).inc()
                log.warning("LLM reasoning failed, using heuristics: %s", fallback_reason)
        hypotheses = heuristics.rank(health, evidence)
        action = heuristics.choose_action(hypotheses[0] if hypotheses else None, candidates)
        rationale = (f"Rule-based: {hypotheses[0].category.replace('_', ' ')} in {hypotheses[0].service}"
                     if hypotheses else "No hypothesis")
        result = AnalysisResult("heuristic", None, evidence, hypotheses, action, rationale, fallback_reason=fallback_reason)
        return self._result_dict(result), self._summary(result)

    @staticmethod
    def _summary(r: AnalysisResult) -> str:
        if not r.hypotheses:
            return f"No supported hypothesis ({r.mode})"
        top = r.hypotheses[0]
        note = f" [fallback: {r.fallback_reason}]" if r.fallback_reason else ""
        return f"Top hypothesis ({r.mode}): {top.title} - {top.category}, confidence {top.confidence:.2f}{note}"

    @staticmethod
    def _result_dict(r: AnalysisResult) -> dict:
        return {
            "mode": r.mode, "model": r.model,
            "hypotheses": [asdict(h) for h in r.hypotheses],
            "action": asdict(r.action) if r.action else None,
            "action_rationale": r.action_rationale,
            "prompt_tokens": r.prompt_tokens, "completion_tokens": r.completion_tokens,
            "invalid_citations": r.invalid_citations, "fallback_reason": r.fallback_reason,
        }

    @staticmethod
    def _result_from(d: dict | None, evidence: list[Evidence]) -> AnalysisResult:
        if d is None:
            return AnalysisResult("heuristic", None, evidence, [], None, "analysis failed")
        return AnalysisResult(
            mode=d["mode"], model=d.get("model"), evidence=evidence,
            hypotheses=[Hypothesis(**{**h, "evidence": tuple(h["evidence"])}) for h in d["hypotheses"]],
            action=CandidateAction(**d["action"]) if d.get("action") else None,
            action_rationale=d.get("action_rationale", ""),
            prompt_tokens=d.get("prompt_tokens", 0), completion_tokens=d.get("completion_tokens", 0),
            invalid_citations=d.get("invalid_citations", 0), fallback_reason=d.get("fallback_reason"),
        )

    # ------------------------------------------------------------------ output

    def _publish_results(self, incident_id: str, r: AnalysisResult) -> None:
        self.publisher.publish("HypothesesProposed", incident_id, {
            "mode": r.mode,
            "model": r.model,
            "evidence": [{"id": e.id, "kind": e.kind, "service": e.service, "text": e.text} for e in r.evidence],
            "hypotheses": [{"title": h.title, "service": h.service, "category": h.category, "confidence": h.confidence,
                            "evidence": list(h.evidence), "reasoning": h.reasoning} for h in r.hypotheses],
            "usage": {"promptTokens": r.prompt_tokens, "completionTokens": r.completion_tokens},
            "durationMs": r.duration_ms,
        }, event_id(incident_id, "hypotheses"))
        if r.action:
            self.publisher.publish("RemediationProposed", incident_id, {
                "action": r.action.action,
                "targetService": r.action.target_service,
                "parameter": r.action.parameter,
                "rationale": r.action_rationale or r.action.description,
            }, event_id(incident_id, "remediation"))
            summary = f"Proposed for human approval: {r.action.description}"
        else:
            summary = "No safe remediation identified; escalate to on-call"
        self.publisher.publish("AgentStepRecorded", incident_id,
                               {"step": "propose_remediation", "status": "completed", "summary": summary, "durationMs": 0},
                               event_id(incident_id, "propose_remediation/completed"))
