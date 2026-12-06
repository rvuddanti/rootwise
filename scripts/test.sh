#!/usr/bin/env bash
# Runs every test suite inside containers (no host toolchain needed).
# Works with the classic builder and with BuildKit.
# Usage: scripts/test.sh [java|python|ui|all]
set -euo pipefail
cd "$(dirname "$0")/.."
target="${1:-all}"

run() {
  echo "==> $1"
  shift
  "$@"
}

if [[ "$target" == "java" || "$target" == "all" ]]; then
  run "demo-service tests" docker build --target test -f services/demo-service/Dockerfile -t rootwise/demo-service:test .
  run "incident-service tests" docker build --target test -f services/incident-service/Dockerfile -t rootwise/incident-service:test .
fi
if [[ "$target" == "python" || "$target" == "all" ]]; then
  run "ai-service tests + heuristic eval gate" docker build --target test -f services/ai-service/Dockerfile -t rootwise/ai-service:test .
  run "notification-service tests" docker build --target test -f services/notification-service/Dockerfile -t rootwise/notification-service:test .
fi
if [[ "$target" == "ui" || "$target" == "all" ]]; then
  run "web-ui typecheck + build" docker build --target build -t rootwise/web-ui:test web-ui
fi
echo "All requested test suites passed."
