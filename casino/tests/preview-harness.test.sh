#!/usr/bin/env bash
# Self-tests for the local preview launch harness (board #199).
# --no-build: skip real backend/frontend build (syntax, guards, hooks, idempotency only)
# --integration: also launch/status/stop/recover real local preview services (Docker required)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
HARNESS="$PROJECT_ROOT/casino/scripts/preview.sh"
RUN_BUILD=1
RUN_INTEGRATION=0
for arg in "$@"; do
  case "$arg" in
    --no-build) RUN_BUILD=0 ;;
    --integration) RUN_INTEGRATION=1 ;;
    *) printf 'usage: %s [--no-build] [--integration]\n' "$0" >&2; exit 2 ;;
  esac
done

pass() { printf 'PASS: %s\n' "$1"; }
fail() { printf 'FAIL: %s\n' "$1" >&2; exit 1; }
contains() {
  printf '%s' "$1" | grep -Fq -- "$2" || fail "$3 (missing '$2')"
}
sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | awk '{print $1}'; else shasum -a 256 "$1" | awk '{print $1}'; fi
}
file_mode() {
  if stat -f '%Lp' "$1" >/dev/null 2>&1; then stat -f '%Lp' "$1"; else stat -c '%a' "$1"; fi
}
instance_id_for() {
  printf '%s' "$1" | { if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi; } | awk '{print substr($1,1,16)}'
}

TMP="$(mktemp -d)"
TEST_PREVIEW_DIR="$TMP/preview"
UNTRACKED_FILE=""
export PREVIEW_DIR="$TEST_PREVIEW_DIR"
export PREVIEW_SEED_HOOK="$TMP/missing-seed-hook.sh"
export PREVIEW_DB_CONTAINER="casino-preview-postgres-test-$$"
export PREVIEW_DB_VOLUME="casino-preview-pgdata-test-$$"
cleanup() {
  if [ -n "$UNTRACKED_FILE" ]; then rm -f "$UNTRACKED_FILE" 2>/dev/null || true; fi
  if [ "$RUN_INTEGRATION" = "1" ]; then
    "$HARNESS" stop >/dev/null 2>&1 || true
    docker rm -f -- "$PREVIEW_DB_CONTAINER" >/dev/null 2>&1 || true
    docker volume rm -- "$PREVIEW_DB_VOLUME" >/dev/null 2>&1 || true
  fi
  rm -rf "$TMP"
}
trap cleanup EXIT

# 1. Syntax and basic secret/format hygiene of new scripts and preview config.
bash -n "$HARNESS" || fail "preview.sh syntax"
bash -n "$0" || fail "test script syntax"
[ -x "$HARNESS" ] || fail "preview.sh must be executable"
if grep -nE 'set -[a-zA-Z]*x' "$HARNESS" >/dev/null; then fail "preview.sh must not enable shell tracing"; fi
if grep -nE 'BEGIN (RSA |EC )?PRIVATE KEY' "$HARNESS" "$PROJECT_ROOT/casino/preview/README.md" >/dev/null; then
  fail "no private key material may be committed"
fi
if grep -nE 'info ".*(PASSWORD|PEPPER|SECRET)' "$HARNESS" >/dev/null; then
  fail "preview.sh must not log secret variables"
fi
if ! grep -Fq 'openssl rand -hex' "$HARNESS" >/dev/null; then
  fail "preview DB password must be generated locally, never committed"
fi
if grep -nE '^[[:space:]]*POSTGRES_PASSWORD=[^"$]' "$HARNESS" >/dev/null; then
  fail "preview.sh must not hardcode a database password"
fi
pass "syntax and secret hygiene"

# 2. Help and usage failure path.
help_out="$("$HARNESS" help)"
contains "$help_out" "launch" "help lists launch"
contains "$help_out" "recover" "help lists recover"
set +e
"$HARNESS" not-a-command >/dev/null 2>&1
bad_code=$?
set -e
[ "$bad_code" = "2" ] || fail "unknown command must exit 2 (got $bad_code)"
pass "help and usage errors"

