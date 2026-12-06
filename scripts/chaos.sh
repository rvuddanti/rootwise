#!/usr/bin/env bash
# Fault injection for the demo system. See services/loadgen/chaos.py for scenarios:
#   bad-deploy | bad-deploy-checkout | pool-leak | gateway-latency | inject-log | reset | status
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose exec -T loadgen python /app/chaos.py "${1:-help}"
