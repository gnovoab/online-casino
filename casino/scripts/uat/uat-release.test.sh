#!/usr/bin/env bash
# Static and logic tests for the uat-release workflow and helper (ai-task-board#240 step 2). No Docker, no network:
# docker is replaced by a stub on PATH (test-only mode). The workflow itself has never run when this lands.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
WF="$ROOT/.github/workflows/uat-release.yml"
LIB="$ROOT/casino/scripts/uat/uat-release.sh"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-release-test.XXXXXX")"; trap 'rm -rf "$tmp"' EXIT
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
expect_fail() { local n="$1"; shift; if ("$@") > "$tmp/o" 2>&1; then fail "$n unexpectedly passed"; fi; pass "$n"; }
expect_ok() { local n="$1"; shift; ("$@") > "$tmp/o" 2>&1 || { cat "$tmp/o" >&2; fail "$n failed"; }; pass "$n"; }
# shellcheck source=uat-release.sh
. "$LIB"
nocomment() { grep -vE '^[[:space:]]*#' "$WF"; }
count() { nocomment | grep -cE "$1" || true; }

# ---- static: workflow shape ----
[ "$(count '^on:')" = 1 ] && nocomment | sed -n '/^on:/,/^permissions:/p' | grep -qE '^  workflow_dispatch:' || fail "workflow_dispatch trigger missing"
[ "$(nocomment | sed -n '/^on:/,/^permissions:/p' | grep -cE '^  [a-z_]+:')" = 1 ] || fail "on: must contain only workflow_dispatch"
pass "workflow_dispatch is the only trigger"
! nocomment | grep -qE 'pull_request_target|workflow_run|schedule:' || fail "forbidden trigger text present"
[ "$(nocomment | sed -n '/^permissions:/,/^[a-z]/p' | grep -cE '^  contents: read$')" = 1 ] || fail "top-level permissions must be contents: read"
pass "top-level permissions contents: read"
for p in 'packages: write' 'id-token: write' 'attestations: write'; do [ "$(count "^      $p\$")" = 1 ] || fail "$p must appear exactly once (publish job)"; done
awk '/^  [a-z-]+:$/{j=$1} /(packages|id-token|attestations): write/{print j}' "$WF" | sort -u | grep -qx 'publish:' || fail "write scopes outside publish"
[ "$(awk '/^  [a-z-]+:$/{j=$1} /(packages|id-token|attestations|contents|actions|checks): write/{print j}' "$WF" | sort -u | wc -l | tr -d ' ')" = 1 ] || fail "write scope in more than one job"
pass "write scopes only in the publish job, each once"
! nocomment | grep -qE 'secrets\.' || fail "no secrets context allowed (built-in token only)"
! nocomment | grep -qiE 'render\.com|neon\.tech|RENDER_|NEON_|deploy[-_ ]?hook|api\.render' || fail "deploy or hosting reference in workflow"
! grep -rq 'CASINO_GUARD_TEST' "$ROOT/.github/workflows" --include='uat-*.yml' || fail "CASINO_GUARD_TEST in a deploy configuration"
pass "no secrets, no Render or Neon, no CASINO_GUARD_TEST"
bad="$(nocomment | grep -E '^\s*-?\s*uses:' | grep -vE 'uses: [A-Za-z0-9._/-]+@[0-9a-f]{40}( |$)' || true)"; [ -z "$bad" ] || fail "action not pinned to a full commit sha: $bad"
pass "every action is pinned to a full commit sha"
# no expression inside a run: block (inputs and github context only reach the shell through env)
runs="$(awk '/^ *run: *\|/{match($0,/^ */); ind=RLENGTH; r=1; next} r{match($0,/^ */); if ($0 !~ /^ *$/ && RLENGTH<=ind) r=0} r && /\$\{\{/{print NR": "$0}' "$WF")"
[ -z "$runs" ] || fail "expression interpolated into a shell block: $runs"
pass "no \${{ }} inside any run block"
[ "$(count '^  group: uat-release$')" = 1 ] && [ "$(count '^  cancel-in-progress: false$')" = 1 ] || fail "concurrency group missing"
[ "$(count '^    environment: uat$')" = 1 ] || fail "publish environment line missing (OPEN item, ADR-008 11.2)"
[ "$(count 'persist-credentials: false')" = "$(count 'actions/checkout@')" ] || fail "every checkout must set persist-credentials: false"
pass "concurrency, single environment line, credentials not persisted"
nocomment | grep -qE 'dry_run' && nocomment | grep -q 'if: \${{ !inputs.dry_run }}' || fail "dry-run gating missing"
pass "dry run gates the publish job"

