#!/usr/bin/env bash
# Self-tests for the local preview launch harness (board #199).
# --no-build: skip real backend/frontend build (syntax, guards, hooks, idempotency only)
# --integration: also launch/status/stop/recover real local preview services (Docker required)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
HARNESS="$PROJECT_ROOT/casino/scripts/preview.sh"
# shellcheck source=scripts/ci/preview-ci-lib.sh
. "$PROJECT_ROOT/scripts/ci/preview-ci-lib.sh"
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
# Build and service logs live under $TMP: print them, redacted, before a failed run deletes them.
show_failure_logs() {
  local env_file
  : >"$TMP/secrets"
  while IFS= read -r env_file; do collect_secrets "$TMP/secrets" "$env_file"; done < <(find "$TMP" -type f -path '*/state/preview.env')
  print_log_tails "$TMP/secrets" "$TMP" 150
}
cleanup() {
  local code=$?
  if [ "$code" != 0 ]; then show_failure_logs >&2 || true; fi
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
[ ! -e "$TEST_PREVIEW_DIR/.lock" ] || fail "mutating command must release lock on exit"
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

# 4b. Real seed hook (board #200): guards fail closed, no secret/credential leakage, hosted config isolation,
# and (when loopback ports can be bound) idempotent seeding against a fake API that enforces compliance.
SEED_HOOK_REAL="$PROJECT_ROOT/casino/scripts/preview-seed.sh"
bash -n "$SEED_HOOK_REAL" || fail "preview-seed.sh syntax"
[ -x "$SEED_HOOK_REAL" ] || fail "preview-seed.sh must be executable"
if grep -nE 'set -[a-zA-Z]*x' "$SEED_HOOK_REAL" >/dev/null; then fail "preview-seed.sh must not enable shell tracing"; fi
if command -v shellcheck >/dev/null 2>&1; then shellcheck -x "$SEED_HOOK_REAL" || fail "shellcheck preview-seed.sh"; else printf 'SKIP: shellcheck not installed\n'; fi
if grep -nE 'psql[^|]*-c[^|]*(INSERT|UPDATE|DELETE)|COPY ' "$SEED_HOOK_REAL" >/dev/null; then fail "seed hook must not write rows with SQL (public API path only)"; fi
if grep -nE 'info ".*(PASSWORD|TOKEN|PEPPER|SECRET)' "$SEED_HOOK_REAL" >/dev/null; then fail "seed hook must not log credential variables"; fi
demo_password="$(sed -n "s/^DEMO_PASSWORD='\([^']*\)'.*/\1/p" "$SEED_HOOK_REAL")"
[ -n "$demo_password" ] || fail "could not read demo password constant"
contains "$(cat "$PROJECT_ROOT/casino/preview/README.md")" "$demo_password" "demo credentials documented as local-only"
for hosted in "$PROJECT_ROOT/.github" "$PROJECT_ROOT/casino/scripts/uat" "$PROJECT_ROOT/casino/backend/src/main/resources/application-uat.yml" \
  "$PROJECT_ROOT/casino/adr-008-hosted-uat-topology.md" "$PROJECT_ROOT/casino/docker-compose.yml"; do
  [ -e "$hosted" ] || fail "hosted/UAT isolation check cannot run: listed path is missing ($hosted)"
  set +e; grep -rFq -e "$demo_password" -e "preview-seed" "$hosted"; grep_rc=$?; set -e
  [ "$grep_rc" = "1" ] || fail "hosted/UAT config must not reference the preview demo credentials or seed hook, or the search failed (rc=$grep_rc, $hosted)"
done
# Whole-repo allowlist: the demo credential may appear only in the hook itself and the preview README.
set +e
leaked="$(git -C "$PROJECT_ROOT" grep -lF -e "$demo_password" -- . ':!casino/scripts/preview-seed.sh' ':!casino/preview/README.md')"; git_rc=$?
set -e
[ "$git_rc" = "1" ] || fail "demo credential found outside the hook and preview README, or git grep failed (rc=$git_rc): $leaked"

