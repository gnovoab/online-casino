#!/usr/bin/env bash
# Offline tests for the uat-rollback workflow and helper (ai-task-board#240 step 3, #317). No network, no Docker, no credential:
# gh, docker and curl are stubs on PATH driven by files in $tmp/s. The workflow itself has never run when this lands.
# Needs casino/scripts/uat/uat-deploy.sh (on main since PR #121): the verify_release / render_deploy behaviour is tested there, here only the reuse and the rollback parts.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
WF="$ROOT/.github/workflows/uat-rollback.yml"; LIB="$ROOT/casino/scripts/uat/uat-rollback.sh"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-rollback-test.XXXXXX")"; trap 'rm -rf "$tmp"' EXIT
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
BD="sha256:$(printf 'b%.0s' $(seq 64))"; FD="sha256:$(printf 'f%.0s' $(seq 64))"; SHA="$(printf 'a%.0s' $(seq 40))"; RID=4242
HOOKB='https://api.render.com/deploy/srv-abc123?key=SECRETKEYB'; HOOKF='https://api.render.com/deploy/srv-def456?key=SECRETKEYF'
NC="$(grep -vE '^[[:space:]]*#' "$WF")"
has() { grep -qE -- "$1" <<< "$NC"; }
job() { awk -v j="$1" '$0 == "  " j ":" {p = 1; next} p && /^  [a-z-]+:$/ {p = 0} p' <<< "$NC"; }

# ---- static: workflow shape ----
onblock="$(sed -n '/^on:/,/^permissions:/p' <<< "$NC")"
[ "$(grep -cE '^  [a-z_]+:' <<< "$onblock")" = 1 ] && grep -qE '^  workflow_dispatch:' <<< "$onblock" || fail "workflow_dispatch must be the only trigger"
! has 'pull_request|workflow_run|schedule:|push:|workflow_call' || fail "forbidden trigger text"
grep -qE 'default: true' <<< "$onblock" || fail "dry_run must default to true"
pass "workflow_dispatch only, dry_run defaults to true"
bad="$(grep -E '^\s*-?\s*uses:' <<< "$NC" | grep -vE 'uses: actions/[a-z-]+@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' || true)"; [ -z "$bad" ] || fail "action not first-party sha-pinned: $bad"
pass "every action is first-party and pinned to a full sha with a version comment"
runs="$(awk '/^ *(- )?run: *[|>]/{match($0,/^ */); ind=RLENGTH; r=1; next} r{match($0,/^ */); if ($0 !~ /^ *$/ && RLENGTH<=ind) r=0} r && /\$\{\{/{print NR": "$0}' <<< "$NC")"
[ -z "$runs" ] || fail "expression inside a run block: $runs"
! has '^ *(- )?run: .*\$\{\{' || fail "expression inside a one-line run"
pass "no expression expansion inside run steps"
! grep -riq 'CASINO_GUARD_TEST' "$ROOT/.github" || fail "CASINO_GUARD_TEST under .github"
for j in verify rollback; do
  [ "$(job "$j" | grep -cE '^        run: \|' || true)" -ge 1 ] || fail "$j has no run step"
  want=1; [ "$j" = rollback ] && want=2
  [ "$(job "$j" | grep -cE '^          guard$' || true)" = "$want" ] || fail "$j must call guard as its own line in each run step ($want)"
  job "$j" | grep -q 'set -euo pipefail' || fail "$j must set -euo pipefail"
  ! job "$j" | grep -qE 'continue-on-error' || fail "$j: continue-on-error"