# ---- logic: input validation, window ----
S=0123456789abcdef0123456789abcdef01234567
expect_ok "sha accepted" validate_sha "$S"
for v in "" abc "${S}0" "$(echo "$S" | tr a-f A-F)" "$(echo "$S" | cut -c1-39)g" "$S;id" "refs/heads/main"; do expect_fail "sha rejected: ${v:0:12}" validate_sha "$v"; done
expect_ok "window open" env UAT_ENABLED=true UAT_EXPIRES_ON=2027-01-05 TODAY=2027-01-05 bash -c ". '$LIB'; window"
expect_fail "window expired" env UAT_ENABLED=true UAT_EXPIRES_ON=2027-01-05 TODAY=2027-01-06 bash -c ". '$LIB'; window"
expect_fail "window kill switch" env UAT_ENABLED=false UAT_EXPIRES_ON=2027-01-05 TODAY=2027-01-01 bash -c ". '$LIB'; window"
expect_fail "window unset fails closed" env -u UAT_ENABLED -u UAT_EXPIRES_ON TODAY=2027-01-01 bash -c ". '$LIB'; window"
expect_fail "window bad date" env UAT_ENABLED=true UAT_EXPIRES_ON=soon TODAY=2027-01-01 bash -c ". '$LIB'; window"

# ---- logic: digest-pin check ----
D="@sha256:$(printf 'a%.0s' $(seq 1 64))"
printf 'FROM node:22%s AS build\nRUN x\nFROM nginx:1%s\nCOPY --from=build /a /b\n' "$D" "$D" > "$tmp/ok.Dockerfile"
expect_ok "pins: two pinned" check_pins "$tmp/ok.Dockerfile" 2
expect_fail "pins: wrong count" check_pins "$tmp/ok.Dockerfile" 3
printf 'FROM eclipse-temurin:21-jdk-alpine AS build\nFROM eclipse-temurin:21-jre-alpine%s AS rb\nFROM rb AS runtime\n' "$D" > "$tmp/bad.Dockerfile"
expect_fail "pins: unpinned external FROM" check_pins "$tmp/bad.Dockerfile" 2
printf 'FROM img%s AS rb\nFROM rb AS a\nFROM --platform=linux/amd64 b%s\n' "$D" "$D" > "$tmp/alias.Dockerfile"
expect_ok "pins: stage alias and --platform" check_pins "$tmp/alias.Dockerfile" 2
printf 'ARG B=x\nFROM ${B}\n' > "$tmp/var.Dockerfile"; expect_fail "pins: variable image" check_pins "$tmp/var.Dockerfile" 1
printf 'FROM x@sha256:abc\n' > "$tmp/short.Dockerfile"; expect_fail "pins: short digest" check_pins "$tmp/short.Dockerfile" 1
expect_ok "pins: real frontend Dockerfile" check_pins "$ROOT/casino/frontend/Dockerfile" 2
if (check_pins "$ROOT/casino/backend/Dockerfile" 2) > /dev/null 2>&1; then echo "INFO: backend Dockerfile is digest-pinned"; else echo "INFO: backend Dockerfile NOT digest-pinned yet (separate prerequisite PR); uat-release refuses until it is"; fi

# ---- logic: CI gate evidence ----
mkrun() { printf '{"workflow_runs":[{"id":%s,"run_number":%s,"run_attempt":1,"head_sha":"%s","event":"%s","head_branch":"main","status":"completed","conclusion":"success"}]}' "$1" "$2" "$3" "$4"; }
mkjobs() { # name:conclusion ...
  local out='{"jobs":[' sep='' i=100 kv; for kv in "$@"; do out="$out$sep{\"id\":$i,\"name\":\"${kv%%:*}\",\"conclusion\":\"${kv##*:}\",\"completed_at\":\"2026-12-21T20:00:00Z\"}"; sep=','; i=$((i+1)); done; echo "$out]}"; }
mkrun 7 3 "$S" push > "$tmp/runs.json"
mkjobs backend:success frontend:success security:success frontend-image:success slot-engine:success > "$tmp/jobs.json"
printf '> Task :test FROM-CACHE\n> Task :pitest FROM-CACHE\n' > "$tmp/cache.log"; printf '> Task :test\n> Task :pitest\n' > "$tmp/fresh.log"
expect_ok "gates: all success" gates "$tmp/runs.json" "$tmp/jobs.json" "$S"
[ "$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" "$tmp/cache.log" | jq -r '.backend_gradle.pitest')" = FROM-CACHE ] || fail "cache replay not recorded"
[ "$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" "$tmp/fresh.log" | jq -r '.backend_gradle.pitest')" = executed ] || fail "executed not recorded"
[ "$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" | jq -r '.backend_gradle.pitest')" = not-recorded ] || fail "missing log not recorded"
[ "$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" | jq '.checks | length')" = 4 ] || fail "evidence must list the four required checks"
pass "gates: pitest and test outcome recorded as evidence, not judged"
mkjobs backend:success frontend:success security:failure frontend-image:success > "$tmp/j2.json"; expect_fail "gates: security failed" gates "$tmp/runs.json" "$tmp/j2.json" "$S"
mkjobs backend:success frontend:success security:success > "$tmp/j3.json"; expect_fail "gates: frontend-image missing" gates "$tmp/runs.json" "$tmp/j3.json" "$S"
mkjobs backend:success backend:success frontend:success security:success frontend-image:success > "$tmp/j4.json"; expect_fail "gates: duplicate job name" gates "$tmp/runs.json" "$tmp/j4.json" "$S"
mkjobs backend:skipped frontend:success security:success frontend-image:success > "$tmp/j5.json"; expect_fail "gates: skipped is not success" gates "$tmp/runs.json" "$tmp/j5.json" "$S"
mkrun 8 4 "$S" pull_request > "$tmp/r2.json"; expect_fail "gates: pull_request run is not accepted" gates "$tmp/r2.json" "$tmp/jobs.json" "$S"
mkrun 9 5 ffffffffffffffffffffffffffffffffffffffff push > "$tmp/r3.json"; expect_fail "gates: other sha" gates "$tmp/r3.json" "$tmp/jobs.json" "$S"
echo '{"workflow_runs":[]}' > "$tmp/r4.json"; expect_fail "gates: no run" gates "$tmp/r4.json" "$tmp/jobs.json" "$S"