SEED_DIR="$TMP/seedtest"
mkdir -p "$SEED_DIR/state"; chmod 700 "$SEED_DIR" "$SEED_DIR/state"
seed_env() {
  env -i PATH="$PATH" HOME="$HOME" CASINO_PREVIEW_ENABLED=true CASINO_PREVIEW_LOCAL_ONLY=true SPRING_PROFILES_ACTIVE=preview \
    PREVIEW_DIR="$SEED_DIR" PREVIEW_DATASET_METADATA_FILE="$SEED_DIR/state/dataset.json" PREVIEW_API_URL=http://127.0.0.1:18080 \
    PREVIEW_WEB_URL=http://127.0.0.1:14173 DB_URL=jdbc:postgresql://127.0.0.1:55432/casino "$@"
}
expect_refusal() { # label expected-substring env-assignments...
  local label="$1" needle="$2" out code; shift 2
  set +e; out="$(seed_env "$@" "$SEED_HOOK_REAL" seed 2>&1)"; code=$?; set -e
  [ "$code" = "2" ] || fail "seed hook must refuse $label with exit 2 (got $code)"
  contains "$out" "$needle" "seed hook refusal message for $label"
  [ ! -f "$SEED_DIR/state/dataset.json" ] || fail "refused seed must not write dataset metadata ($label)"
}
expect_refusal "preview flag off" "CASINO_PREVIEW_ENABLED" CASINO_PREVIEW_ENABLED=false
expect_refusal "local-only flag off" "CASINO_PREVIEW_LOCAL_ONLY" CASINO_PREVIEW_LOCAL_ONLY=false
expect_refusal "dev profile" "profile must be exactly" SPRING_PROFILES_ACTIVE=dev
expect_refusal "combined profile" "profile must be exactly" SPRING_PROFILES_ACTIVE=preview,dev
expect_refusal "uat profile" "profile must be exactly" SPRING_PROFILES_ACTIVE=uat
# Datasource check is independent of the local-only flag, which stays true in every case below.
expect_refusal "remote datasource" "not the loopback preview database" DB_URL=jdbc:postgresql://ep-demo-123.aws.neon.tech/casino?sslmode=verify-full
expect_refusal "other loopback port" "not the loopback preview database" DB_URL=jdbc:postgresql://127.0.0.1:5432/casino
expect_refusal "localhost alias" "not the loopback preview database" DB_URL=jdbc:postgresql://localhost:55432/casino
expect_refusal "userinfo in datasource" "not the loopback preview database" DB_URL=jdbc:postgresql://evil@127.0.0.1:55432/casino
expect_refusal "remote API" "not the loopback preview API" PREVIEW_API_URL=https://uat.example.com
expect_refusal "ambient JWT key" "ambient JWT key material" JWT_PRIVATE_KEY_PEM=x
expect_refusal "dataset path outside state" "dataset metadata path" PREVIEW_DATASET_METADATA_FILE="$TMP/elsewhere.json"
set +e; usage_out="$(seed_env "$SEED_HOOK_REAL" bogus 2>&1)"; usage_code=$?; set -e
[ "$usage_code" = "2" ] || fail "seed hook unknown mode must exit 2"
contains "$usage_out" "usage:" "seed hook usage"
set +e; env -i PATH="$PATH" "$SEED_HOOK_REAL" seed >/dev/null 2>&1; bare_code=$?; set -e
[ "$bare_code" = "2" ] || fail "seed hook without harness environment must exit 2 (got $bare_code)"
pass "seed hook guards fail closed (flags, profile, loopback datasource, API URL, JWT, paths) and hosted isolation"

