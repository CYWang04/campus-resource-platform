#!/usr/bin/env bash
# Capture the exact linux/amd64 images under test before Compose removes containers.
set -euo pipefail
for service in m1 m2 m3 web mysql mailpit; do
  container=$(docker compose --env-file .env -f infra/compose.yml ps -q "$service")
  id=$(docker inspect --type container --format '{{.Image}}' "$container")
  [[ "$id" =~ ^sha256:[a-f0-9]{64}$ ]]
  docker tag "$id" "campus-resource-$service:latest"
done
