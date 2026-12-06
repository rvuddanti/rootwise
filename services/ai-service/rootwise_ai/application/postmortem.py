"""Use case: draft a blameless postmortem when an incident resolves, and feed it back
into the knowledge base so future analyses can retrieve it."""
from __future__ import annotations

import logging

from rootwise_ai.application.analyze_incident import event_id
from rootwise_ai.application.ports import CheckpointPort, EmbeddingPort, EventPublisher, KnowledgePort, LLMPort
from rootwise_ai.application.redaction import redact
from rootwise_ai.domain.models import parse_ts

log = logging.getLogger(__name__)

SYSTEM_PROMPT = """You write concise, blameless incident postmortems in Markdown.
Use only the facts provided. Do not invent times, numbers, people or causes.
Use exactly these sections: ## Summary, ## Impact, ## Timeline, ## Root cause, ## Resolution, ## Follow-ups.
Keep it under 300 words."""

FOLLOW_UPS = {
    "bad_deploy": "Add a canary stage with automatic latency/error gates before full rollout.",
    "resource_exhaustion": "Add connection-pool saturation alerts and fix the leak; add leak detection to CI soak tests.",
    "dependency_degradation": "Add a circuit breaker and timeout budget for the external dependency; make the fallback default.",
}


VERIFIED_RECOVERY_MIN = 5


def verified_fix(payload: dict) -> bool:
    """True when an executed Rootwise action was followed by recovery within a few minutes.

    Only such postmortems are fed back into the knowledge base. An unverified diagnosis
    (wrong action, or recovery by other means) would otherwise become a misleading
    precedent for the next analysis: the feedback loop would poison its own retrieval.
    """
    resolved = parse_ts(payload["resolvedAt"])
    for a in payload.get("actions", []):
        if a.get("status") == "EXECUTED" and a.get("decidedAt"):
            minutes = (resolved - parse_ts(a["decidedAt"])).total_seconds() / 60
            if 0 <= minutes <= VERIFIED_RECOVERY_MIN:
                return True
    return False


def facts(payload: dict) -> str:
    lines = [f"Title: {payload['title']}", f"Primary service: {payload['primaryService']}",
             f"Opened: {payload['openedAt']}", f"Resolved: {payload['resolvedAt']}"]
    for a in payload.get("alerts", []):
        lines.append(f"Alert: {a.get('alertname')} on {a.get('service')} from {a.get('startsAt')} to {a.get('endsAt')}")
    for h in payload.get("hypotheses", []):
        lines.append(f"Hypothesis: {h.get('title')} ({h.get('category')}, confidence {h.get('confidence')}): {h.get('reasoning')}")
    for s in payload.get("steps", []):
        lines.append(f"Analysis step {s.get('step')} {s.get('status')}: {s.get('summary')}")
    for a in payload.get("actions", []):
        lines.append(f"Action: {a.get('action')} {a.get('targetService')} {a.get('parameter') or ''} -> "
                     f"{a.get('status')} (by {a.get('decidedBy')} at {a.get('decidedAt')})")
    return redact("\n".join(lines))


def template(payload: dict) -> str:
    opened, resolved = parse_ts(payload["openedAt"]), parse_ts(payload["resolvedAt"])
    minutes = max(1, round((resolved - opened).total_seconds() / 60))
    hyps = payload.get("hypotheses", [])
    top = hyps[0] if hyps else None
    executed = [a for a in payload.get("actions", []) if a.get("status") == "EXECUTED"]
    timeline = [f"- {a.get('startsAt')}: {a.get('alertname')} fired on {a.get('service')}" for a in payload.get("alerts", [])]
    timeline += [f"- {a.get('decidedAt')}: {a.get('action')} {a.get('targetService')} {a.get('parameter') or ''} "
                 f"approved by {a.get('decidedBy')}" for a in executed]
    timeline.append(f"- {payload['resolvedAt']}: all alerts resolved")
    resolution = "; ".join(f"{a['action']} {a['targetService']} {a.get('parameter') or ''}".strip() for a in executed) \
        or "Recovered without a Rootwise action."
    follow = FOLLOW_UPS.get(top.get("category") if top else "", "Review alert thresholds and runbooks for this failure mode.")
    return "\n".join([
        f"# Postmortem: {payload['title']}",
        "",
        "## Summary",
        f"{payload['primaryService']} was degraded for about {minutes} minutes.",
        "",
        "## Impact",
        f"Alerts: {', '.join(sorted({a.get('alertname', '') for a in payload.get('alerts', [])}))}.",
        "",
        "## Timeline",
        *timeline,
        "",
        "## Root cause",
        f"{top['title']} ({top['category']}). {top.get('reasoning', '')}" if top else "Not determined.",
        "",
        "## Resolution",
        resolution,
        "",
        "## Follow-ups",
        f"- {follow}",
    ])


class DraftPostmortem:
    def __init__(self, *, llm: LLMPort | None, embedder: EmbeddingPort | None, knowledge: KnowledgePort | None,
                 checkpoints: CheckpointPort, publisher: EventPublisher, use_llm: bool = True):
        self.llm = llm
        self.embedder = embedder
        self.knowledge = knowledge
        self.checkpoints = checkpoints
        self.publisher = publisher
        self.use_llm = use_llm

    def run(self, incident_id: str, payload: dict) -> str | None:
        state = self.checkpoints.load(incident_id) or {}
        if state.get("postmortem_done"):
            return None
        markdown, mode = None, "template"
        if self.use_llm and self.llm is not None:
            try:
                completion = self.llm.complete_text(SYSTEM_PROMPT, facts(payload))
                text = completion.text.strip()
                if text.count("## ") >= 4:
                    markdown, mode = f"# Postmortem: {payload['title']}\n\n{text}" if not text.startswith("#") else text, "llm"
            except Exception as e:  # noqa: BLE001
                log.warning("LLM postmortem failed, using template: %s", e)
        if markdown is None:
            markdown = template(payload)
        markdown = redact(markdown)

        self.publisher.publish("PostmortemDrafted", incident_id, {"markdown": markdown, "mode": mode},
                               event_id(incident_id, "postmortem"))
        if not verified_fix(payload):
            log.info("postmortem for %s not indexed: no executed action followed by recovery", incident_id)
        elif self.knowledge is not None and self.embedder is not None:
            try:
                vector = self.embedder.embed([markdown], "document")[0]
                self.knowledge.add("postmortem", payload["title"], markdown, vector)
            except Exception as e:  # noqa: BLE001 - knowledge feedback is best effort
                log.warning("could not index postmortem for %s: %s", incident_id, e)
        state["postmortem_done"] = True
        self.checkpoints.save(incident_id, state)
        return markdown