FAKE_API="$TMP/fake-api.js"
cat >"$FAKE_API" <<'JS'
const http = require("http"), net = require("net");
let players = new Map(), registerAttempts = 0, limit429 = 0, failWithdrawals = false;
const send = (res, code, obj) => { res.writeHead(code, { "content-type": "application/json" }); res.end(JSON.stringify(obj ?? {})); };
http.createServer((req, res) => {
  let raw = ""; req.on("data", (c) => (raw += c)); req.on("end", () => {
    const body = raw ? JSON.parse(raw) : {}, url = new URL(req.url, "http://x");
    const auth = (req.headers.authorization || "").replace("Bearer tok-", "");
    const p = players.get(auth);
    if (url.pathname === "/actuator/health") return send(res, 200, { status: "UP" });
    if (url.pathname === "/__control") {
      if (url.searchParams.get("limit429")) limit429 = Number(url.searchParams.get("limit429"));
      if (url.searchParams.get("failWithdrawals")) failWithdrawals = url.searchParams.get("failWithdrawals") === "1";
      if (url.searchParams.get("clear")) players = new Map();
      return send(res, 200, {});
    }
    if (url.pathname === "/__stats") return send(res, 200, { players: players.size, registerAttempts, ledger: Object.fromEntries([...players].map(([k, v]) => [k, v.ledger.length])), balances: Object.fromEntries([...players].map(([k, v]) => [k, v.balance.toFixed(2)])), excluded: [...players].filter(([, v]) => v.excluded).map(([k]) => k) });
    if (url.pathname === "/v1/auth/register") {
      if (limit429 > 0) { limit429--; return send(res, 429); }
      registerAttempts++;
      if (String(body.email).startsWith("gamstop-excluded")) return send(res, 403, { errorCode: "GAMSTOP_EXCLUDED" });
      if (new Date(body.dateOfBirth) > new Date(Date.now() - 18 * 365.25 * 864e5)) return send(res, 422, { errorCode: "UNDERAGE_APPLICANT" });
      if (players.has(body.username)) return send(res, 409);
      players.set(body.username, { pw: body.password, balance: 0, ledger: [], keys: new Set(), excluded: false });
      return send(res, 201);
    }
    if (url.pathname === "/v1/auth/login") {
      const q = players.get(body.identifier);
      if (!q || q.pw !== body.password) return send(res, 401);
      if (q.excluded) return send(res, 403);
      return send(res, 200, { accessToken: "tok-" + body.identifier, tokenType: "Bearer" });
    }
    if (!p) return send(res, 401);
    if (url.pathname === "/v1/wallets/me/transactions") return send(res, 200, { items: [], totalItems: p.ledger.length });
    const m = url.pathname.match(/^\/v1\/wallets\/me\/(deposits|withdrawals)$/);
    if (m) {
      if (failWithdrawals && m[1] === "withdrawals") return send(res, 500);
      const key = req.headers["idempotency-key"] || "";
      if (key.length < 8) return send(res, 400);
      if (!p.keys.has(key)) { p.keys.add(key); p.ledger.push(m[1]); p.balance += (m[1] === "deposits" ? 1 : -1) * Number(body.amount); }
      return send(res, 200, {});
    }
    if (url.pathname === "/v1/players/me/self-exclusions") {
      if (body.currentPassword !== p.pw) return send(res, 401);
      p.excluded = true; return send(res, 201, {});
    }
    send(res, 404);
  });
}).listen(18080, "127.0.0.1");
net.createServer((s) => s.end()).listen(55432, "127.0.0.1");
JS

# Fake docker for the reset tests: behaviour is driven by FAKE_DOCKER_* variables, truncations are logged.
FAKE_DOCKER_DIR="$TMP/fake-docker-bin"; mkdir -p "$FAKE_DOCKER_DIR"
cat >"$FAKE_DOCKER_DIR/docker" <<'FAKEDOCKER'
#!/usr/bin/env bash
args="$*"
case "$1" in
  inspect)
    case "$args" in
      *'"casino.preview.instance"'*) printf '%s' "${FAKE_DOCKER_INSTANCE:-}" ;;
      *'"casino.preview"'*) printf '%s' "${FAKE_DOCKER_LABEL:-}" ;;
      *State.Running*) printf '%s' "${FAKE_DOCKER_RUNNING:-true}" ;;
    esac ;;
  exec)
    case "$args" in
      *pg_tables*) [ "${FAKE_DOCKER_QUERY_FAIL:-0}" = "1" ] && exit 1; printf '%b' "${FAKE_DOCKER_TABLES:-}" ;;
      *TRUNCATE*) printf '%s\n' "$args" >>"$FAKE_DOCKER_LOG"; exit "${FAKE_DOCKER_TRUNC_RC:-0}" ;;
    esac ;;