# ---- logic: build with a docker stub (test-only mode) ----
mkdir -p "$tmp/bin" "$tmp/out"
cat > "$tmp/bin/docker" <<'STUB'
#!/usr/bin/env bash
echo "$*" >> "$STUB_LOG"
[ "${1:-}" = buildx ] && [ "${2:-}" = imagetools ] && exit "${STUB_INSPECT_RC:-0}"
meta=""; while [ $# -gt 0 ]; do [ "$1" = --metadata-file ] && meta="$2"; shift; done
[ -z "$meta" ] || printf '{"containerimage.digest":"%s"}' "${STUB_DIGEST:-sha256:$(printf 'b%.0s' $(seq 1 64))}" > "$meta"
STUB
chmod +x "$tmp/bin/docker"
run_build() { STUB_LOG="$tmp/log" PATH="$tmp/bin:$PATH" REGISTRY_OWNER=GnovoAB SHA="$S" RUN_ID=42 OUT_DIR="$tmp/out" bash -c ". '$LIB'; build $*"; }
: > "$tmp/log"; expect_ok "build backend push" run_build backend ctx push
grep -q -- "--push" "$tmp/log" && grep -q -- "-t ghcr.io/gnovoab/casino-backend:$S" "$tmp/log" && grep -q -- "--target runtime" "$tmp/log" && ! grep -q -- "--build-arg" "$tmp/log" || fail "backend push args: $(cat "$tmp/log")"
[ "$(cat "$tmp/out/backend.digest")" = "sha256:$(printf 'b%.0s' $(seq 1 64))" ] || fail "digest not captured"
pass "build: push, sha tag, lowercase owner, digest captured from metadata"
: > "$tmp/log"; expect_ok "build frontend local" run_build frontend ctx local
grep -q -- "--load" "$tmp/log" && ! grep -q -- "--push" "$tmp/log" && grep -q "GIT_SHA=$S" "$tmp/log" && ! grep -q "imagetools" "$tmp/log" || fail "local mode must not push or inspect: $(cat "$tmp/log")"
pass "build: local mode never pushes"
expect_fail "build: malformed digest" env STUB_DIGEST=sha256:short bash -c "$(declare -f run_build); tmp='$tmp' LIB='$LIB' S=$S; run_build backend ctx push"
expect_fail "build: digest does not resolve" env STUB_INSPECT_RC=1 bash -c "$(declare -f run_build); tmp='$tmp' LIB='$LIB' S=$S; run_build backend ctx push"

# ---- logic: manifest ----
G="$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" "$tmp/fresh.log" | jq -c .)"
BD="sha256:$(printf 'b%.0s' $(seq 1 64))"; FD="sha256:$(printf 'c%.0s' $(seq 1 64))"
mf() { SHA="$S" RUN_ID=42 RUN_ATTEMPT=1 NOW=2026-12-21T20:00:00Z REGISTRY_OWNER=GnovoAB GATES_JSON="$G" bash -c ". '$LIB'; $*; manifest"; }
out="$(DRY_RUN=false BACKEND_DIGEST=$BD FRONTEND_DIGEST=$FD BACKEND_ATTESTATION=11 FRONTEND_ATTESTATION=12 mf :)"
echo "$out" | jq -e --arg bd "$BD" --arg s "$S" '.schema_version == "1.0" and .dry_run == false and .source.git_sha == $s and .workflow.run_id == 42
  and .images.backend.ref == ("ghcr.io/gnovoab/casino-backend@" + $bd) and .images.frontend.attestation_id == "12" and (.gates.checks | length) == 4
  and has("deploy") and .deploy == null and has("smoke") and has("rollback_target")' > /dev/null || fail "manifest content: $out"
pass "manifest: schema 1.0, digests by ref, gate evidence, reserved deploy fields null"
out="$(DRY_RUN=true mf :)"; echo "$out" | jq -e '.dry_run == true and .images.backend == null and .images.frontend == null' > /dev/null || fail "dry-run manifest"
pass "manifest: dry run has no images"
expect_fail "manifest: publish without digests" env DRY_RUN=false bash -c "$(declare -f mf); S=$S G='$G' LIB='$LIB'; mf :"
echo "ALL PASS"
