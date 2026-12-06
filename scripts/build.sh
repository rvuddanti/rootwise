#!/usr/bin/env bash
# Builds all application images with plain `docker build` (works without buildx).
set -euo pipefail
cd "$(dirname "$0")/.."

build() {
  local tag=$1 dockerfile=$2 context=$3
  echo "==> building $tag"
  docker build -q --target runtime -f "$dockerfile" -t "$tag" "$context" > /dev/null
}

build rootwise/demo-service:local     services/demo-service/Dockerfile     .
build rootwise/incident-service:local services/incident-service/Dockerfile .
build rootwise/ai-service:local       services/ai-service/Dockerfile       .
build rootwise/notification-service:local services/notification-service/Dockerfile .
build rootwise/web-ui:local           web-ui/Dockerfile                    web-ui
docker build -q -t rootwise/loadgen:local services/loadgen > /dev/null && echo "==> building rootwise/loadgen:local"
echo "images built"