esac
exit 0
FAKEDOCKER
chmod +x "$FAKE_DOCKER_DIR/docker"

in_ci() { [ -n "${CI:-}" ] || [ -n "${GITHUB_ACTIONS:-}" ]; }
e2e_unavailable() { # reason
  if in_ci; then fail "end-to-end seed test cannot run in CI: $1"; fi
  printf 'SKIP (NOT RUN, local only): %s; end-to-end seed test not run\n' "$1"
}
stats() { curl -q --noproxy '*' -fsS --max-time 5 http://127.0.0.1:18080/__stats; }
control() { curl -q --noproxy '*' -fsS --max-time 5 -o /dev/null "http://127.0.0.1:18080/__control?$1"; }
no_seed_leftovers() { [ -z "$(find "$SEED_DIR/state" -mindepth 1 -maxdepth 1 \( -name '.seed.*' -o -name '.dataset.*' \))" ]; }

if ! command -v node >/dev/null 2>&1; then
  e2e_unavailable "node is missing"
elif ! command -v lsof >/dev/null 2>&1; then
  e2e_unavailable "lsof is missing (the hook requires it)"
elif lsof -nP -iTCP:18080 -iTCP:55432 -sTCP:LISTEN >/dev/null 2>&1; then
  e2e_unavailable "loopback ports 18080/55432 are busy"
else
  # Unhealthy backend: nothing listens on 18080 yet, so the hook must exit 1 and write nothing.
  set +e; down_out="$(seed_env "$SEED_HOOK_REAL" seed 2>&1)"; down_code=$?; set -e
  [ "$down_code" = "1" ] || fail "seed with the backend down must exit 1 (got $down_code)"
  contains "$down_out" "not healthy" "unhealthy backend refusal"
  [ ! -f "$SEED_DIR/state/dataset.json" ] || fail "unhealthy backend must not write dataset metadata"

  node "$FAKE_API" >"$TMP/fake-api.log" 2>&1 &
  FAKE_API_PID=$!
  mkdir -p "$SEED_DIR/run"; printf '%s\n' "$FAKE_API_PID" >"$SEED_DIR/run/backend.pid"
  for _ in $(seq 1 50); do curl -q --noproxy '*' -fsS --max-time 1 -o /dev/null http://127.0.0.1:18080/actuator/health 2>/dev/null && break; sleep 0.1; done
  if kill -0 "$FAKE_API_PID" 2>/dev/null && curl -q --noproxy '*' -fsS --max-time 1 -o /dev/null http://127.0.0.1:18080/actuator/health 2>/dev/null; then
    stop_fake() { kill "$FAKE_API_PID" 2>/dev/null || true; wait "$FAKE_API_PID" 2>/dev/null || true; }
    # Pid file that does not match the listener: refuse before any write.
    printf '%s\n' "999999" >"$SEED_DIR/run/backend.pid"
    set +e; pid_out="$(seed_env "$SEED_HOOK_REAL" seed 2>&1)"; pid_code=$?; set -e
    [ "$pid_code" = "1" ] || { stop_fake; fail "seed must refuse when the listener is not the recorded backend (got $pid_code)"; }
    contains "$pid_out" "not the preview backend" "listener identity refusal"
    [ "$(stats | sed -n 's/.*"players":\([0-9]*\).*/\1/p')" = "0" ] || { stop_fake; fail "no player may be written before the listener check passes"; }
    printf '%s\n' "$FAKE_API_PID" >"$SEED_DIR/run/backend.pid"

    # Failure path: API fails part-way (withdrawal for preview_history), then a re-run sees a partly seeded wallet.
    control "failWithdrawals=1"
    set +e; part_out="$(seed_env PREVIEW_SEED_RATE_LIMIT_SLEEP=0 "$SEED_HOOK_REAL" seed 2>&1)"; part_code=$?; set -e
    [ "$part_code" = "1" ] || { stop_fake; fail "seed with the API failing part-way must exit 1 (got $part_code)"; }
    [ ! -f "$SEED_DIR/state/dataset.json" ] || { stop_fake; fail "failed seed must not write dataset metadata"; }
    no_seed_leftovers || { stop_fake; fail "failed seed must remove its work directory and temp files"; }
    control "failWithdrawals=0"
    set +e; partial_out="$(seed_env PREVIEW_SEED_RATE_LIMIT_SLEEP=0 "$SEED_HOOK_REAL" seed 2>&1)"; partial_code=$?; set -e
    [ "$partial_code" = "1" ] || { stop_fake; fail "partly seeded wallet must stop the hook with exit 1 (got $partial_code)"; }
    contains "$partial_out" "partly seeded" "partly seeded wallet message"
    contains "$partial_out" "reset" "partly seeded wallet tells the owner to reset"
    [ ! -f "$SEED_DIR/state/dataset.json" ] || { stop_fake; fail "partly seeded wallet must not be reported as seeded"; }
    no_seed_leftovers || { stop_fake; fail "work directory and temp files must be removed after the partial-wallet refusal"; }

    # Stand-in for a successful reset (the fake API holds the state), then a clean seed with two injected 429s.
    control "clear=1"; control "limit429=2"
    first_seed="$(seed_env PREVIEW_SEED_RATE_LIMIT_SLEEP=0 "$SEED_HOOK_REAL" seed 2>&1)" || { stop_fake; fail "seed against fake API failed: $first_seed"; }
    contains "$first_seed" "rate limited; waiting 0s (retry 1/6)" "429 is retried"
    contains "$first_seed" "retry 2/6" "429 is retried twice"
    stats1="$(stats)"
    seed_env PREVIEW_SEED_RATE_LIMIT_SLEEP=0 "$SEED_HOOK_REAL" seed >"$TMP/second-seed.out" 2>&1 || { stop_fake; fail "second seed failed: $(cat "$TMP/second-seed.out")"; }
    stats2="$(stats)"
    contains "$stats1" '"players":3' "seed creates exactly three demo players (probes create none)"
    contains "$stats1" '"excluded":["preview_excluded"]' "one demo player is self-excluded"
    contains "$stats1" '"preview_fresh":1' "fresh player has one ledger entry"
    contains "$stats1" '"preview_history":4' "history player has four ledger entries"
    contains "$stats1" '"preview_excluded":1' "excluded player has one ledger entry"
    contains "$stats1" '"preview_fresh":"500.00"' "preview_fresh balance"
    contains "$stats1" '"preview_history":"1205.50"' "preview_history balance"
    contains "$stats1" '"preview_excluded":"300.00"' "preview_excluded balance"
    [ "$(printf '%s' "$stats1" | sed 's/"registerAttempts":[0-9]*,//')" = "$(printf '%s' "$stats2" | sed 's/"registerAttempts":[0-9]*,//')" ] \
      || { stop_fake; fail "seed must be idempotent (state changed on second run: $stats1 vs $stats2)"; }
    contains "$(cat "$SEED_DIR/state/dataset.json")" '"datasetVersion":"preview-demo-v1"' "dataset.json written"
    [ "$(file_mode "$SEED_DIR/state/dataset.json")" = "600" ] || { stop_fake; fail "dataset.json must be mode 600"; }
    if printf '%s\n%s' "$first_seed" "$(cat "$TMP/second-seed.out")" | grep -Fq -e "$demo_password" -e 'tok-'; then stop_fake; fail "seed output must not print credentials or tokens"; fi
    if grep -rFq -e "$demo_password" "$SEED_DIR" 2>/dev/null; then stop_fake; fail "demo password must not be written to preview state"; fi
    no_seed_leftovers || { stop_fake; fail "seed work directory and temp files must be removed"; }
    pass "seed hook against fake API: probes with error codes, 429 retry, balances, idempotent re-run, partial-failure and partial-wallet refusal, unhealthy backend, listener identity"

    # Reset with a fake docker on PATH (the fake API stays up so the hook's health and listener checks pass).
    export FAKE_DOCKER_LOG="$TMP/fake-docker.log"; : >"$FAKE_DOCKER_LOG"
    SEED_INSTANCE="$(instance_id_for "$SEED_DIR")"
    reset_run() { seed_env PATH="$FAKE_DOCKER_DIR:$PATH" FAKE_DOCKER_LOG="$FAKE_DOCKER_LOG" "$@" "$SEED_HOOK_REAL" reset 2>&1; }
    reset_expect() { # label expected-exit expected-substring env...
      local label="$1" want="$2" needle="$3" out code; shift 3
      set +e; out="$(reset_run "$@")"; code=$?; set -e
      [ "$code" = "$want" ] || { stop_fake; fail "reset ($label) must exit $want (got $code): $out"; }
      contains "$out" "$needle" "reset ($label)"
    }
    reset_ok_env=(FAKE_DOCKER_LABEL=true FAKE_DOCKER_INSTANCE="$SEED_INSTANCE" FAKE_DOCKER_RUNNING=true FAKE_DOCKER_TABLES='public.players\npublic.wallets\n')
    reset_expect "wrong label" 1 "not labelled" FAKE_DOCKER_LABEL=false FAKE_DOCKER_INSTANCE="$SEED_INSTANCE" FAKE_DOCKER_RUNNING=true FAKE_DOCKER_TABLES='public.players\n'
    reset_expect "other instance" 1 "another preview instance" FAKE_DOCKER_LABEL=true FAKE_DOCKER_INSTANCE=0000000000000000 FAKE_DOCKER_RUNNING=true FAKE_DOCKER_TABLES='public.players\n'
    reset_expect "not running" 1 "not running" FAKE_DOCKER_LABEL=true FAKE_DOCKER_INSTANCE="$SEED_INSTANCE" FAKE_DOCKER_RUNNING=false FAKE_DOCKER_TABLES='public.players\n'
    reset_expect "query failure" 1 "listing preview tables failed" "${reset_ok_env[@]}" FAKE_DOCKER_QUERY_FAIL=1
    reset_expect "empty table list" 1 "no application tables found" FAKE_DOCKER_LABEL=true FAKE_DOCKER_INSTANCE="$SEED_INSTANCE" FAKE_DOCKER_RUNNING=true FAKE_DOCKER_TABLES=''
    reset_expect "unexpected table name" 1 "unexpected table name" FAKE_DOCKER_LABEL=true FAKE_DOCKER_INSTANCE="$SEED_INSTANCE" FAKE_DOCKER_RUNNING=true FAKE_DOCKER_TABLES='public.players\npublic."Bad;Name"\n'
    [ ! -s "$FAKE_DOCKER_LOG" ] || { stop_fake; fail "no TRUNCATE may run in any refusal case: $(cat "$FAKE_DOCKER_LOG")"; }
    [ -f "$SEED_DIR/state/dataset.json" ] || { stop_fake; fail "refused resets must keep dataset metadata"; }
    reset_expect "success" 0 "wiped" "${reset_ok_env[@]}"
    contains "$(cat "$FAKE_DOCKER_LOG")" "TRUNCATE TABLE public.players, public.wallets RESTART IDENTITY CASCADE" "truncate statement lists exactly the listed tables"
    [ ! -f "$SEED_DIR/state/dataset.json" ] || { stop_fake; fail "successful reset must delete dataset metadata"; }
    no_seed_leftovers || { stop_fake; fail "reset must remove its work directory"; }
    stop_fake
    pass "reset hook with fake docker: label, instance and running refusals; query failure, empty and unexpected lists fail closed; success truncates only listed tables"
  else
    kill "$FAKE_API_PID" 2>/dev/null || true
    e2e_unavailable "fake API could not bind loopback ports or did not become healthy"
  fi
fi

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
    owned-resources)
      case "$tpl" in *instance*) printf '%s' "$inst" ;; *) printf 'true' ;; esac ;;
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
    case "$mode" in unlabelled-container|cross-instance-container|owned-container-unlabelled-volume|owned-resources) exit 0 ;; *) exit 1 ;; esac
    ;;
  volume)
    if [ "${2:-}" = "inspect" ]; then
      if [ "${3:-}" = "--format" ]; then label_value "${4:-}" volume; exit 0; fi
      case "$mode" in unlabelled-volume|owned-container-unlabelled-volume|owned-resources) exit 0 ;; *) exit 1 ;; esac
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

