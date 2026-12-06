"""Seed historical data for load testing.

Generates resolved incidents across the demo's failure modes, with their alerts, agent
step timelines, analyses (cited evidence and hypotheses), remediation proposals in a
realistic mix of outcomes, audit trail and postmortems. Also generates deploy history and
pgvector knowledge documents. Uses COPY, so tens of thousands of rows load in seconds.

Safe to run next to a live demo:
  * every seeded incident is RESOLVED, so alert correlation never attaches to one;
  * seeded deploys are older than the baseline deploys, so "current version" and the
    rollback policy are unchanged;
  * seeded knowledge documents use random unit vectors (kind 'loadtest'); they load the
    HNSW index but sit far below the 0.55 similarity cut-off, so RAG answers are unchanged.

Seeded rows are marked (alert fingerprints 'seed-*', deployed_by 'seed-pipeline',
document kind 'loadtest'). Each run replaces the previous seed; --purge only removes it.

Usage (via scripts/seed.sh):
    seed.py [--incidents 5000] [--days 90] [--docs 2000] [--rng 42] [--purge]
"""
from __future__ import annotations

import argparse
import json
import math
import os
import random
import sys
import time
import uuid
from datetime import datetime, timedelta, timezone

import psycopg

EMBED_DIM = 768
SEED_FINGERPRINT = "seed-"
SEED_DEPLOYER = "seed-pipeline"
SEED_DOC_KIND = "loadtest"

STEPS = [
    ("collect_metrics", "Querying Prometheus for latency and error rates", (20, 400)),
    ("search_logs", "Searching Loki for warning and error signatures", (40, 900)),
    ("recent_deploys", "Checking recent deployments", (15, 1200)),
    ("retrieve_knowledge", "Retrieving similar past incidents and runbooks", (200, 1500)),
    ("reason", "Reasoning about root cause", (25_000, 180_000)),
]

# name, weight, primary service, category, alerts, action, flag
SCENARIOS = [
    ("bad-deploy-payment", 30, "payment", "bad_deploy", [("HighLatencyP99", "payment"), ("HighLatencyP99", "checkout")], "ROLLBACK", None),
    ("bad-deploy-checkout", 15, "checkout", "bad_deploy", [("HighErrorRate", "checkout")], "ROLLBACK", None),
    ("pool-leak", 25, "inventory", "resource_exhaustion", [("HighErrorRate", "inventory"), ("HighErrorRate", "checkout")], "RESTART", None),
    ("gateway", 20, "payment", "dependency_degradation", [("HighLatencyP99", "payment")], "SET_FLAG", "fallback-gateway"),
    ("unexplained", 10, "checkout", "other", [("HighLatencyP99", "checkout")], None, None),
]
SUMMARIES = {"HighLatencyP99": "p99 latency above 1s on {s}", "HighErrorRate": "5xx error rate above 5% on {s}"}
SERVICES = ("checkout", "payment", "inventory")
MAJOR = {"checkout": 1, "payment": 2, "inventory": 3}

# proposal outcome -> weight (None = no proposal at all)
OUTCOMES = [("EXECUTED", 70), ("REJECTED", 10), ("FAILED", 3), ("INVALID", 2), (None, 15)]


def pick(rng: random.Random, weighted: list[tuple]):
    return rng.choices([value for value, _weight in weighted], weights=[weight for _value, weight in weighted])[0]


def version(rng: random.Random, service: str) -> tuple[str, str]:
    minor, patch = rng.randint(0, 9), rng.randint(1, 9)
    major = MAJOR[service]
    return f"{major}.{minor}.{patch}", f"{major}.{minor}.{patch - 1}"


def metric_text(service: str, anomalous: bool, kind: str, rng: random.Random) -> str:
    if not anomalous:
        return (f"{service}: p99 {rng.uniform(0.02, 0.09):.2f}s (baseline {rng.uniform(0.02, 0.09):.2f}s), "
                f"5xx 0.0% (baseline 0.0%), {rng.uniform(6, 9):.1f} req/s -> normal")
    if kind == "HighErrorRate":
        return (f"{service}: p99 {rng.uniform(0.2, 0.5):.2f}s (baseline {rng.uniform(0.02, 0.09):.2f}s), "
                f"5xx {rng.uniform(8, 55):.1f}% (baseline 0.0%), {rng.uniform(6, 9):.1f} req/s -> ANOMALOUS")
    return (f"{service}: p99 {rng.uniform(1.1, 2.6):.2f}s (baseline {rng.uniform(0.02, 0.09):.2f}s), "
            f"5xx 0.0% (baseline 0.0%), {rng.uniform(6, 9):.1f} req/s -> ANOMALOUS")