# 3. Status/stop idempotency and failure paths in an isolated PREVIEW_DIR.
set +e
status_out="$("$HARNESS" status 2>&1)"
status_code=$?
set -e
[ "$status_code" = "3" ] || fail "status when stopped must exit 3 (got $status_code)"
contains "$status_out" "preview: stopped" "status when stopped"
stop_out="$("$HARNESS" stop 2>&1)"
contains "$stop_out" "preview already stopped" "first stop idempotent message"
stop_out2="$("$HARNESS" stop 2>&1)"
contains "$stop_out2" "preview already stopped" "second stop idempotent message"
for mode in seed reset; do
  set +e
  seed_out="$("$HARNESS" "$mode" 2>&1)"
  seed_code=$?
  set -e
  [ "$seed_code" = "2" ] || fail "$mode without hook must exit 2 (got $seed_code)"
  contains "$seed_out" "preview seed hook not installed" "$mode refusal"
done
set +e
missing_manifest_out="$("$HARNESS" manifest 2>&1)"
missing_manifest_code=$?
set -e
[ "$missing_manifest_code" = "4" ] || fail "manifest without artefacts must exit 4 (got $missing_manifest_code)"
contains "$missing_manifest_out" "no immutable preview artefacts" "manifest missing refusal"
set +e
"$HARNESS" logs nope >/dev/null 2>&1
logs_code=$?
logs_bad_lines_out="$("$HARNESS" logs backend not-a-number 2>&1)"
logs_bad_lines_code=$?
set -e
[ "$logs_code" = "2" ] || fail "unknown log target must exit 2"
[ "$logs_bad_lines_code" = "2" ] || fail "non-numeric logs lines must exit 2 (got $logs_bad_lines_code)"
contains "$logs_bad_lines_out" "non-negative integer" "logs lines validation"
# Stale PID files must be removed without claiming a stop happened.
mkdir -p "$TEST_PREVIEW_DIR/run"; chmod 700 "$TEST_PREVIEW_DIR/run"
printf '999999\n' >"$TEST_PREVIEW_DIR/run/backend.pid"
printf '999999\n' >"$TEST_PREVIEW_DIR/run/frontend.pid"
stale_stop_out="$("$HARNESS" stop 2>&1)" || fail "stop with stale pid failed: $stale_stop_out"
contains "$stale_stop_out" "stale pid file removed" "stale pid removal message"
contains "$stale_stop_out" "preview already stopped" "stale pid first stop idempotency nuance"
[ ! -f "$TEST_PREVIEW_DIR/run/backend.pid" ] && [ ! -f "$TEST_PREVIEW_DIR/run/frontend.pid" ] || fail "stale pid files must be removed"
pass "stopped status, stop idempotency, and failure paths"