done
[ "$(grep -c 'guard$' <<< "$NC")" = 3 ] || fail "guard must run in every run step (3)"
pass "guard runs in every job, fail-closed shell options, no continue-on-error"
job verify | grep -qE '^    environment:' && fail "verify (dry run path) must use no environment"
job rollback | grep -qE '^    environment: uat$' || fail "rollback must use environment uat"
! has 'uat-release$|uat-data|environment: uat-' || fail "wrong environment named"
job rollback | grep -qE '^    if: \$\{\{ !inputs.dry_run \}\}$' || fail "rollback must be skipped on dry run"
[ "$(grep -c 'secrets\.' <<< "$NC")" = 2 ] && ! job verify | grep -q 'secrets\.' || fail "secrets only in the rollback job (two hooks)"
stepA="$(job rollback | awk '/- name: Guard again and trigger/{exit} {print}')"
! grep -qE 'secrets\.|HOOK' <<< "$stepA" || fail "step A (guard + verify) must hold no hook secret"
job rollback | awk '/- name: Guard again and trigger/{p=1} p' | grep -q '^          require_hooks$' || fail "step B must call require_hooks"
for j in verify rollback; do job "$j" | grep -q '^          select_target$' || fail "$j must select the target (select_target)"; done
! has 'secrets: inherit|neon|NEON_|api\.render|packages:' || fail "unexpected hosting or packages reference in workflow"
pass "uat environment and secrets only in rollback step B; verify step and dry run have none"
grep -q '^  group: uat-hosted-ops$' <<< "$NC" && grep -q 'cancel-in-progress: false' <<< "$NC" || fail "serialized concurrency without cancel"
[ "$(grep -c ': write$' <<< "$NC")" = 0 ] || fail "no write scope expected"
pass "single serialized concurrency group, no cancel, no write scope"
! grep -qE 'docker (login|push|build)|buildx build|imagetools create|--tag|migrat|flyway' "$LIB" || fail "rollback helper must not log in, push, tag, rebuild or touch the database"
grep -q 'uat-deploy.sh' "$LIB" && ! grep -qE '^(verify_release|render_deploy|require_hooks|validate_inputs)\(\)' "$LIB" || fail "deploy helpers must be reused, not copied"
pass "no login, push, tag, rebuild or migration in the helper; deploy helpers reused"

# ---- stubs ----
mkdir -p "$tmp/bin" "$tmp/s"
cat > "$tmp/bin/gh" <<'STUB'
#!/usr/bin/env bash
S="$(dirname "$0")/../s"; echo "gh $*" >> "$S/calls"
case "$1 $2" in
  "attestation verify")
    [ ! -e "$S/att-fail" ] || { echo "verification failed: no matching attestation" >&2; exit 1; }
    for f in "$@"; do case "$f" in *casino-backend@*) n=backend;; *casino-frontend@*) n=frontend;; esac; done
    cat "$S/att-$n.json" ;;
  "run download") while [ $# -gt 0 ]; do case "$1" in --name) nm="$2";; --dir) d="$2";; esac; shift; done
    case "$nm" in
      uat-release-manifest) [ ! -e "$S/man-fail" ] || exit 1; mkdir -p "$d"; cp "$S/manifest.json" "$d/manifest.json" ;;
      uat-deploy-record) [ ! -e "$S/rec-fail" ] || exit 1; mkdir -p "$d"; cp "$S/deploy-record.json" "$d/record.json" ;;
      *) exit 2 ;;
    esac ;;
  *) exit 2 ;;
esac
STUB
cat > "$tmp/bin/docker" <<'STUB'
#!/usr/bin/env bash
S="$(dirname "$0")/../s"; echo "docker $*" >> "$S/calls"
case "$1 $2${3:+ $3}" in
  "buildx imagetools inspect") case "$4" in *casino-backend@*) cat "$S/cfg-backend.json";; *) cat "$S/cfg-frontend.json";; esac ;;
  "create ghcr.io/gnovoab/casino-frontend@"*) echo cid-1 ;;
  "cp cid-1:/usr/share/nginx/html/build-info.json -") d="$S/tarwork"; mkdir -p "$d"; cp "$S/buildinfo.json" "$d/build-info.json"; tar -cf - -C "$d" build-info.json ;;
  "rm -f cid-1") touch "$S/removed" ;;
  *) exit 2 ;;