# Recover preflights secret file mode before any stop/remove mutation.
SECRET_ORDER_DIR="$TMP/recover-secret-mode-preview"
( umask 077; mkdir -p "$SECRET_ORDER_DIR/state" )
chmod 700 "$SECRET_ORDER_DIR" "$SECRET_ORDER_DIR/state"
printf 'PREVIEW_DB_PASSWORD=local-test\nIDENTITY_HASH_PEPPER=local-test\n' >"$SECRET_ORDER_DIR/state/preview.env"
chmod 644 "$SECRET_ORDER_DIR/state/preview.env"
SECRET_ORDER_LOG="$TMP/recover-secret-order.log"
set +e
secret_order_out="$(PATH="$FAKE_PATH" FAKE_DOCKER_MODE=owned-resources \
  FAKE_INSTANCE_ID="$(instance_id_for "$SECRET_ORDER_DIR")" FAKE_DOCKER_LOG="$SECRET_ORDER_LOG" \
  PREVIEW_DIR="$SECRET_ORDER_DIR" "$HARNESS" recover 2>&1)"
secret_order_code=$?
set -e
[ "$secret_order_code" = "5" ] || fail "recover loose secret mode must exit 5 (got $secret_order_code): $secret_order_out"
contains "$secret_order_out" "must be mode 600; refusing recovery" "recover preflights secret mode"
if grep -Eq '(^| )(stop|rm)( |$)' "$SECRET_ORDER_LOG"; then fail "recover must not stop/remove before secret-mode preflight: $(cat "$SECRET_ORDER_LOG")"; fi