# 4. Seed/reset hook contract: env passed, mode forwarded, dataset metadata surfaced, no secret leak.
FAKE_HOOK="$TMP/fake-seed-hook.sh"
cat >"$FAKE_HOOK" <<'HOOK'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$1" > "$PREVIEW_DIR/seed-mode.txt"
{
  printf 'CASINO_PREVIEW_ENABLED=%s\n' "$CASINO_PREVIEW_ENABLED"
  printf 'CASINO_PREVIEW_LOCAL_ONLY=%s\n' "$CASINO_PREVIEW_LOCAL_ONLY"
  printf 'SPRING_PROFILES_ACTIVE=%s\n' "$SPRING_PROFILES_ACTIVE"
  printf 'PREVIEW_VERSION=%s\n' "$PREVIEW_VERSION"
  printf 'PREVIEW_METADATA_FILE=%s\n' "$PREVIEW_METADATA_FILE"
  printf 'DB_URL=%s\n' "$DB_URL"
} > "$PREVIEW_DIR/seed-env.txt"
printf '{"datasetVersion":"synthetic-dataset-v1","seededAtUtc":"2026-12-19T00:00:00Z"}\n' > "$PREVIEW_DATASET_METADATA_FILE"
HOOK
chmod +x "$FAKE_HOOK"
seed_out="$(PREVIEW_SEED_HOOK="$FAKE_HOOK" "$HARNESS" seed 2>&1)"
[ "$(cat "$TEST_PREVIEW_DIR/seed-mode.txt")" = "seed" ] || fail "seed hook receives mode seed"
contains "$(cat "$TEST_PREVIEW_DIR/seed-env.txt")" "CASINO_PREVIEW_ENABLED=true" "hook preview flag"
contains "$(cat "$TEST_PREVIEW_DIR/seed-env.txt")" "CASINO_PREVIEW_LOCAL_ONLY=true" "hook local-only flag"
contains "$(cat "$TEST_PREVIEW_DIR/seed-env.txt")" "SPRING_PROFILES_ACTIVE=preview" "hook preview profile"
contains "$(cat "$TEST_PREVIEW_DIR/seed-env.txt")" "DB_URL=jdbc:postgresql://127.0.0.1:55432/casino" "hook local DB URL"
[ ! -d "$TEST_PREVIEW_DIR/.lock" ] || fail "mutating command must release lock on exit"
reset_out="$(PREVIEW_SEED_HOOK="$FAKE_HOOK" "$HARNESS" reset 2>&1)"
[ "$(cat "$TEST_PREVIEW_DIR/seed-mode.txt")" = "reset" ] || fail "seed hook receives mode reset"
set +e
status_with_dataset="$("$HARNESS" status 2>&1)"
set -e
contains "$status_with_dataset" "dataset: synthetic-dataset-v1" "status surfaces dataset version"
[ "$(file_mode "$TEST_PREVIEW_DIR/state/preview.env")" = "600" ] || fail "state/preview.env must be mode 600"
for d in "$TEST_PREVIEW_DIR" "$TEST_PREVIEW_DIR/state" "$TEST_PREVIEW_DIR/run" "$TEST_PREVIEW_DIR/logs"; do
  [ "$(file_mode "$d")" = "700" ] || fail "preview directory $d must be mode 700"
done
db_secret="$(sed -n 's/^PREVIEW_DB_PASSWORD=//p' "$TEST_PREVIEW_DIR/state/preview.env" | head -n 1)"
identity_pepper="$(sed -n 's/^IDENTITY_HASH_PEPPER=//p' "$TEST_PREVIEW_DIR/state/preview.env" | head -n 1)"
[ -n "$db_secret" ] && [ -n "$identity_pepper" ] || fail "preview secrets were not generated"
for secret in "$db_secret" "$identity_pepper"; do
  for label in seed reset status; do
    case "$label" in
      seed) text="$seed_out" ;;
      reset) text="$reset_out" ;;
      status) text="$status_with_dataset" ;;
    esac
    if printf '%s' "$text" | grep -Fq -- "$secret"; then fail "$label output must not contain a preview secret"; fi
  done
done
# Loose secret file modes are rejected fail-closed rather than silently repaired.
LOOSE_DIR="$TMP/loose-preview"
( umask 077; mkdir -p "$LOOSE_DIR/state" )
chmod 700 "$LOOSE_DIR" "$LOOSE_DIR/state"
printf 'PREVIEW_DB_PASSWORD=local-test\nIDENTITY_HASH_PEPPER=local-test\n' >"$LOOSE_DIR/state/preview.env"
chmod 644 "$LOOSE_DIR/state/preview.env"
set +e
loose_out="$(PREVIEW_SEED_HOOK="$FAKE_HOOK" PREVIEW_DIR="$LOOSE_DIR" "$HARNESS" seed 2>&1)"
loose_code=$?
set -e
[ "$loose_code" = "5" ] || fail "loose preview.env mode must exit 5 (got $loose_code): $loose_out"
contains "$loose_out" "expected 600; refusing to continue" "loose secret mode refusal"
rm -f "$TEST_PREVIEW_DIR/seed-mode.txt" "$TEST_PREVIEW_DIR/seed-env.txt" "$TEST_PREVIEW_DIR/state/dataset.json"
pass "seed/reset hook contract, dataset metadata, secret file modes and non-leak"

