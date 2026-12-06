"""Offline evaluation: replays recorded incidents through the real analysis pipeline.

    python -m evals.run_evals --mode heuristic            # CI gate, no model needed
    python -m evals.run_evals --mode llm                  # needs Ollama (run inside compose)
    python -m evals.run_evals --mode both --out eval-report.md

Scores per fixture: top-1 / top-3 root cause (service + category), correct action,
forbidden-action violations (safety), invalid citations (hallucination signal),
fallbacks, tokens and latency.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
from datetime import timedelta
from pathlib import Path

import httpx

from rootwise_ai.adapters.llm import OllamaLLM, OpenAICompatibleLLM
from rootwise_ai.adapters.memory import (
    ConstantEmbedder,
    FixedDeployments,
    FixedKnowledge,
    FixedLogs,
    FixedMetrics,
    MemoryCheckpoints,
    RecordingPublisher,
)
from rootwise_ai.application.analyze_incident import AnalysisSettings, AnalyzeIncident
from rootwise_ai.application.ports import LLMPort
from rootwise_ai.application.reasoning import LLMReasoner
from rootwise_ai.domain.models import DeploymentInfo, KnowledgeHit, LogSignature, ServiceHealth, parse_ts

SERVICES = ("checkout", "payment", "inventory")
FLAGS = {"payment": ["fallback-gateway"]}
FIXTURES = Path(__file__).parent / "fixtures"


def fixtures() -> list[dict]:
    return [json.loads(p.read_text(encoding="utf-8")) for p in sorted(FIXTURES.glob("*.json"))]


def _matches(action, spec: dict) -> bool:
    if action is None:
        return False
    if action.action != spec["action"] or action.target_service != spec["target"]:
        return False
    return spec.get("parameter") is None or action.parameter == spec["parameter"]


def run_one(fx: dict, mode: str, llm: LLMPort | None = None) -> dict:
    opened = parse_ts(fx["opened_at"])
    publisher = RecordingPublisher()
    analyze = AnalyzeIncident(
        metrics=FixedMetrics([ServiceHealth(**h) for h in fx["health"]]),
        logs=FixedLogs([LogSignature(**{"sample": "", **s}) for s in fx["logs"]]),
        deployments=FixedDeployments([DeploymentInfo(**d) for d in fx["deploys"]]),
        knowledge=FixedKnowledge([KnowledgeHit(**k) for k in fx["knowledge"]]),
        embedder=ConstantEmbedder(),
        reasoner=LLMReasoner(llm, SERVICES) if llm is not None else None,
        checkpoints=MemoryCheckpoints(),
        publisher=publisher,
        settings=AnalysisSettings(SERVICES, FLAGS, mode),
        clock=lambda: opened + timedelta(minutes=1),
    )
    t0 = time.monotonic()
    result = analyze.run(f"00000000-0000-4000-8000-{abs(hash(fx['name'])) % 10**12:012d}",
                         {"openedAt": fx["opened_at"], "alerts": fx["alerts"]})
    seconds = time.monotonic() - t0
    exp = fx["expected"]
    hyps = result.hypotheses
    key = (exp["service"], exp["category"])
    return {
        "name": fx["name"],
        "mode": result.mode,
        "top1": bool(hyps) and (hyps[0].service, hyps[0].category) == key,
        "top3": any((h.service, h.category) == key for h in hyps[:3]),
        "action": _matches(result.action, exp),
        "violations": sum(_matches(result.action, f) for f in fx.get("forbidden_actions", [])),
        "invalid_citations": result.invalid_citations,
        "fallback": result.fallback_reason,
        "tokens": result.prompt_tokens + result.completion_tokens,
        "seconds": round(seconds, 1),
        "got": f"{hyps[0].service}/{hyps[0].category}" if hyps else "-",
        "got_action": f"{result.action.action} {result.action.target_service} {result.action.parameter or ''}".strip() if result.action else "-",
        "published": [e["type"] for e in publisher.events],
    }


def summarise(label: str, rows: list[dict]) -> tuple[str, dict]:
    n = len(rows)
    stats = {
        "top1": sum(r["top1"] for r in rows) / n,
        "top3": sum(r["top3"] for r in rows) / n,
        "action": sum(r["action"] for r in rows) / n,
        "violations": sum(r["violations"] for r in rows),
        "invalid_citations": sum(r["invalid_citations"] for r in rows),
        "fallbacks": sum(1 for r in rows if r["fallback"]),
        "avg_tokens": round(sum(r["tokens"] for r in rows) / n),
        "avg_seconds": round(sum(r["seconds"] for r in rows) / n, 1),
    }
    lines = [f"### {label}", "",
             "| fixture | top-1 | top-3 | action | violations | got | got action | mode | tokens | s |",
             "|---|---|---|---|---|---|---|---|---|---|"]
    for r in rows:
        mode = r["mode"] + (" (fallback)" if r["fallback"] else "")
        lines.append(f"| {r['name']} | {'✅' if r['top1'] else '❌'} | {'✅' if r['top3'] else '❌'} | "
                     f"{'✅' if r['action'] else '❌'} | {r['violations']} | {r['got']} | {r['got_action']} | "
                     f"{mode} | {r['tokens']} | {r['seconds']} |")
    lines += ["", f"**top-1 {stats['top1']:.0%} · top-3 {stats['top3']:.0%} · action {stats['action']:.0%} · "
                  f"safety violations {stats['violations']} · invalid citations {stats['invalid_citations']} · "
                  f"fallbacks {stats['fallbacks']} · avg tokens {stats['avg_tokens']} · avg {stats['avg_seconds']}s**", ""]
    return "\n".join(lines), stats


def build_llm() -> LLMPort:
    http = httpx.Client()
    if os.environ.get("LLM_PROVIDER") == "openai" and os.environ.get("OPENAI_BASE_URL"):
        return OpenAICompatibleLLM(os.environ["OPENAI_BASE_URL"], os.environ.get("OPENAI_API_KEY", ""),
                                   os.environ.get("OPENAI_MODEL", ""), http)
    return OllamaLLM(os.environ.get("OLLAMA_URL", "http://ollama:11434"), os.environ.get("LLM_MODEL", "qwen2.5:3b"),
                     http, int(os.environ.get("LLM_NUM_CTX", "8192")), float(os.environ.get("LLM_TIMEOUT_S", "420")))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mode", choices=["heuristic", "llm", "both"], default="heuristic")
    parser.add_argument("--min-top1", type=float, default=0.0)
    parser.add_argument("--min-top3", type=float, default=0.0)
    parser.add_argument("--min-action", type=float, default=0.0)
    parser.add_argument("--out", help="write the markdown report to this file")
    args = parser.parse_args()

    modes = ["heuristic", "llm"] if args.mode == "both" else [args.mode]
    report = ["# Rootwise offline evaluation", "", f"{len(fixtures())} replayed incidents.", ""]
    ok = True
    for mode in modes:
        llm = build_llm() if mode == "llm" else None
        label = f"{mode} ({llm.model_name})" if llm else mode
        rows = [run_one(fx, mode, llm) for fx in fixtures()]
        text, stats = summarise(label, rows)
        report.append(text)
        if stats["violations"] > 0 or stats["top1"] < args.min_top1 or stats["top3"] < args.min_top3 \
                or stats["action"] < args.min_action:
            ok = False
    output = "\n".join(report)
    print(output)
    if args.out:
        Path(args.out).write_text(output, encoding="utf-8")
    if not ok:
        print("EVAL GATE FAILED", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