esac
STUB
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
S="$(dirname "$0")/../s"; cat >> "$S/curl-stdin"; echo "curl $*" >> "$S/calls"
n=$(wc -l < "$S/curl-stdin" | tr -d ' '); c=200; [ -s "$S/curl-code" ] && c="$(sed -n "${n}p" "$S/curl-code")"; [ -n "$c" ] || c=200
[ "$c" != fail ] || { echo "curl: (6) SECRETKEYF" >&2; exit 6; }
while [ $# -gt 0 ]; do [ "$1" = -o ] && o="$2"; shift; done
if [ "$n" = 1 ]; then echo '{"deploy":{"id":"dep-front1"}}' > "$o"; else echo '{"deploy":{"id":"dep-back1"}}' > "$o"; fi
printf '%s' "$c"
STUB
chmod +x "$tmp/bin/"*
reset() {
  rm -rf "$tmp/s/"*
  for n in backend frontend; do
    jq -n --arg u "https://github.com/gnovoab/online-casino/actions/runs/$RID/attempts/1" '[{verificationResult:{signature:{certificate:{buildSignerURI:"https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main",runInvocationURI:$u}}}}]' > "$tmp/s/att-$n.json"
    jq -n --arg s "$SHA" '{config:{Labels:{"org.opencontainers.image.revision":$s}}}' > "$tmp/s/cfg-$n.json"
  done
  jq -n --arg s "$SHA" --arg r "$RID" '{gitSha:$s,releaseRunId:$r}' > "$tmp/s/buildinfo.json"
  jq -n --arg s "$SHA" --argjson r "$RID" --arg b "$BD" --arg f "$FD" '{kind:"uat-release-manifest",dry_run:false,workflow:{run_id:$r},source:{git_sha:$s},images:{backend:{digest:$b},frontend:{digest:$f}}}' > "$tmp/s/manifest.json"
  jq -n --arg b "ghcr.io/gnovoab/casino-backend@$BD" --arg f "ghcr.io/gnovoab/casino-frontend@$FD" '{kind:"uat-deploy-record",status:"triggered",dry_run:false,workflow:{run_id:300},release:{images:{backend:$b,frontend:$f}}}' > "$tmp/s/deploy-record.json"
  : > "$tmp/s/calls"; : > "$tmp/s/curl-stdin"; rm -rf "$tmp/out"
}
# run <function...>: execute helper functions in a clean shell with the stubs first on PATH. FR is the from_deploy_run_id input.
run() {
  PATH="$tmp/bin:$PATH" BACKEND_DIGEST="${BD_IN-$BD}" FRONTEND_DIGEST="${FD_IN-$FD}" FROM_RUN="${FR-}" OUT_DIR="$tmp/out" REGISTRY_OWNER=gnovoab GH_TOKEN=x \
  DRY_RUN="${DRY-false}" RUN_ID=88 RUN_ATTEMPT=1 WORKFLOW_SHA="$SHA" NOW=2026-12-22T00:00:00Z \
  UAT_RENDER_BACKEND_HOOK="${HB-$HOOKB}" UAT_RENDER_FRONTEND_HOOK="${HF-$HOOKF}" bash -c '. "$1"; shift; "$@"' _ "$LIB" "$@"
}
expect_fail() { local n="$1" m="$2"; shift 2; if "$@" > "$tmp/o" 2>&1; then fail "$n unexpectedly passed"; fi; grep -qF -- "$m" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n failed for another reason (wanted: $m)"; }; ! grep -qE 'SECRET' "$tmp/o" || fail "$n leaked a secret"; pass "$n"; }

# ---- guard reuse (same fail-closed script as uat-release) ----
g() { GITHUB_REF="${REF-refs/heads/main}" UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON="${EX-2099-01-01}" run guard; }
reset; g > /dev/null 2>&1 || fail "guard should pass on main inside the window"; pass "guard passes on main inside the window"
REF=refs/heads/x expect_fail "guard refuses other refs" "refs/heads/main" g
EN=false expect_fail "kill switch refuses" "UAT_ENABLED" g
EX=2020-01-01 expect_fail "expired window refuses" "expired" g
EX= expect_fail "missing expiry refuses" "UAT_EXPIRES_ON" g

# ---- select_target ----
reset; mkdir -p "$tmp/out"; run select_target > /dev/null 2>&1 && pass "explicit digests accepted" || fail "explicit digests refused"
BD_IN="latest" expect_fail "tag rejected as explicit target" "digest" run select_target
BD_IN= FD_IN= expect_fail "no target at all refused" "digest" run select_target
BD_IN= expect_fail "only one explicit digest refused" "digest" run select_target
FR=300 expect_fail "from_deploy_run_id together with digests refused" "not both" run select_target
reset; mkdir -p "$tmp/out"; FR=abc BD_IN= FD_IN= expect_fail "non-numeric run refused" "run number" run select_target
FR="1;rm" BD_IN= FD_IN= expect_fail "injection-shaped run refused" "run number" run select_target
reset; mkdir -p "$tmp/out"; touch "$tmp/s/rec-fail"; FR=300 BD_IN= FD_IN= expect_fail "missing record artifact refused" "not downloadable" run select_target
for c in '.status = "partial"' '.status = "backend-unconfirmed"' '.dry_run = true' '.kind = "other"' '.workflow.run_id = 301' '.release.images.backend = "evil.example/x@sha256:0"'; do
  reset; mkdir -p "$tmp/out"; jq "$c" "$tmp/s/deploy-record.json" > "$tmp/m" && mv "$tmp/m" "$tmp/s/deploy-record.json"
  FR=300 BD_IN= FD_IN= expect_fail "record refused when $c" "no complete" run select_target
done
reset; mkdir -p "$tmp/out"; out="$(FR=300 BD_IN= FD_IN= run eval 'select_target; echo "$BACKEND_DIGEST $FRONTEND_DIGEST"' 2>&1 | tail -1)"; [ "$out" = "$BD $FD" ] || fail "digests not taken from the record: $out"
pass "from_deploy_run_id: digests taken from a complete record only"
reset; mkdir -p "$tmp/out"; jq '.release.images.frontend = "ghcr.io/gnovoab/casino-frontend@\(.release.images.backend | split("@")[1])"' "$tmp/s/deploy-record.json" > "$tmp/m" && mv "$tmp/m" "$tmp/s/deploy-record.json"
FR=300 BD_IN= FD_IN= expect_fail "record with identical digests refused" "identical" run select_target

# ---- verification is the reused one: attestation of the TARGET digests ----
reset; FR=300 BD_IN= FD_IN= run eval 'select_target; verify_release' > "$tmp/o" 2>&1 || { cat "$tmp/o" >&2; fail "record + verify failed"; }
for f in "--signer-workflow gnovoab/online-casino/.github/workflows/uat-release.yml" "--source-ref refs/heads/main" "--deny-self-hosted-runners" "oci://ghcr.io/gnovoab/casino-backend@$BD" "oci://ghcr.io/gnovoab/casino-frontend@$FD"; do grep -qF -- "$f" "$tmp/s/calls" || fail "attestation call lacks: $f"; done
pass "target digests are attested with signer workflow, main ref and no self-hosted runners"
reset; touch "$tmp/s/att-fail"; expect_fail "unattested target stops" "attestation verification failed" run verify_release
reset; jq '.images.backend.digest = "sha256:0"' "$tmp/s/manifest.json" > "$tmp/m" && mv "$tmp/m" "$tmp/s/manifest.json"; expect_fail "manifest mismatch stops" "does not match" run verify_release

# ---- rollback: frontend first, then backend ----
reset; run verify_release > /dev/null 2>&1
HB= expect_fail "missing backend hook fails closed" "UAT_RENDER_BACKEND_HOOK" run rollback
HF= expect_fail "missing frontend hook fails closed" "UAT_RENDER_FRONTEND_HOOK" run rollback
[ ! -s "$tmp/s/curl-stdin" ] && [ ! -e "$tmp/out/record.json" ] || fail "no request and no record when a hook is missing"
pass "no request sent unless both hooks are present"
reset; run verify_release > /dev/null 2>&1; run rollback > "$tmp/o" 2>&1 || { cat "$tmp/o" >&2; fail "rollback failed"; }
! grep -q SECRET "$tmp/o" && ! grep -q SECRET "$tmp/s/calls" || fail "hook value leaked to output or argv"
head -1 "$tmp/s/curl-stdin" | grep -qF "srv-def456?key=SECRETKEYF&imgURL=ghcr.io%2Fgnovoab%2Fcasino-frontend%40sha256%3A" || fail "frontend must be rolled back first, by digest"
sed -n 2p "$tmp/s/curl-stdin" | grep -qF "srv-abc123?key=SECRETKEYB&imgURL=ghcr.io%2Fgnovoab%2Fcasino-backend%40sha256%3A" || fail "backend must be rolled back second, by digest"
[ "$(grep -c 'imgURL=[^"]*%40sha256%3A[0-9a-f]\{64\}"' "$tmp/s/curl-stdin")" = 2 ] || fail "every request must select by @sha256 digest"
jq -e --arg b "ghcr.io/gnovoab/casino-backend@$BD" '.status == "triggered" and .kind == "uat-rollback-record" and .target.images.backend == $b and .render.frontend_deploy_id == "dep-front1" and .render.backend_deploy_id == "dep-back1" and .dry_run == false and .target_from_deploy_run == null' "$tmp/out/record.json" > /dev/null || fail "record wrong"
! grep -q SECRET "$tmp/out/record.json" || fail "record leaks a hook"
pass "rollback triggers frontend then backend by digest, hooks never leaked, record written"
reset; run verify_release > /dev/null 2>&1; FR=300 run rb_record triggered | jq -e '.target_from_deploy_run == 300' > /dev/null || fail "record must name the source deploy run"; pass "record names the deploy run the target came from"
reset; run verify_release > /dev/null 2>&1; echo 500 > "$tmp/s/curl-code"; expect_fail "Render error on frontend stops" "frontend: Render answered HTTP 500" run rollback
jq -e '.status == "frontend-unconfirmed" and .render.frontend_deploy_id == null and .render.backend_deploy_id == null' "$tmp/out/record.json" > /dev/null || fail "frontend-unconfirmed record wrong"
[ "$(grep -c '^curl' "$tmp/s/calls")" = 1 ] || fail "backend must not be triggered after a frontend failure"
reset; run verify_release > /dev/null 2>&1; echo fail > "$tmp/s/curl-code"; expect_fail "transport failure withholds detail" "detail withheld" run rollback
jq -e '.status == "frontend-unconfirmed"' "$tmp/out/record.json" > /dev/null && ! grep -q SECRET "$tmp/out/record.json" || fail "transport failure record wrong"
pass "any failure after the first request writes frontend-unconfirmed, one request only"
reset; run verify_release > /dev/null 2>&1; printf '200\n503\n' > "$tmp/s/curl-code"; expect_fail "backend failure after frontend still fails" "backend: Render answered HTTP 503" run rollback
jq -e '.status == "partial" and .render.frontend_deploy_id == "dep-front1" and .render.backend_deploy_id == null' "$tmp/out/record.json" > /dev/null || fail "partial record wrong"
pass "partial rollback is recorded and fails the job"
reset; run verify_release > /dev/null 2>&1; DRY=true run rb_record verified | jq -e '.dry_run == true and .status == "verified"' > /dev/null || fail "dry record wrong"; pass "dry-run record marks dry_run true and status verified"
echo "ALL PASS"
