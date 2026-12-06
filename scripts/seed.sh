#!/usr/bin/env bash
# Seed historical data for load testing (see tools/loadtest/seed.py for what and why).
# Usage: scripts/seed.sh [--incidents 5000] [--days 90] [--docs 2000] [--rng 42]
#        scripts/seed.sh --purge          # remove seeded data only
# Needs the stack running (postgres). Safe next to a live demo.
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose run --rm --no-deps -T \
  -v "$PWD/tools/loadtest:/loadtest:ro" \
  -e SEED_DSN="postgresql://rootwise:${POSTGRES_PASSWORD:-rootwise}@postgres:5432/rootwise" \
  ai-service python /loadtest/seed.py "$@"
