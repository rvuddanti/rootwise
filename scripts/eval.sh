#!/usr/bin/env bash
# Offline evaluation of LLM vs rule-based reasoning on replayed incidents.
# Needs the stack running (uses the ollama container). Writes docs/eval-report.md.
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose run --rm --no-deps -v "$PWD/docs:/out" -u "$(id -u)" ai-service \
  python -m evals.run_evals --mode both --out /out/eval-report.md