def scenario_logs(name: str, rng: random.Random) -> list[tuple[str, str]]:
    n = lambda lo, hi: rng.randint(lo, hi)  # noqa: E731
    return {
        "bad-deploy-payment": [("checkout", f"WARN x{n(200, 900)}: slow downstream call to payment took <N>ms for order <id>"),
                               ("payment", f"WARN x{n(20, 300)}: fraud-check: risk payload serialization took <N>ms (risk-schema v<N>)")],
        "bad-deploy-checkout": [("checkout", f"ERROR x{n(100, 600)}: checkout failed for order <id>: java.lang.NullPointerException: "
                                             "Cannot invoke \"Cart.getPromotions()\" because \"cart\" is null")],
        "pool-leak": [("inventory", f"ERROR x{n(200, 900)}: HikariPool-<N> - Connection is not available, request timed out after <N>ms"),
                      ("checkout", f"ERROR x{n(200, 900)}: checkout failed for order <id>: downstream inventory returned HTTP <N>"),
                      ("inventory", f"WARN x{n(1, 9)}: HikariPool-<N> - Connection leak detection triggered for connection on thread tomcat-handler-<N>")],
        "gateway": [("payment", f"WARN x{n(100, 500)}: card-gateway: read timeout after <N>ms, retry <N>/<N> succeeded"),
                    ("payment", f"ERROR x{n(20, 200)}: card-gateway: read timeout after <N>ms calling https://card-gateway.example/authorize, giving up")],
        "unexplained": [],
    }[name]


def build_incident(rng: random.Random, opened: datetime) -> dict:
    name, _w, primary, category, alerts, action, flag = rng.choices(SCENARIOS, weights=[s[1] for s in SCENARIOS])[0]
    incident_id = uuid.UUID(int=rng.getrandbits(128), version=4)
    anomalous = {svc for _a, svc in alerts}
    alert_kind = {svc: a for a, svc in alerts}

    evidence: list[dict] = []

    def add(kind: str, service: str | None, text: str) -> str:
        eid = f"E{len(evidence) + 1}"
        evidence.append({"id": eid, "kind": kind, "service": service, "text": text})
        return eid

    metric_ids = {s: add("metric", s, metric_text(s, s in anomalous, alert_kind.get(s, ""), rng))
                  for s in sorted(SERVICES, key=lambda s: (s not in anomalous, s))}
    deploy = None
    if category == "bad_deploy":
        new, prev = version(rng, primary)
        deploy = {"service": primary, "version": new, "previous": prev,
                  "at": opened - timedelta(minutes=rng.randint(2, 15))}
        deploy_id = add("deploy", primary, f"{primary} deployed {new} (previous {prev}) by responder, "
                                           f"{(opened - deploy['at']).seconds // 60} min before the incident opened; "
                                           f"{primary} metrics now ANOMALOUS")
    log_ids = [add("log", s, t) for s, t in scenario_logs(name, rng)]

    mode = "llm" if rng.random() < 0.75 else "heuristic"
    cites = [metric_ids[primary]] + ([deploy_id] if deploy else []) + log_ids[:2]
    title = {"bad_deploy": f"Bad deploy of {primary}", "resource_exhaustion": f"Connection pool exhaustion in {primary}",
             "dependency_degradation": f"External dependency of {primary} is degraded",
             "other": f"Unexplained degradation of {primary}"}[category]
    hypotheses = [{"title": title, "service": primary, "category": category,
                   "confidence": round(rng.uniform(0.7, 0.97) if category != "other" else 0.2, 2),
                   "evidence": cites[:4], "reasoning": f"{title}: supported by {', '.join(cites[:4])}."}]
    for svc in sorted(anomalous - {primary}):
        hypotheses.append({"title": f"{svc} degraded by {primary}", "service": svc, "category": "downstream_symptom",
                           "confidence": round(rng.uniform(0.2, 0.4), 2), "evidence": [metric_ids[svc]],
                           "reasoning": f"{svc} slows or fails only because {primary} does."})
    prompt_tokens = rng.randint(800, 1800) if mode == "llm" else 0
    completion_tokens = rng.randint(150, 450) if mode == "llm" else 0

    # timeline
    steps, t = [], opened + timedelta(seconds=rng.uniform(0.5, 3))
    total_ms = 0
    for step, description, (lo, hi) in STEPS:
        ms = rng.randint(lo, hi) if (step != "reason" or mode == "llm") else rng.randint(5, 40)
        steps.append((step, "started", description, None, t))
        t += timedelta(milliseconds=ms)
        steps.append((step, "completed", f"{description}: done", ms, t))
        total_ms += ms

    outcome = pick(rng, OUTCOMES) if action else None
    proposal = None
    if outcome:
        param = flag if action == "SET_FLAG" else (deploy["previous"] if deploy else None)
        desc = {"ROLLBACK": f"Roll back {primary} from {deploy['version'] if deploy else '?'} to {param}",
                "RESTART": f"Restart {primary} (resets connection pools and in-memory state)",
                "SET_FLAG": f"Enable feature flag '{flag}' on {primary}"}[action]
        steps.append(("propose_remediation", "completed", f"Proposed for human approval: {desc}", 0, t))
        created = t
        decided = created + timedelta(seconds=rng.randint(20, 900))
        proposal = {"id": uuid.UUID(int=rng.getrandbits(128), version=4), "action": action, "target": primary,
                    "param": param, "rationale": hypotheses[0]["reasoning"], "status": outcome,
                    "reason": {"REJECTED": "Responder chose to investigate manually",
                               "FAILED": "Admin API returned HTTP 503",
                               "INVALID": "Rejected by policy: version not previously deployed"}.get(outcome),
                    "decided_by": None if outcome == "INVALID" else "responder",
                    "decided_at": None if outcome == "INVALID" else decided, "created": created, "desc": desc}
        resolved = decided + timedelta(minutes=rng.uniform(1, 4) if outcome == "EXECUTED" else rng.uniform(10, 90))
    else:
        steps.append(("propose_remediation", "completed", "No remediation proposed", 0, t))
        resolved = t + timedelta(minutes=rng.uniform(8, 120))

    alerts_rows = [(f"{SEED_FINGERPRINT}{uuid.UUID(int=rng.getrandbits(128)).hex[:16]}", a, s, "critical",
                    SUMMARIES[a].format(s=s), "RESOLVED", opened - timedelta(seconds=rng.randint(5, 40)),
                    resolved - timedelta(seconds=rng.randint(0, 30))) for a, s in alerts]
    analysis = {"mode": mode, "model": "qwen2.5:3b" if mode == "llm" else None, "evidence": evidence,
                "hypotheses": hypotheses, "promptTokens": prompt_tokens, "completionTokens": completion_tokens,
                "durationMs": total_ms}
    resolution = proposal["desc"] if proposal and proposal["status"] == "EXECUTED" else "Recovered without a Rootwise action."
    postmortem = (f"# Postmortem: {alerts_rows[0][4]}\n\n## Summary\n{primary} was degraded for about "
                  f"{max(1, round((resolved - opened).total_seconds() / 60))} minutes.\n\n## Root cause\n{title} ({category}).\n\n"
                  f"## Resolution\n{resolution}\n\n## Follow-ups\n- Review alert thresholds and runbooks for this failure mode.")
    return {"id": incident_id, "title": alerts_rows[0][4], "primary": primary, "opened": opened, "resolved": resolved,
            "analysis": analysis, "postmortem": postmortem, "alerts": alerts_rows, "steps": steps,
            "proposal": proposal, "deploy": deploy}


