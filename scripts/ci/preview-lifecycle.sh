#!/usr/bin/env bash
# Drives the real local preview (casino/scripts/preview.sh) on a disposable runner and asserts running
# behaviour: launch, core requests, seed, stop, relaunch, failure, recover and cleanup (board #459).
# Needs Docker, JDK 21, Node 22, curl, jq, lsof. Uses synthetic data; never prints credentials.
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
HARNESS="$ROOT/casino/scripts/preview.sh"
SEED_HOOK="$ROOT/casino/scripts/preview-seed.sh"
WORK="$(mktemp -d)"
export PREVIEW_DIR="$WORK/preview"
export PREVIEW_DB_CONTAINER="casino-preview-ci-postgres"
export PREVIEW_DB_VOLUME="casino-preview-ci-pgdata"
API="http://127.0.0.1:18080"
WEB="http://127.0.0.1:14173"
PASSWORD="Ci1!$(openssl rand -hex 16)"
export PASSWORD
SEED_RESULT="NOT COVERED (casino/scripts/preview-seed.sh is not on this commit; online-casino PR 123)"
STEP="setup"
: >"$WORK/secrets"

step() { STEP="$1"; printf '\n=== %s ===\n' "$1"; }
fail() { printf 'FAIL [%s]: %s\n' "$STEP" "$1" >&2; exit 1; }
# Secrets are collected as they appear and stripped from anything printed afterwards.
remember_secrets() {
  [ -f "$PREVIEW_DIR/state/preview.env" ] && sed -n 's/^[A-Z_]*=//p' "$PREVIEW_DIR/state/preview.env" >>"$WORK/secrets"
  printf '%s\n' "$PASSWORD" >>"$WORK/secrets"
}
redact() {
  local line secret
  while IFS= read -r line || [ -n "$line" ]; do
    while IFS= read -r secret; do
      [ -z "$secret" ] || line="${line//"$secret"/[redacted]}"
    done <"$WORK/secrets"
    printf '%s\n' "$line"
  done
}
remove_resources() {
  "$HARNESS" stop 2>&1 | redact || true
  docker rm -f -- "$PREVIEW_DB_CONTAINER" >/dev/null 2>&1 || true
  docker volume rm -- "$PREVIEW_DB_VOLUME" >/dev/null 2>&1 || true
}
on_exit() {
  local code=$? log
  remember_secrets
  if [ "$code" != 0 ]; then
    printf '\nPreview lifecycle failed at step: %s (exit %s)\n' "$STEP" "$code" >&2
    for log in "$PREVIEW_DIR"/logs/*.log; do
      [ -f "$log" ] || continue
      printf '\n--- %s (last 40 lines) ---\n' "${log##*/}"
      tail -n 40 "$log" | redact
    done
  fi
  remove_resources >/dev/null
  rm -rf "$WORK"
  exit "$code"
}
trap on_exit EXIT

