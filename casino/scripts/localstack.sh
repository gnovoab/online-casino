#!/usr/bin/env bash
# Local containerised CASINO stack (ai-task-board#458): PLAY funds only, host loopback only.
# Idempotent. No command here deletes a volume: the database and secrets survive everything below.
set -euo pipefail
CASINO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
URL="https://127.0.0.1:14280"
compose() { docker compose -p casino-local -f "$CASINO_DIR/localstack/compose.yml" "$@"; }
info() { printf '[localstack] %s\n' "$*"; }
die() { printf '[localstack] ERROR: %s\n' "$*" >&2; exit 1; }

build() {
  # Without the buildx plugin the classic builder is used. It runs every stage before the target,
  # so the CI-only `runtime-prebuilt` stage (needs a host-built jar) is left out of the backend build.
  docker buildx version >/dev/null 2>&1 || export DOCKER_BUILDKIT=0
  info "building backend image"
  sed '/ AS runtime-prebuilt$/,/^$/d' "$CASINO_DIR/backend/Dockerfile" |
    docker build -q --target runtime -t casino-local-backend -f - "$CASINO_DIR/backend"
  info "building slot-engine image"
  local slot="$CASINO_DIR/../casino-games/slot-engine/backend"
  sed '/ AS runtime-prebuilt$/,/^$/d' "$slot/Dockerfile" |
    docker build -q --target runtime -t casino-local-slot -f - "$slot"
  info "building web image"
  docker build -q -t casino-local-web -f "$CASINO_DIR/localstack/web.Dockerfile" "$CASINO_DIR"
}

# A restarted `net` container gets a new network namespace and strands the others in the old one.
stranded() {
  local net started service id
  id="$(compose ps -q net)"
  [ -n "$id" ] || return 1
  net="$(docker inspect -f '{{.State.StartedAt}}' "$id")"
  for service in $(compose ps --services); do
    [ "$service" != net ] || continue
    id="$(compose ps -q "$service")"
    [ -n "$id" ] || continue
    started="$(docker inspect -f '{{.State.StartedAt}}' "$id")"
    [[ "${started:0:19}" < "${net:0:19}" ]] && return 0
  done
  return 1
}

start() {
  compose up -d --wait --wait-timeout 300 "$@" || die "stack did not become healthy; see '$0 logs'"
  # Probed from `net`, the namespace that holds the published port.
  compose exec -T net wget --no-check-certificate -q -O /dev/null https://127.0.0.1:8080/v1/lobby/games ||
    die "the published port does not reach the backend; run '$0 recover'"
  info "healthy: $URL"
}

up() {
  docker image inspect casino-local-backend casino-local-slot casino-local-web >/dev/null 2>&1 || build
  if stranded; then
    info "network namespace was restarted; recreating containers"
    start --force-recreate
  else
    start
  fi
}

[ "$#" -le 2 ] || die "too many arguments"
docker info >/dev/null 2>&1 || die "Docker daemon not reachable (check DOCKER_HOST)"
case "${1:-}" in
  up) up ;;
  stop) compose stop ;;
  # Not `build && start`: that turns errexit off inside build and deploys the old image.
  redeploy)
    build
    start --force-recreate
    ;;
  recover)
    compose down --remove-orphans
    up
    ;;
  # Replaces game service keys and game DB passwords only; `secrets` and `pgdata` are not mounted.
  rotate-keys)
    compose run --rm --no-deps -e ROTATE=1 keys
    start --force-recreate
    ;;
  status) compose ps -a ;;
  logs) compose logs --tail=100 ${2:+"$2"} ;;
  *) die "usage: $0 up|stop|redeploy|recover|rotate-keys|status|logs [service]" ;;
esac
