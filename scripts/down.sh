#!/usr/bin/env bash
# Stops the stack. Add --wipe to also delete data volumes (keeps the downloaded model).
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose --profile observability down
if [[ "${1:-}" == "--wipe" ]]; then
  docker volume rm rootwise_pgdata rootwise_redisdata rootwise_rabbitdata rootwise_lokidata rootwise_valkeydata 2>/dev/null || true
  echo "data volumes removed (ollama model cache kept)"
fi