# run <expected exit> <preview.sh args...>: output is redacted and kept in $WORK/out.
run() {
  local expected="$1" code=0
  shift
  "$HARNESS" "$@" >"$WORK/out" 2>&1 || code=$?
  remember_secrets
  redact <"$WORK/out"
  [ "$code" = "$expected" ] || fail "preview.sh $1 exited $code, expected $expected"
}
expect_output() { grep -Fq -- "$1" "$WORK/out" || fail "output is missing '$1'"; }
# request <expected status> <url> [curl args...]: the response body is left in $WORK/body.
request() {
  local expected="$1" url="$2" status
  shift 2
  status="$(curl -sS --max-time 15 -o "$WORK/body" -w '%{http_code}' "$@" "$url")" || fail "no response from $url"
  [ "$status" = "$expected" ] || fail "$url returned HTTP $status, expected $expected"
}
body_is() { jq -e "$1" "$WORK/body" >/dev/null || fail "unexpected response body: assertion $1"; }
login() {
  jq -n --arg id "$2" '{identifier: $id, password: env.PASSWORD}' |
    request "$1" "$WEB/v1/auth/login" -H 'Content-Type: application/json' --data-binary @-
}
register_player() {
  jq -n --arg u "$1" '{firstName: "Synthetic", lastName: "Player", dateOfBirth: "1990-01-01",
      addressLine1: "1 Test Street", city: "London", postcode: "SW1A 2AA", country: "GB",
      email: ($u + "@example.com"), username: $u, password: env.PASSWORD}' |
    request 201 "$WEB/v1/auth/register" -H 'Content-Type: application/json' --data-binary @-
}
# Login, profile and empty PLAY wallet, all through the built frontend's proxy to the backend.
player_journey() {
  login 200 "$1"
  body_is '.accessToken | length > 0'
  jq -r '"Authorization: Bearer " + .accessToken' "$WORK/body" >"$WORK/auth"
  request 200 "$WEB/v1/players/me" -H "@$WORK/auth"
  body_is ".username == \"$1\" and .status == \"ACTIVE\""
  request 200 "$WEB/v1/wallets/me" -H "@$WORK/auth"
  body_is '.balance == 0 and .currency == "PLAY"'
}
assert_serving() {
  run 0 status
  expect_output "preview: healthy"
  expect_output "sourceSha: $(git -C "$ROOT" rev-parse HEAD)"
  request 200 "$API/actuator/health/readiness"
  body_is '.status == "UP"'
  request 200 "$WEB/"
  grep -qi '<!doctype html' "$WORK/body" || fail "frontend did not serve the application page"
  request 200 "$WEB/v1/lobby/games"
  body_is '.games | length > 0'
  request 401 "$WEB/v1/wallets/me"
}
assert_nothing_running() {
  local port
  run 3 status
  expect_output "preview: stopped"
  for port in 18080 14173 55432; do
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then fail "port $port still has a listener"; fi
  done
  [ -z "$(docker ps -q --filter label=casino.preview=true)" ] || fail "a preview container is still running"
}

step "launch from a clean checkout"
run 0 launch
expect_output "preview ready"
assert_serving
register_player ci_player_one
player_journey ci_player_one

step "seed"
if [ -f "$SEED_HOOK" ]; then
  run 0 seed
  if grep -Fq 'dataset version: unseeded' "$WORK/out"; then fail "seed reported success but recorded no dataset"; fi
  assert_serving
  SEED_RESULT="covered (seed hook ran and recorded a dataset version)"
else
  run 2 seed
  expect_output "preview seed hook not installed"
  echo "::notice title=Seed not covered::$SEED_RESULT"
fi

step "stop"
run 0 stop
assert_nothing_running
run 0 stop
expect_output "preview already stopped"

step "relaunch keeps data"
run 0 launch
assert_serving
player_journey ci_player_one

step "recover after a backend crash"
kill -KILL "$(cat "$PREVIEW_DIR/run/backend.pid")"
for _ in $(seq 1 20); do curl -fsS --max-time 2 -o /dev/null "$API/actuator/health" 2>/dev/null || break; sleep 1; done
run 3 status
expect_output "preview: degraded"
run 0 recover
expect_output "preview ready"
assert_serving
login 401 ci_player_one
register_player ci_player_two
player_journey ci_player_two

step "cleanup"
run 0 stop
assert_nothing_running
remember_secrets
while IFS= read -r secret; do
  if grep -RFq -- "$secret" "$PREVIEW_DIR/logs"; then fail "a preview secret or password appears in the logs"; fi
done <"$WORK/secrets"
remove_resources
if docker inspect -- "$PREVIEW_DB_CONTAINER" >/dev/null 2>&1; then fail "preview container was not removed"; fi
if docker volume inspect -- "$PREVIEW_DB_VOLUME" >/dev/null 2>&1; then fail "preview volume was not removed"; fi

printf '\nPREVIEW LIFECYCLE PASSED\nseed: %s\n' "$SEED_RESULT"
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  printf '### Preview lifecycle passed\n- commit: `%s`\n- launch, core requests, stop, relaunch, crash recovery, cleanup: passed\n- seed: %s\n' \
    "$(git -C "$ROOT" rev-parse HEAD)" "$SEED_RESULT" >>"$GITHUB_STEP_SUMMARY"
fi