# Exclusive lock: live/unknown/other-user owners refuse; stale lock recovers; release is ownership-safe.
LOCK_PREVIEW="$TMP/lock-preview"
( umask 077; mkdir -p "$LOCK_PREVIEW" )
chmod 700 "$LOCK_PREVIEW"
printf '%s:%s\n' "$$" "$(id -u)" >"$LOCK_PREVIEW/.lock"
chmod 600 "$LOCK_PREVIEW/.lock"
set +e
lock_out="$(PREVIEW_DIR="$LOCK_PREVIEW" "$HARNESS" stop 2>&1)"
lock_code=$?
set -e
[ "$lock_code" = "1" ] || fail "concurrent mutating command must exit 1 (got $lock_code): $lock_out"
contains "$lock_out" "another preview command is running" "lock contention message"
[ -f "$LOCK_PREVIEW/.lock" ] || fail "live lock must be preserved on contention"
for content in "" "abc" "not-a-lock" "1:999999"; do
  UNKNOWN_DIR="$TMP/lock-unknown-$RANDOM"
  ( umask 077; mkdir -p "$UNKNOWN_DIR" )
  chmod 700 "$UNKNOWN_DIR"
  printf '%s' "$content" >"$UNKNOWN_DIR/.lock"
  chmod 600 "$UNKNOWN_DIR/.lock"
  set +e
  unknown_out="$(PREVIEW_DIR="$UNKNOWN_DIR" "$HARNESS" stop 2>&1)"
  unknown_code=$?
  set -e
  [ "$unknown_code" = "1" ] || fail "unknown/foreign lock '$content' must exit 1 (got $unknown_code): $unknown_out"
  if [ "$content" = "1:999999" ]; then
    contains "$unknown_out" "owned by another user" "foreign-owner lock refusal"
  else
    contains "$unknown_out" "unknown or unreadable owner" "owner-less lock refusal"
  fi
  [ -f "$UNKNOWN_DIR/.lock" ] || fail "unknown lock '$content' must not be auto-removed"
  rm -rf "$UNKNOWN_DIR"
