#!/usr/bin/env bash
set -euo pipefail

if command -v docker >/dev/null 2>&1; then
  container_engine="docker"
elif command -v podman >/dev/null 2>&1; then
  container_engine="podman"
else
  echo "Docker or Podman is required for integration tests" >&2
  exit 1
fi

container="routeguard-integration-postgres-$$"
cleanup() {
  "$container_engine" rm -f "$container" >/dev/null 2>&1 || true
}
trap cleanup EXIT

"$container_engine" run --rm -d \
  --name "$container" \
  -e POSTGRES_DB=routeguard_test \
  -e POSTGRES_USER=routeguard \
  -e POSTGRES_PASSWORD=routeguard \
  -p 127.0.0.1::5432 \
  postgres:17-alpine >/dev/null

# Initialization briefly starts a socket-only PostgreSQL instance.
# Check the TCP listener that the test client will use.
for _ in {1..40}; do
  if "$container_engine" exec "$container" pg_isready -h 127.0.0.1 -U routeguard -d routeguard_test >/dev/null 2>&1; then
    break
  fi
  sleep 0.5
done
"$container_engine" exec "$container" pg_isready -h 127.0.0.1 -U routeguard -d routeguard_test >/dev/null

port="$("$container_engine" inspect --format '{{(index (index .NetworkSettings.Ports "5432/tcp") 0).HostPort}}' "$container")"
export DATABASE_URL="postgres://routeguard:routeguard@127.0.0.1:${port}/routeguard_test"
export DEVICE_TOKEN_PEPPER="integration-test-pepper-value"
export SMS_PROVIDER="console"
export APP_BASE_URL="https://routeguard.test"

node node_modules/vitest/vitest.mjs run --config vitest.integration.config.mts