# 5. Preview resource-name allowlist and unlabelled Docker resource refusal (fake docker, no daemon).
for bad_name in "casino-preview-postgres;touch" "other-preview-postgres" "Casino-preview-postgres"; do
  set +e
  bad_out="$(PREVIEW_DB_CONTAINER="$bad_name" "$HARNESS" stop 2>&1)"
  bad_code=$?
  set -e
  [ "$bad_code" = "2" ] || fail "invalid container name '$bad_name' must exit 2 (got $bad_code)"
  contains "$bad_out" "must match" "invalid container name refusal"
done
for bad_name in "casino-preview-pgdata;rm" "pgdata" "casino-preview-pgdata/.."; do
  set +e
  bad_out="$(PREVIEW_DB_VOLUME="$bad_name" "$HARNESS" stop 2>&1)"
  bad_code=$?
  set -e
  [ "$bad_code" = "2" ] || fail "invalid volume name '$bad_name' must exit 2 (got $bad_code)"
  contains "$bad_out" "must match" "invalid volume name refusal"
done
FAKE_BIN_DIR="$TMP/fake-bin"
mkdir -p "$FAKE_BIN_DIR"
cat >"$FAKE_BIN_DIR/java" <<'FAKEJAVA'
#!/usr/bin/env bash
printf 'openjdk version "21.0.1" 2023-10-17\n' >&2
FAKEJAVA
cat >"$FAKE_BIN_DIR/node" <<'FAKENODE'
#!/usr/bin/env bash
if [ "${1:-}" = "-p" ]; then printf '22\n'; elif [ "${1:-}" = "-v" ]; then printf 'v22.0.0\n'; else exit 1; fi
FAKENODE
cat >"$FAKE_BIN_DIR/lsof" <<'FAKELSOF'
#!/usr/bin/env bash
if [ "${FAKE_LSOF_BUSY:-0}" = "1" ]; then exit 0; fi
exit 1
FAKELSOF
cat >"$FAKE_BIN_DIR/docker" <<'FAKEDOCKER'
#!/usr/bin/env bash
set -euo pipefail
if [ -n "${FAKE_DOCKER_LOG:-}" ]; then printf '%s\n' "$*" >>"$FAKE_DOCKER_LOG"; fi
mode="${FAKE_DOCKER_MODE:-unlabelled-container}"
inst="${FAKE_INSTANCE_ID:-expected-instance}"
label_value() {
  local tpl="$1" kind="$2"
  case "$mode" in
    unlabelled-container|unlabelled-volume) printf '' ;;
    cross-instance-container)
      if [ "$kind" = "container" ]; then
        case "$tpl" in *instance*) printf 'other-instance' ;; *) printf 'true' ;; esac
      else printf ''; fi ;;
    owned-container-unlabelled-volume)
      if [ "$kind" = "container" ]; then
        case "$tpl" in *instance*) printf '%s' "$inst" ;; *) printf 'true' ;; esac
      else printf ''; fi ;;
    *) printf '' ;;
  esac
}
case "${1:-}" in
  info) exit 0 ;;
  inspect)
    if [ "${2:-}" = "--format" ]; then
      tpl="${3:-}"
      case "$tpl" in
        *State.Running*) printf 'true' ;;
        *.Id*) printf 'sha256:fake' ;;
        *) label_value "$tpl" container ;;
      esac
      exit 0
    fi
    case "$mode" in unlabelled-container|cross-instance-container|owned-container-unlabelled-volume) exit 0 ;; *) exit 1 ;; esac
    ;;
  volume)
    if [ "${2:-}" = "inspect" ]; then
      if [ "${3:-}" = "--format" ]; then label_value "${4:-}" volume; exit 0; fi
      case "$mode" in unlabelled-volume|owned-container-unlabelled-volume) exit 0 ;; *) exit 1 ;; esac
    fi
    exit 1
    ;;