done
printf '999999:%s\n' "$(id -u)" >"$LOCK_PREVIEW/.lock"
stale_lock_out="$(PREVIEW_DIR="$LOCK_PREVIEW" "$HARNESS" stop 2>&1)" || fail "stale lock should be recovered: $stale_lock_out"
contains "$stale_lock_out" "preview already stopped" "stale lock recovered stop"
[ ! -e "$LOCK_PREVIEW/.lock" ] || fail "lock file must be removed after command"

# Two contenders racing on a pre-created stale lock: exactly one proceeds, hook runs once.
RACE_DIR="$TMP/lock-race-preview"
( umask 077; mkdir -p "$RACE_DIR" )
chmod 700 "$RACE_DIR"
printf '999999:%s\n' "$(id -u)" >"$RACE_DIR/.lock"
chmod 600 "$RACE_DIR/.lock"
RACE_HOOK="$TMP/race-seed-hook.sh"
cat >"$RACE_HOOK" <<'HOOK'
#!/usr/bin/env bash
set -euo pipefail
printf 'ran\n' >> "$PREVIEW_DIR/race-hook.log"
for _ in $(seq 1 30); do
  [ ! -f "$PREVIEW_DIR/race-release" ] || exit 0
  sleep 1
done
exit 1
HOOK
chmod +x "$RACE_HOOK"
( PREVIEW_SEED_HOOK="$RACE_HOOK" PREVIEW_DIR="$RACE_DIR" "$HARNESS" seed >"$TMP/race1.out" 2>&1; echo $? >"$TMP/race1.code" ) &
RACE_PID1=$!
( PREVIEW_SEED_HOOK="$RACE_HOOK" PREVIEW_DIR="$RACE_DIR" "$HARNESS" seed >"$TMP/race2.out" 2>&1; echo $? >"$TMP/race2.code" ) &
RACE_PID2=$!
for _ in $(seq 1 20); do [ -f "$RACE_DIR/race-hook.log" ] && break; sleep 1; done
[ -f "$RACE_DIR/race-hook.log" ] || fail "stale lock race winner did not enter hook"
sleep 1
touch "$RACE_DIR/race-release"
wait "$RACE_PID1" "$RACE_PID2" || true
race_code1="$(cat "$TMP/race1.code" 2>/dev/null || echo missing)"
race_code2="$(cat "$TMP/race2.code" 2>/dev/null || echo missing)"
if [ "$race_code1" = "0" ] && [ "$race_code2" = "0" ]; then fail "two contenders both acquired stale lock"; fi
if [ "$race_code1" != "0" ] && [ "$race_code2" != "0" ]; then fail "neither stale-lock contender proceeded ($race_code1/$race_code2)"; fi
[ "$(wc -l < "$RACE_DIR/race-hook.log" | tr -d ' ')" = "1" ] || fail "stale lock race ran hook more than once"
if [ "$race_code1" = "0" ]; then race_loser_out="$(cat "$TMP/race2.out")"; else race_loser_out="$(cat "$TMP/race1.out")"; fi
contains "$race_loser_out" "preview" "stale-lock race loser gets actionable lock refusal"
[ ! -e "$RACE_DIR/.lock" ] || fail "lock file must be absent after race winner exits"

