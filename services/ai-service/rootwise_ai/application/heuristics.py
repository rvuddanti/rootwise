"""Rule-based root-cause ranking.

Serves three purposes: the "no-AI" fallback when the model is unavailable or returns
nothing usable, the baseline the LLM is compared against in evals, and a sanity
reference when reviewing model output.
"""
from __future__ import annotations

from rootwise_ai.domain.models import CandidateAction, Evidence, Hypothesis, ServiceHealth

POOL_WORDS = ("connection is not available", "connection leak", "too many connections", "outofmemory", "pool exhausted")
DEPENDENCY_WORDS = ("read timeout", "timed out", "connection refused", "unavailable", "gateway")
EXCEPTION_WORDS = ("exception", "nullpointer", "stacktrace", "error")


def rank(health: list[ServiceHealth], evidence: list[Evidence]) -> list[Hypothesis]:
    anomalous = {h.service for h in health if h.anomalous}
    metric_id = {e.service: e.id for e in evidence if e.kind == "metric"}
    deploy_ev = {e.service: e for e in evidence if e.kind == "deploy" and "before the incident" in e.text}

    found: dict[tuple[str, str], dict] = {}

    def put(service: str, category: str, confidence: float, ids: list[str | None], title: str, reasoning: str) -> None:
        clean = [i for i in ids if i]
        key = (service, category)
        current = found.get(key)
        if current is None:
            found[key] = {"confidence": confidence, "ids": clean, "title": title, "reasoning": reasoning}
            return
        current["confidence"] = max(current["confidence"], confidence)
        current["ids"] = list(dict.fromkeys(current["ids"] + clean))

    for service, ev in deploy_ev.items():
        if service in anomalous:
            put(service, "bad_deploy", 0.85, [ev.id, metric_id.get(service)],
                f"Bad deploy of {service}",
                f"{service} became anomalous shortly after a deployment ({ev.text}).")

    for ev in evidence:
        if ev.kind != "log" or not ev.service:
            continue
        text = ev.text.lower()
        service = ev.service
        upstream = sorted(o for o in anomalous if o != service and o in text)
        if any(w in text for w in POOL_WORDS) and service in anomalous:
            put(service, "resource_exhaustion", 0.8, [ev.id, metric_id.get(service)],
                f"Connection pool exhaustion in {service}",
                f"{service} logs show its connection pool is exhausted.")
        elif upstream and service in anomalous:
            put(service, "downstream_symptom", 0.3, [ev.id, metric_id.get(service)],
                f"{service} degraded by {upstream[0]}",
                f"{service} logs point at slow or failing calls to {upstream[0]}, which is itself anomalous.")
        elif any(w in text for w in DEPENDENCY_WORDS) and service in anomalous and service not in deploy_ev:
            put(service, "dependency_degradation", 0.7, [ev.id, metric_id.get(service)],
                f"External dependency of {service} is degraded",
                f"{service} logs show timeouts to an external dependency and there was no recent deploy of {service}.")
        elif service in deploy_ev and service in anomalous and any(w in text for w in EXCEPTION_WORDS):
            put(service, "bad_deploy", 0.9, [ev.id, deploy_ev[service].id],
                f"Bad deploy of {service}",
                f"New errors in {service} appeared right after its deployment.")

    explained = {s for (s, _c) in found}
    for service in sorted(anomalous - explained):
        put(service, "other", 0.2, [metric_id.get(service)], f"Unexplained degradation of {service}",
            f"{service} is anomalous but no log or deploy evidence explains it.")

    hypotheses = [
        Hypothesis(v["title"], s, c, round(v["confidence"], 2), tuple(v["ids"]), v["reasoning"])
        for (s, c), v in found.items() if v["ids"]
    ]
    hypotheses.sort(key=lambda h: -h.confidence)
    return hypotheses[:3]


def choose_action(top: Hypothesis | None, candidates: list[CandidateAction]) -> CandidateAction | None:
    if top is None:
        return None
    wanted = {
        "bad_deploy": "ROLLBACK",
        "resource_exhaustion": "RESTART",
        "dependency_degradation": "SET_FLAG",
    }.get(top.category)
    for c in candidates:
        if c.action == wanted and c.target_service == top.service:
            return c
    return None