esac
exit 1
FAKEDOCKER
chmod +x "$FAKE_BIN_DIR/java" "$FAKE_BIN_DIR/node" "$FAKE_BIN_DIR/lsof" "$FAKE_BIN_DIR/docker"
FAKE_PATH="$FAKE_BIN_DIR:$PATH"
for mode in unlabelled-container unlabelled-volume cross-instance-container; do
  set +e
  refusal_out="$(PATH="$FAKE_PATH" FAKE_DOCKER_MODE="$mode" PREVIEW_DIR="$TMP/m3-$mode" "$HARNESS" recover 2>&1)"
  refusal_code=$?
  set -e
  [ "$refusal_code" = "1" ] || fail "$mode recover must exit 1 (got $refusal_code): $refusal_out"
  contains "$refusal_out" "not preview-managed" "$mode refusal message"
  contains "$refusal_out" "refusing recovery" "$mode refuses recovery"
done
# Recover preflights container AND volume ownership before any stop/remove mutation.
ORDER_DIR="$TMP/m3-owned-unlabelled-volume"
ORDER_LOG="$TMP/m3-ordering-docker.log"
set +e
order_out="$(PATH="$FAKE_PATH" FAKE_DOCKER_MODE=owned-container-unlabelled-volume \
  FAKE_INSTANCE_ID="$(instance_id_for "$ORDER_DIR")" FAKE_DOCKER_LOG="$ORDER_LOG" \
  PREVIEW_DIR="$ORDER_DIR" "$HARNESS" recover 2>&1)"
order_code=$?
set -e
[ "$order_code" = "1" ] || fail "owned container + unlabelled volume recover must exit 1 (got $order_code): $order_out"
contains "$order_out" "volume $PREVIEW_DB_VOLUME is not preview-managed" "preflight checks volume label"
contains "$order_out" "refusing recovery" "ordering refusal message"
if grep -Eq '(^| )(stop|rm)( |$)' "$ORDER_LOG"; then fail "recover must not stop/remove before preflight checks complete: $(cat "$ORDER_LOG")"; fi

# Exclusive lock: concurrent mutating command refused; stale lock recovered.
LOCK_PREVIEW="$TMP/lock-preview"
( umask 077; mkdir -p "$LOCK_PREVIEW/.lock" )
chmod 700 "$LOCK_PREVIEW" "$LOCK_PREVIEW/.lock"
printf '%s\n' "$$" >"$LOCK_PREVIEW/.lock/pid"
set +e
lock_out="$(PREVIEW_DIR="$LOCK_PREVIEW" "$HARNESS" stop 2>&1)"
lock_code=$?
set -e
[ "$lock_code" = "1" ] || fail "concurrent mutating command must exit 1 (got $lock_code): $lock_out"
contains "$lock_out" "another preview command is running" "lock contention message"
printf '999999\n' >"$LOCK_PREVIEW/.lock/pid"
stale_lock_out="$(PREVIEW_DIR="$LOCK_PREVIEW" "$HARNESS" stop 2>&1)" || fail "stale lock should be recovered: $stale_lock_out"
contains "$stale_lock_out" "preview already stopped" "stale lock recovered stop"
[ ! -d "$LOCK_PREVIEW/.lock" ] || fail "lock directory must be removed after command"

# Port-conflict preflight fails before build/docker mutation.
set +e
port_out="$(PATH="$FAKE_PATH" FAKE_LSOF_BUSY=1 FAKE_DOCKER_MODE=unlabelled-container \
  PREVIEW_DIR="$TMP/port-conflict" "$HARNESS" launch 2>&1)"
port_code=$?
set -e
[ "$port_code" = "1" ] || fail "port conflict launch must exit 1 (got $port_code): $port_out"
contains "$port_out" "loopback port" "port conflict message"
contains "$port_out" "already in use" "port conflict refusal"

# Untracked non-ignored source is refused fail-closed.
UNTRACKED_FILE="$PROJECT_ROOT/casino/untracked-preview-test-$$.tmp"
printf 'untracked test source\n' >"$UNTRACKED_FILE"
set +e
untracked_out="$("$HARNESS" manifest 2>&1)"
untracked_code=$?
set -e
rm -f "$UNTRACKED_FILE"; UNTRACKED_FILE=""
[ "$untracked_code" = "4" ] || fail "untracked source manifest must exit 4 (got $untracked_code): $untracked_out"
contains "$untracked_out" "untracked working tree changes" "untracked source refusal"

