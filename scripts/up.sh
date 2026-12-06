#!/usr/bin/env bash
# Builds images and starts the full stack. First run downloads the LLM (~2.3 GB).
# Usage: scripts/up.sh [--with-grafana]
set -euo pipefail
cd "$(dirname "$0")/.."

profile=()
[[ "${1:-}" == "--with-grafana" ]] && profile=(--profile observability)

scripts/build.sh
docker compose "${profile[@]}" up -d --no-build

echo "waiting for incident-service..."
for _ in $(seq 1 90); do
  if curl -fsS http://127.0.0.1:8081/actuator/health > /dev/null 2>&1; then break; fi
  sleep 2
done
curl -fsS http://127.0.0.1:8081/actuator/health > /dev/null && echo "incident-service is up"

echo "LLM download status (runs once, in the background):"
docker compose logs --tail 3 ollama-pull || true

cat <<EOF

Rootwise is running.
  UI           http://localhost:8080   (responder / responder, viewer / viewer)
  API          http://localhost:8081
  Prometheus   http://localhost:9090
  Mailpit      http://localhost:8025   (email notifications land here)
  RabbitMQ     http://localhost:15672  (rootwise / rootwise; queues notify.*)
  Grafana      http://localhost:3000   (only with --with-grafana)

Next:  scripts/chaos.sh bad-deploy      # inject a fault and watch the UI
       scripts/e2e.sh                   # automated end-to-end check
EOF