# Port-conflict preflight fails before build/docker mutation.
set +e
port_out="$(PATH="$FAKE_PATH" FAKE_LSOF_BUSY=1 FAKE_DOCKER_MODE=no-resources \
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
  # Partial-stack relaunch: backend dies while preview Postgres/frontend remain; launch must reuse own DB.
  backend_pid="$(tr -d '[:space:]' < "$PREVIEW_DIR/run/backend.pid")"
  old_frontend_pid="$(tr -d '[:space:]' < "$PREVIEW_DIR/run/frontend.pid")"
  kill -TERM "$backend_pid" 2>/dev/null || true
  for _ in $(seq 1 20); do kill -0 "$backend_pid" 2>/dev/null || break; sleep 1; done
  if kill -0 "$backend_pid" 2>/dev/null; then kill -KILL "$backend_pid" 2>/dev/null || true; fi
  partial_launch_out="$("$HARNESS" launch 2>&1)" || fail "partial-stack relaunch failed: $partial_launch_out"
  contains "$partial_launch_out" "preview ready" "partial-stack relaunch ready"
  "$HARNESS" status >/dev/null || fail "status must be healthy after partial-stack relaunch"
  new_frontend_pid="$(tr -d '[:space:]' < "$PREVIEW_DIR/run/frontend.pid")"
  [ "$new_frontend_pid" != "$old_frontend_pid" ] || fail "partial-stack relaunch must restart surviving frontend"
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