# PREVIEW_VERSION rejects dot/segment traversal values.
for bad_version in "." ".." ".hidden" "a..b" "-bad" "a/b"; do
  set +e
  version_out="$(PREVIEW_VERSION="$bad_version" PREVIEW_DIR="$TMP/version-$RANDOM" "$HARNESS" manifest 2>&1)"
  version_code=$?
  set -e
  [ "$version_code" = "2" ] || fail "invalid PREVIEW_VERSION '$bad_version' must exit 2 (got $version_code): $version_out"
  contains "$version_out" "PREVIEW_VERSION must match" "invalid PREVIEW_VERSION refusal"
done

# Launch refuses a running older version with explicit stop/recover instruction.
VERSION_PREVIEW="$TMP/version-launch-preview"
( umask 077; mkdir -p "$VERSION_PREVIEW/run" "$VERSION_PREVIEW/state" )
chmod 700 "$VERSION_PREVIEW" "$VERSION_PREVIEW/run" "$VERSION_PREVIEW/state"
python3 -c 'import time; time.sleep(30)' backend.jar & dummy_backend=$!
python3 -c 'import time; time.sleep(30)' vite/bin/vite.js preview & dummy_frontend=$!
printf '%s\n' "$dummy_backend" >"$VERSION_PREVIEW/run/backend.pid"
printf '%s\n' "$dummy_frontend" >"$VERSION_PREVIEW/run/frontend.pid"
printf 'PREVIEW_VERSION=old-version\nSOURCE_SHA=old-sha\nMANIFEST_FILE=/tmp/old-manifest.json\n' >"$VERSION_PREVIEW/run/state.env"
set +e
old_version_out="$(PATH="$FAKE_PATH" FAKE_DOCKER_MODE=unlabelled-container \
  PREVIEW_DIR="$VERSION_PREVIEW" "$HARNESS" launch 2>&1)"
old_version_code=$?
set -e
kill "$dummy_backend" "$dummy_frontend" 2>/dev/null || true
wait "$dummy_backend" "$dummy_frontend" 2>/dev/null || true
[ "$old_version_code" = "1" ] || fail "older running version launch must exit 1 (got $old_version_code): $old_version_out"
contains "$old_version_out" "preview already running version 'old-version'" "older running version message"
contains "$old_version_out" "run '$HARNESS stop' then '$HARNESS launch' or '$HARNESS recover'" "older running version guidance"
pass "preview allowlist, ownership/lock/port guards, untracked/version launch refusals"