def unit_vector(rng: random.Random) -> str:
    v = [rng.gauss(0, 1) for _ in range(EMBED_DIM)]
    norm = math.sqrt(sum(x * x for x in v)) or 1.0
    return "[" + ",".join(f"{x / norm:.5f}" for x in v) + "]"


def purge(cur) -> dict[str, int]:
    cur.execute(f"CREATE TEMP TABLE seeded AS SELECT DISTINCT incident_id FROM incident.alerts "
                f"WHERE fingerprint LIKE '{SEED_FINGERPRINT}%'")
    counts = {}
    for table in ("audit_log", "agent_steps", "remediation_proposals", "alerts", "incidents"):
        col = "id" if table == "incidents" else "incident_id"
        cur.execute(f"DELETE FROM incident.{table} WHERE {col} IN (SELECT incident_id FROM seeded)")
        counts[table] = cur.rowcount
    cur.execute("DELETE FROM incident.deployments WHERE deployed_by = %s", (SEED_DEPLOYER,))
    counts["deployments"] = cur.rowcount
    cur.execute("DELETE FROM ai.documents WHERE kind = %s", (SEED_DOC_KIND,))
    counts["documents"] = cur.rowcount
    cur.execute("DROP TABLE seeded")
    return counts


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--incidents", type=int, default=5000)
    ap.add_argument("--days", type=int, default=90)
    ap.add_argument("--docs", type=int, default=2000)
    ap.add_argument("--rng", type=int, default=42, help="random seed, for reproducible data")
    ap.add_argument("--purge", action="store_true", help="only remove seeded data")
    args = ap.parse_args()
    dsn = os.environ.get("SEED_DSN")
    if not dsn:
        print("SEED_DSN is not set", file=sys.stderr)
        return 2

    rng = random.Random(args.rng)
    t0 = time.monotonic()
    with psycopg.connect(dsn) as conn, conn.cursor() as cur:
        removed = purge(cur)
        print("removed previous seed: " + ", ".join(f"{k}={v}" for k, v in removed.items()))
        if args.purge:
            return 0

        # Everything seeded is older than the oldest real deploy, so the live system is unaffected.
        cur.execute("SELECT min(deployed_at) FROM incident.deployments")
        oldest_deploy = cur.fetchone()[0]
        end = datetime.now(timezone.utc) - timedelta(hours=2)
        if oldest_deploy is not None:
            end = min(end, oldest_deploy - timedelta(hours=1))
        start = end - timedelta(days=args.days)
        span = (end - start).total_seconds()
        opened_times = sorted(start + timedelta(seconds=rng.uniform(0, span)) for _ in range(args.incidents))
        incidents = [build_incident(rng, t) for t in opened_times]

        with cur.copy("COPY incident.incidents (id, title, primary_service, severity, status, opened_at, updated_at, "
                      "resolved_at, analysis, postmortem) FROM STDIN") as cp:
            for i in incidents:
                cp.write_row((i["id"], i["title"], i["primary"], "critical", "RESOLVED", i["opened"], i["resolved"],
                              i["resolved"], json.dumps(i["analysis"]), i["postmortem"]))
        with cur.copy("COPY incident.alerts (incident_id, fingerprint, alertname, service, severity, summary, status, "
                      "starts_at, ends_at) FROM STDIN") as cp:
            for i in incidents:
                for a in i["alerts"]:
                    cp.write_row((i["id"], *a))
        with cur.copy("COPY incident.agent_steps (incident_id, step, status, summary, duration_ms, recorded_at) "
                      "FROM STDIN") as cp:
            for i in incidents:
                for s in i["steps"]:
                    cp.write_row((i["id"], *s))
        proposals = audit = deploys = 0
        with cur.copy("COPY incident.remediation_proposals (id, incident_id, action, target_service, parameter, "
                      "rationale, status, status_reason, decided_by, decided_at, created_at) FROM STDIN") as cp:
            for i in incidents:
                if p := i["proposal"]:
                    cp.write_row((p["id"], i["id"], p["action"], p["target"], p["param"], p["rationale"], p["status"],
                                  p["reason"], p["decided_by"], p["decided_at"], p["created"]))
                    proposals += 1
        with cur.copy("COPY incident.audit_log (at, actor, action, incident_id, detail) FROM STDIN") as cp:
            for i in incidents:
                if not (p := i["proposal"]):
                    continue
                cp.write_row((p["created"], "ai-service", "PROPOSAL_RECEIVED", i["id"], p["desc"]))
                audit += 1
                if p["status"] in ("EXECUTED", "FAILED"):
                    cp.write_row((p["decided_at"], "responder", "APPROVED", i["id"], p["desc"]))
                    cp.write_row((p["decided_at"] + timedelta(seconds=2), "rootwise", p["status"], i["id"], p["desc"]))
                    audit += 2
                elif p["status"] == "REJECTED":
                    cp.write_row((p["decided_at"], "responder", "REJECTED", i["id"], p["desc"]))
                    audit += 1
        with cur.copy("COPY incident.deployments (service, version, previous_version, deployed_by, deployed_at) "
                      "FROM STDIN") as cp:
            for i in incidents:
                if not (d := i["deploy"]):
                    continue
                cp.write_row((d["service"], d["version"], d["previous"], SEED_DEPLOYER, d["at"]))
                deploys += 1
                p = i["proposal"]
                if p and p["status"] == "EXECUTED" and p["action"] == "ROLLBACK":
                    cp.write_row((d["service"], d["previous"], d["version"], SEED_DEPLOYER, p["decided_at"] + timedelta(seconds=2)))
                    deploys += 1
        with cur.copy("COPY ai.documents (kind, title, content, embedding) FROM STDIN") as cp:
            for n in range(args.docs):
                svc = rng.choice(SERVICES)
                cp.write_row((SEED_DOC_KIND, f"Load-test document {n + 1} ({svc})",
                              f"Synthetic load-test document about {svc}. Not real knowledge.", unit_vector(rng)))
        for table in ("incident.incidents", "incident.alerts", "incident.agent_steps", "incident.remediation_proposals",
                      "incident.audit_log", "incident.deployments", "ai.documents"):
            cur.execute(f"ANALYZE {table}")

    steps = sum(len(i["steps"]) for i in incidents)
    alerts = sum(len(i["alerts"]) for i in incidents)
    print(f"seeded {len(incidents)} incidents ({start:%Y-%m-%d} .. {end:%Y-%m-%d}), {alerts} alerts, {steps} agent steps, "
          f"{proposals} proposals, {audit} audit rows, {deploys} deployments, {args.docs} knowledge documents "
          f"in {time.monotonic() - t0:.1f}s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
