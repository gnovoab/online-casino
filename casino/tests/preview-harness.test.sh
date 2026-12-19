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

TMP="$(mktemp -d)"
TEST_PREVIEW_DIR="$TMP/preview"
export PREVIEW_DIR="$TEST_PREVIEW_DIR"
export PREVIEW_SEED_HOOK="$TMP/missing-seed-hook.sh"
export PREVIEW_DB_CONTAINER="casino-preview-postgres-test-$$"
export PREVIEW_DB_VOLUME="casino-preview-pgdata-test-$$"
cleanup() {
  if [ "$RUN_INTEGRATION" = "1" ]; then
    "$HARNESS" stop >/dev/null 2>&1 || true
    docker rm -f "$PREVIEW_DB_CONTAINER" >/dev/null 2>&1 || true
    docker volume rm "$PREVIEW_DB_VOLUME" >/dev/null 2>&1 || true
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
set -e
[ "$logs_code" = "2" ] || fail "unknown log target must exit 2"
pass "stopped status, stop idempotency, and failure paths"

# 4. Seed/reset hook contract: env passed, mode forwarded, dataset metadata surfaced, no secret leak.
FAKE_HOOK="$TMP/fake-seed-hook.sh"
cat >"$FAKE_HOOK" <<'HOOK'
#!/usr/bin/env bash
set -euo pipefail
printf '%s\n' "$1" > "$PREVIEW_DIR/seed-mode.txt"
{
  printf 'CASINO_PREVIEW_ENABLED=%s\n' "$CASINO_PREVIEW_ENABLED"
  printf 'SPRING_PROFILES_ACTIVE=%s\n' "$SPRING_PROFILES_ACTIVE"
  printf 'PREVIEW_VERSION=%s\n' "$PREVIEW_VERSION"
  printf 'PREVIEW_METADATA_FILE=%s\n' "$PREVIEW_METADATA_FILE"
  printf 'DB_URL=%s\n' "$DB_URL"
} > "$PREVIEW_DIR/seed-env.txt"
printf '{"datasetVersion":"synthetic-dataset-v1","seededAtUtc":"2026-12-19T00:00:00Z"}\n' > "$PREVIEW_DATASET_METADATA_FILE"
HOOK
chmod +x "$FAKE_HOOK"
PREVIEW_SEED_HOOK="$FAKE_HOOK" "$HARNESS" seed >/dev/null
[ "$(cat "$TEST_PREVIEW_DIR/seed-mode.txt")" = "seed" ] || fail "seed hook receives mode seed"
contains "$(cat "$TEST_PREVIEW_DIR/seed-env.txt")" "CASINO_PREVIEW_ENABLED=true" "hook preview flag"
contains "$(cat "$TEST_PREVIEW_DIR/seed-env.txt")" "SPRING_PROFILES_ACTIVE=dev,preview" "hook preview profile"
contains "$(cat "$TEST_PREVIEW_DIR/seed-env.txt")" "DB_URL=jdbc:postgresql://127.0.0.1:55432/casino" "hook local DB URL"
PREVIEW_SEED_HOOK="$FAKE_HOOK" "$HARNESS" reset >/dev/null
[ "$(cat "$TEST_PREVIEW_DIR/seed-mode.txt")" = "reset" ] || fail "seed hook receives mode reset"
set +e
status_with_dataset="$("$HARNESS" status 2>&1)"
set -e
contains "$status_with_dataset" "dataset: synthetic-dataset-v1" "status surfaces dataset version"
db_secret="$(sed -n 's/^PREVIEW_DB_PASSWORD=//p' "$TEST_PREVIEW_DIR/state/preview.env" | head -n 1)"
if [ -n "$db_secret" ] && printf '%s' "$status_with_dataset" | grep -Fq -- "$db_secret"; then
  fail "status output must not contain generated DB secret"
fi
rm -f "$TEST_PREVIEW_DIR/seed-mode.txt" "$TEST_PREVIEW_DIR/seed-env.txt" "$TEST_PREVIEW_DIR/state/dataset.json"
pass "seed/reset hook contract and dataset metadata"

# 5. Immutable artefact manifest generation, digest verification, and tamper refusal.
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
    if (m.profile !== "dev,preview") throw new Error("profile mismatch");
    if (m.runtime.bindAddress !== "127.0.0.1") throw new Error("bind address must be loopback");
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

# 6. Optional real integration: launch/status/stop/recover idempotency on loopback.
if [ "$RUN_INTEGRATION" = "1" ]; then
  export PREVIEW_DIR="$TMP/integration-preview"
  launch_out="$("$HARNESS" launch 2>&1)" || fail "integration launch failed: $launch_out"
  contains "$launch_out" "preview ready" "launch ready message"
  "$HARNESS" status >/dev/null || fail "status must be healthy after launch"
  second_launch="$("$HARNESS" launch 2>&1)" || fail "second launch failed: $second_launch"
  contains "$second_launch" "preview already running" "launch idempotency"
  "$HARNESS" stop >/dev/null || fail "stop failed"
  second_stop="$("$HARNESS" stop 2>&1)" || fail "second stop failed"
  contains "$second_stop" "preview already stopped" "stop idempotency"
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
