#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
compose_file="$root/tooling-smoke/compose.yaml"
project="ds-project-tooling-smoke"
cleanup() {
  docker compose --project-name "$project" --file "$compose_file" down --volumes --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker compose --project-name "$project" --file "$compose_file" up --detach
for attempt in $(seq 1 20); do
  if docker compose --project-name "$project" --file "$compose_file" exec -T client \
    sh -c 'busybox nslookup server >/dev/null && busybox wget -qO- http://server:8080/' 2>/dev/null \
    | grep -q 'distributed-systems-tooling-ok'; then
    echo "Compose, DNS y HTTP entre servicios: OK"
    exit 0
  fi
  sleep 1
done

echo "No se pudo resolver 'server' y consultar el servicio por HTTP en la red Compose." >&2
exit 1