# 6. Immutable artefact manifest generation, digest verification, and tamper refusal.
if [ "$RUN_BUILD" = "1" ]; then
  build_out="$("$HARNESS" build 2>&1)" || fail "build failed: $build_out"
  source_sha="$(git -C "$PROJECT_ROOT" rev-parse HEAD)"
  expected_version="0.1.0-preview.${source_sha:0:12}"
  manifest_path="$TEST_PREVIEW_DIR/artifacts/$expected_version/manifest.json"
  [ -f "$manifest_path" ] || fail "manifest not created at $manifest_path"
  contains "$build_out" "manifest=$manifest_path" "build reports manifest path"
  node -e '
    const fs = require("fs");
    const [file, sha, version] = process.argv.slice(1);
    const m = JSON.parse(fs.readFileSync(file, "utf8"));
    if (m.version !== version) throw new Error("version mismatch");
    if (m.sourceCommitSha !== sha) throw new Error("source SHA mismatch");
    if (m.sourceDirty !== false) throw new Error("sourceDirty must be false");
    if (m.profile !== "preview") throw new Error("profile mismatch");
    if (m.runtime.bindAddress !== "127.0.0.1") throw new Error("bind address must be loopback");
    if (m.runtime.postgresImage !== "postgres:16-alpine") throw new Error("postgres image mismatch");
    if (!/^(sha256:[0-9a-f]{64}|unresolved)$/.test(m.runtime.postgresImageDigest || "")) {
      throw new Error("invalid postgres image digest");
    }
    for (const name of ["backend-bootJar", "frontend-dist"]) {
      const a = (m.artifacts || []).find((x) => x.name === name);
      if (!a) throw new Error("missing artifact " + name);
      if (!/^[0-9a-f]{64}$/.test(a.sha256)) throw new Error("bad sha256 for " + name);
    }
    const jar = (m.artifacts || []).find((x) => x.name === "backend-bootJar");
    process.stdout.write(jar.sha256);
  ' "$manifest_path" "$source_sha" "$expected_version" >"$TMP/manifest-jar-sha.txt" || fail "manifest assertions"
  actual_jar_sha="$(sha256_file "$TEST_PREVIEW_DIR/artifacts/$expected_version/backend.jar")"
  [ "$actual_jar_sha" = "$(cat "$TMP/manifest-jar-sha.txt")" ] || fail "manifest backend digest does not match backend.jar"
  manifest_sha_before="$(sha256_file "$manifest_path")"
  reuse_out="$("$HARNESS" build 2>&1)" || fail "reuse build failed: $reuse_out"
  contains "$reuse_out" "reusing immutable preview artefacts" "build reuses immutable artefacts"
  manifest_sha_after="$(sha256_file "$manifest_path")"
  [ "$manifest_sha_before" = "$manifest_sha_after" ] || fail "manifest changed on reuse"
  manifest_out="$("$HARNESS" manifest)" || fail "manifest command failed"
  contains "$manifest_out" "\"sourceCommitSha\": \"$source_sha\"" "manifest command shows source SHA"
  printf 'tamper' >>"$TEST_PREVIEW_DIR/artifacts/$expected_version/backend.jar"
  set +e
  tamper_out="$("$HARNESS" build 2>&1)"
  tamper_code=$?
  set -e
  [ "$tamper_code" = "4" ] || fail "tampered artefact must be refused with exit 4 (got $tamper_code)"
  contains "$tamper_out" "digest mismatch" "tampered artefact refusal"
  pass "manifest metadata, immutability, and tamper refusal"
else
  printf 'SKIP: build/manifest tests (--no-build)\n'
fi

