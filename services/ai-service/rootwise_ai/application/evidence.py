"""Turns raw observations into numbered evidence items and a closed list of candidate actions.

Numbering evidence (E1, E2, ...) lets the model cite facts and lets us verify every
citation. Building candidate actions deterministically means the model can only pick
from safe, well-formed options; it can never invent an action.
"""
from __future__ import annotations

from datetime import datetime

from rootwise_ai.application.redaction import redact
from rootwise_ai.domain.models import (
    CandidateAction,
    DeploymentInfo,
    Evidence,
    KnowledgeHit,
    LogSignature,
    ServiceHealth,
    parse_ts,
)

MAX_LOG_EVIDENCE = 12
MAX_LOGS_PER_SERVICE = 4


def _secs(value: float | None) -> str:
    return "n/a" if value is None else f"{value:.2f}s"


def _pct(value: float | None) -> str:
    return "n/a" if value is None else f"{value * 100:.1f}%"


def describe_health(h: ServiceHealth) -> str:
    rps = "n/a" if h.rps is None else f"{h.rps:.1f} req/s"
    state = "ANOMALOUS" if h.anomalous else "normal"
    return (f"{h.service}: p99 {_secs(h.p99_s)} (baseline {_secs(h.p99_baseline_s)}), "
            f"5xx {_pct(h.error_rate)} (baseline {_pct(h.error_rate_baseline)}), {rps} -> {state}")


def _relative(deployed_at: str, opened_at: datetime) -> str:
    delta = (opened_at - parse_ts(deployed_at)).total_seconds() / 60
    if delta >= 0:
        return f"{delta:.0f} min before the incident opened"
    return f"{-delta:.0f} min after the incident opened"


def net_deploys(deploys: list[DeploymentInfo]) -> tuple[list[DeploymentInfo], int]:
    """Collapses deploy history to its net effect per service.

    Only the latest deploy of each service is kept, and only if the service does not
    end where it started: a release that was later rolled back (A -> B -> A) is not a
    candidate cause of anything happening now. Returns (kept, omitted_count).
    """
    by_service: dict[str, list[DeploymentInfo]] = {}
    for d in sorted(deploys, key=lambda d: d.deployed_at):
        by_service.setdefault(d.service, []).append(d)
    kept: list[DeploymentInfo] = []
    for history in by_service.values():
        first, last = history[0], history[-1]
        if first.previous_version is not None and last.version == first.previous_version:
            continue  # net no change
        kept.append(last)
    kept.sort(key=lambda d: d.deployed_at)
    return kept, len(deploys) - len(kept)


def active_signatures(signatures: list[LogSignature], opened_at: datetime,
                      grace_s: float = 120) -> tuple[list[LogSignature], int]:
    """Keeps log signatures still occurring around the incident. Errors that stopped well
    before it opened belong to an earlier, already-fixed problem. Returns (kept, omitted_count)."""
    kept = [s for s in signatures
            if s.last_seen is None or (opened_at - parse_ts(s.last_seen)).total_seconds() <= grace_s]
    return kept, len(signatures) - len(kept)


def top_signatures(signatures: list[LogSignature]) -> list[LogSignature]:
    per_service: dict[str, int] = {}
    selected: list[LogSignature] = []
    for sig in sorted(signatures, key=lambda s: (-s.count, s.service)):
        if per_service.get(sig.service, 0) >= MAX_LOGS_PER_SERVICE:
            continue
        per_service[sig.service] = per_service.get(sig.service, 0) + 1
        selected.append(sig)
        if len(selected) >= MAX_LOG_EVIDENCE:
            break
    return selected


def build_evidence(
    health: list[ServiceHealth],
    signatures: list[LogSignature],
    deploys: list[DeploymentInfo],
    knowledge: list[KnowledgeHit],
    opened_at: datetime,
) -> list[Evidence]:
    items: list[Evidence] = []

    def add(kind: str, service: str | None, text: str) -> None:
        items.append(Evidence(f"E{len(items) + 1}", kind, service, text))

    for h in sorted(health, key=lambda h: (not h.anomalous, h.service)):
        add("metric", h.service, describe_health(h))
    state = {h.service: ("ANOMALOUS" if h.anomalous else "normal") for h in health}
    for d in sorted(deploys, key=lambda d: d.deployed_at):
        now_state = f"; {d.service} metrics now {state[d.service]}" if d.service in state else ""
        add("deploy", d.service,
            f"{d.service} deployed {d.version} (previous {d.previous_version or 'unknown'}) "
            f"by {d.deployed_by}, {_relative(d.deployed_at, opened_at)}{now_state}")
    for s in top_signatures(signatures):
        add("log", s.service, f"{s.level} x{s.count}: {redact(s.signature)[:240]}")
    for k in knowledge:
        add("knowledge", None, f"Past {k.kind} '{k.title}' (similarity {k.similarity:.2f}): {redact(k.content)[:400]}")
    return items


def build_candidates(
    health: list[ServiceHealth],
    deploys: list[DeploymentInfo],
    flags: dict[str, list[str]],
    services: tuple[str, ...],
) -> list[CandidateAction]:
    candidates: list[CandidateAction] = []

    def add(action: str, target: str, parameter: str | None, description: str) -> None:
        candidates.append(CandidateAction(f"A{len(candidates) + 1}", action, target, parameter, description))

    latest: dict[str, DeploymentInfo] = {}
    for d in sorted(deploys, key=lambda d: d.deployed_at):
        latest[d.service] = d
    for service, d in sorted(latest.items()):
        if service in services and d.previous_version and d.previous_version != d.version:
            add("ROLLBACK", service, d.previous_version, f"Roll back {service} from {d.version} to {d.previous_version}")
    for h in health:
        if h.anomalous and h.service in services:
            add("RESTART", h.service, None, f"Restart {h.service} (resets connection pools and in-memory state)")
    for service, names in sorted(flags.items()):
        for name in names:
            add("SET_FLAG", service, name, f"Enable feature flag '{name}' on {service}")
    return candidates