# 7. Optional real integration: launch/status/stop/recover idempotency on loopback.
if [ "$RUN_INTEGRATION" = "1" ]; then
  export PREVIEW_DIR="$TMP/integration-preview"
  launch_out="$("$HARNESS" launch 2>&1)" || fail "integration launch failed: $launch_out"
  contains "$launch_out" "preview ready" "launch ready message"
  status_out="$("$HARNESS" status 2>&1)" || fail "status must be healthy after launch"
  manifest_out="$("$HARNESS" manifest)" || fail "manifest command failed in integration"
  integration_version="$(git -C "$PROJECT_ROOT" rev-parse --short=12 HEAD)"
  integration_manifest_path="$PREVIEW_DIR/artifacts/0.1.0-preview.$integration_version/manifest.json"
  [ -f "$integration_manifest_path" ] || fail "integration manifest missing"
  node -e '
    const fs = require("fs");
    const m = JSON.parse(fs.readFileSync(process.argv[1], "utf8"));
    if (!/^sha256:[0-9a-f]{64}$/.test(m.runtime.postgresImageDigest || "")) {
      throw new Error("resolved postgres image digest missing in launched manifest");
    }
  ' "$integration_manifest_path" || fail "launched manifest postgres image digest"
  db_secret="$(sed -n 's/^PREVIEW_DB_PASSWORD=//p' "$PREVIEW_DIR/state/preview.env" | head -n 1)"
  identity_pepper="$(sed -n 's/^IDENTITY_HASH_PEPPER=//p' "$PREVIEW_DIR/state/preview.env" | head -n 1)"
  [ "$(file_mode "$PREVIEW_DIR/state/preview.env")" = "600" ] || fail "integration preview.env must be mode 600"
  for d in "$PREVIEW_DIR" "$PREVIEW_DIR/state" "$PREVIEW_DIR/run" "$PREVIEW_DIR/logs"; do
    [ "$(file_mode "$d")" = "700" ] || fail "integration preview directory $d must be mode 700"
  done
  for secret in "$db_secret" "$identity_pepper"; do
    [ -n "$secret" ] || fail "integration preview secrets missing"
    for label in launch status manifest; do
      case "$label" in
        launch) text="$launch_out" ;;
        status) text="$status_out" ;;
        manifest) text="$manifest_out" ;;
      esac
      if printf '%s' "$text" | grep -Fq -- "$secret"; then fail "integration $label output must not contain a preview secret"; fi
    done
    if grep -RFq -- "$secret" "$PREVIEW_DIR/logs"; then fail "integration preview logs must not contain a preview secret"; fi
    if grep -Fq -- "$secret" "$integration_manifest_path"; then fail "integration manifest must not contain a preview secret"; fi
  done
  second_launch="$("$HARNESS" launch 2>&1)" || fail "second launch failed: $second_launch"
  contains "$second_launch" "preview already running" "launch idempotency"
  # Cross-instance recover (different PREVIEW_DIR) must refuse to touch this instance's resources.
  OTHER_PREVIEW_DIR="$TMP/integration-other-instance"
  set +e
  other_instance_out="$(PREVIEW_DIR="$OTHER_PREVIEW_DIR" "$HARNESS" recover 2>&1)"
  other_instance_code=$?
  set -e
  [ "$other_instance_code" = "1" ] || fail "cross-instance recover must exit 1 (got $other_instance_code): $other_instance_out"
  contains "$other_instance_out" "not preview-managed for this preview instance" "cross-instance recover refusal"
  contains "$other_instance_out" "refusing recovery" "cross-instance recover guidance"
  "$HARNESS" status >/dev/null || fail "original preview must remain healthy after cross-instance refuse"
  "$HARNESS" stop >/dev/null || fail "stop failed"
  second_stop="$("$HARNESS" stop 2>&1)" || fail "second stop failed"
  contains "$second_stop" "preview already stopped" "stop idempotency"
  # Recover must refuse a volume that exists without the preview ownership label.
  docker rm -f -- "$PREVIEW_DB_CONTAINER" >/dev/null 2>&1 || true
  docker volume rm -- "$PREVIEW_DB_VOLUME" >/dev/null 2>&1 || true
  docker volume create --label casino.preview=not-preview -- "$PREVIEW_DB_VOLUME" >/dev/null 2>&1 \
    || fail "could not create unlabelled volume fixture"
  set +e
  unlabelled_volume_out="$("$HARNESS" recover 2>&1)"
  unlabelled_volume_code=$?
  set -e
  docker volume rm -- "$PREVIEW_DB_VOLUME" >/dev/null 2>&1 || true
  [ "$unlabelled_volume_code" = "1" ] || fail "recover must refuse unlabelled preview volume with exit 1 (got $unlabelled_volume_code)"
  contains "$unlabelled_volume_out" "not preview-managed" "recover refuses unlabelled preview volume"
  contains "$unlabelled_volume_out" "refusing recovery" "recover unlabelled volume refusal"
  set +e
  "$HARNESS" status >/dev/null 2>&1
  stopped_status=$?
  set -e
  [ "$stopped_status" = "3" ] || fail "status after stop must exit 3 (got $stopped_status)"
  recover_out="$("$HARNESS" recover 2>&1)" || fail "recover failed: $recover_out"
  contains "$recover_out" "preview ready" "recover relaunch"
  contains "$recover_out" "clean and unseeded" "recover clean-state message"
  "$HARNESS" status >/dev/null || fail "status must be healthy after recover"
  "$HARNESS" stop >/dev/null || fail "final stop failed"
  pass "integration launch/stop/recover idempotency"
else
  printf 'SKIP: integration launch/stop/recover (use --integration)\n'
fi

printf 'ALL PREVIEW HARNESS TESTS PASSED\n'
