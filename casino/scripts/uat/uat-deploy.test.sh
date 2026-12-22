#!/usr/bin/env bash
# Offline tests for the uat-deploy workflow and helper (ai-task-board#240 step 3, #317). No network, no Docker, no credential:
# gh, docker and curl are stubs on PATH driven by files in $tmp/s. The workflow itself has never run when this lands.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
WF="$ROOT/.github/workflows/uat-deploy.yml"; LIB="$ROOT/casino/scripts/uat/uat-deploy.sh"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-deploy-test.XXXXXX")"; trap 'rm -rf "$tmp"' EXIT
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
for j in verify deploy; do
  [ "$(job "$j" | grep -cE '^        run: \|' || true)" -ge 1 ] || fail "$j has no run step"
  want=1; [ "$j" = deploy ] && want=2
  [ "$(job "$j" | grep -cE '^          guard$' || true)" = "$want" ] || fail "$j must call guard as its own line in each run step ($want)"
  job "$j" | grep -q 'set -euo pipefail' || fail "$j must set -euo pipefail"
  ! job "$j" | grep -qE 'continue-on-error' || fail "$j: continue-on-error"
done
[ "$(grep -c 'guard$' <<< "$NC")" = 3 ] || fail "guard must run in every run step (3)"
pass "guard runs in every job, fail-closed shell options, no continue-on-error"
job verify | grep -qE '^    environment:' && fail "verify (dry run path) must use no environment"
job deploy | grep -qE '^    environment: uat$' || fail "deploy must use environment uat"
! has 'uat-release$|uat-data|environment: uat-' || fail "wrong environment named"
job deploy | grep -qE '^    if: \$\{\{ !inputs.dry_run \}\}$' || fail "deploy must be skipped on dry run"
[ "$(grep -c 'secrets\.' <<< "$NC")" = 2 ] && ! job verify | grep -q 'secrets\.' || fail "secrets only in the deploy job (two hooks)"
grep -q 'secrets\.UAT_RENDER_BACKEND_HOOK' <<< "$(job deploy)" && grep -q 'secrets\.UAT_RENDER_FRONTEND_HOOK' <<< "$(job deploy)" || fail "hooks must come from secrets in deploy"
! has 'secrets: inherit|neon|NEON_|api\.render' || fail "unexpected hosting reference in workflow"
stepA="$(job deploy | awk '/- name: Guard again and trigger/{exit} {print}')"
! grep -qE 'secrets\.|HOOK' <<< "$stepA" || fail "step A (guard + verify) must hold no hook secret"
job deploy | awk '/- name: Guard again and trigger/{p=1} p' | grep -q '^          require_hooks$' || fail "step B must call require_hooks"
! has 'packages:' || fail "no packages scope expected (public GHCR, no login)"
pass "uat environment and secrets only in deploy step B; verify step and dry run have none"
grep -q '^  group: uat-hosted-ops$' <<< "$NC" && grep -q 'cancel-in-progress: false' <<< "$NC" || fail "serialized concurrency without cancel"
[ "$(grep -c ': write$' <<< "$NC")" = 0 ] || fail "no write scope expected"
pass "single serialized concurrency group, no cancel, no write scope"
! grep -qE 'docker (login|push)|imagetools create|:\$\{?SHA|--tag|-t ' "$LIB" || fail "deploy helper must not log in, push or tag"
! grep -qE 'docker (buildx )?build( |$)' "$LIB" || fail "deploy must never rebuild"
pass "no login, push, tag or rebuild in the helper"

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
  "run download") [ ! -e "$S/man-fail" ] || exit 1; while [ $# -gt 0 ]; do [ "$1" = --dir ] && d="$2"; shift; done; mkdir -p "$d"; cp "$S/manifest.json" "$d/manifest.json" ;;
  *) exit 2 ;;
esac
STUB
cat > "$tmp/bin/docker" <<'STUB'
#!/usr/bin/env bash
S="$(dirname "$0")/../s"; echo "docker $*" >> "$S/calls"
case "$1 $2${3:+ $3}" in
  "buildx imagetools inspect") case "$4" in *casino-backend@*) cat "$S/cfg-backend.json";; *) cat "$S/cfg-frontend.json";; esac ;;
  "create ghcr.io/gnovoab/casino-frontend@"*) echo cid-1 ;;
  "cp cid-1:/usr/share/nginx/html/build-info.json -") [ ! -e "$S/cp-fail" ] || exit 1; d="$S/tarwork"; mkdir -p "$d"; cp "$S/buildinfo.json" "$d/build-info.json"; tar -cf - -C "$d" build-info.json ;;
  "rm -f cid-1") touch "$S/removed" ;;
  *) exit 2 ;;
esac
STUB
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
S="$(dirname "$0")/../s"; cat >> "$S/curl-stdin"; echo "curl $*" >> "$S/calls"
n=$(wc -l < "$S/curl-stdin" | tr -d ' '); [ -s "$S/curl-code" ] && c="$(cat "$S/curl-code")" || c=200
[ "$c" != fail ] || { echo "curl: (6) SECRETKEYB" >&2; exit 6; }
while [ $# -gt 0 ]; do [ "$1" = -o ] && o="$2"; shift; done
if [ "$n" = 1 ]; then echo '{"deploy":{"id":"dep-back1"}}' > "$o"; else echo '{"deploy":{"id":"dep-front1"}}' > "$o"; fi
printf '%s' "$c"
STUB
chmod +x "$tmp/bin/"*; cp "$tmp/bin/curl" "$tmp/curl.orig"
reset() {
  rm -rf "$tmp/s/"*
  for n in backend frontend; do
    jq -n --arg u "https://github.com/gnovoab/online-casino/actions/runs/$RID/attempts/1" '[{verificationResult:{signature:{certificate:{buildSignerURI:"https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main",runInvocationURI:$u}}}}]' > "$tmp/s/att-$n.json"
    jq -n --arg s "$SHA" '{config:{Labels:{"org.opencontainers.image.revision":$s}}}' > "$tmp/s/cfg-$n.json"
  done
  jq -n --arg s "$SHA" --arg r "$RID" '{gitSha:$s,releaseRunId:$r}' > "$tmp/s/buildinfo.json"
  jq -n --arg s "$SHA" --argjson r "$RID" --arg b "$BD" --arg f "$FD" '{kind:"uat-release-manifest",dry_run:false,workflow:{run_id:$r},source:{git_sha:$s},images:{backend:{digest:$b},frontend:{digest:$f}}}' > "$tmp/s/manifest.json"
  : > "$tmp/s/calls"; : > "$tmp/s/curl-stdin"; rm -rf "$tmp/out"; cp "$tmp/curl.orig" "$tmp/bin/curl"
}
# run <function...>: execute helper functions in a clean shell with the stubs first on PATH.
run() {
  PATH="$tmp/bin:$PATH" BACKEND_DIGEST="${BD_IN-$BD}" FRONTEND_DIGEST="${FD_IN-$FD}" OUT_DIR="$tmp/out" REGISTRY_OWNER=gnovoab GH_TOKEN=x \
  DRY_RUN="${DRY-false}" RUN_ID=77 RUN_ATTEMPT=1 WORKFLOW_SHA="$SHA" NOW=2026-12-22T00:00:00Z \
  UAT_RENDER_BACKEND_HOOK="${HB-$HOOKB}" UAT_RENDER_FRONTEND_HOOK="${HF-$HOOKF}" bash -c '. "$1"; shift; "$@"' _ "$LIB" "$@"
}
expect_fail() { local n="$1" m="$2"; shift 2; if "$@" > "$tmp/o" 2>&1; then fail "$n unexpectedly passed"; fi; grep -qF -- "$m" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n failed for another reason (wanted: $m)"; }; ! grep -qE 'SECRET' "$tmp/o" || fail "$n leaked a secret"; pass "$n"; }

# ---- guard reuse (same fail-closed script as uat-release) ----
g() { GITHUB_REF="${REF-refs/heads/main}" UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON="${EX-2099-01-01}" run guard; }
reset; g > /dev/null 2>&1 || fail "guard should pass on main inside the window"; pass "guard passes on main inside the window"
REF=refs/heads/x expect_fail "guard refuses other refs" "refs/heads/main" g
EN=false expect_fail "kill switch refuses" "UAT_ENABLED" g
EN= expect_fail "unset kill switch refuses" "UAT_ENABLED" g
EX=2020-01-01 expect_fail "expired window refuses" "expired" g
EX= expect_fail "missing expiry refuses" "UAT_EXPIRES_ON" g
EX=2099-02-30 expect_fail "impossible date refuses" "UAT_EXPIRES_ON" g

# ---- inputs ----
reset
BD_IN="latest" expect_fail "tag rejected as backend input" "digest" run validate_inputs
FD_IN="ghcr.io/x/casino-frontend:abc" expect_fail "tag rejected as frontend input" "digest" run validate_inputs
BD_IN="sha256:ABC" expect_fail "short digest rejected" "digest" run validate_inputs
FD_IN="$BD" expect_fail "identical digests rejected" "identical" run validate_inputs
run validate_inputs && pass "valid digests accepted"

# ---- verify_release: F4 and F5 ----
reset; run verify_release > "$tmp/o" 2>&1 || { cat "$tmp/o" >&2; fail "happy path failed"; }
jq -e --arg b "ghcr.io/gnovoab/casino-backend@$BD" '.release_run_id == 4242 and .images.backend == $b' "$tmp/out/release.json" > /dev/null || fail "release.json wrong"
grep -c 'attestation verify' "$tmp/s/calls" | grep -qx 2 || fail "both images must be verified"
for f in "--signer-workflow gnovoab/online-casino/.github/workflows/uat-release.yml" "--source-ref refs/heads/main" "--deny-self-hosted-runners" "oci://ghcr.io/gnovoab/casino-backend@$BD" "oci://ghcr.io/gnovoab/casino-frontend@$FD"; do grep -qF -- "$f" "$tmp/s/calls" || fail "attestation call lacks: $f"; done
! grep -q '^curl' "$tmp/s/calls" || fail "verify_release must never call curl"
! grep -qE '^docker (run|exec|start)' "$tmp/s/calls" || fail "no image code may run"
grep -q '^docker cp ' "$tmp/s/calls" && [ -e "$tmp/s/removed" ] || fail "build-info read by docker cp and container removed"
! grep -E 'imagetools|docker create' "$tmp/s/calls" | grep -qE ':[0-9a-f]{40}( |$)' || fail "a tag reference was used"
pass "verify_release happy path: both attestations verified with signer workflow, main ref, no self-hosted runners"
reset; touch "$tmp/s/cp-fail"; expect_fail "unreadable build-info refused" "cannot read build-info.json" run verify_release
[ -e "$tmp/s/removed" ] || fail "container must be removed even when the copy fails"
pass "container removed on failure too"
reset; touch "$tmp/s/att-fail"; expect_fail "attestation failure stops (gh reason shown, trimmed)" "attestation verification failed" run verify_release
reset; jq -n '[{verificationResult:{signature:{certificate:{runInvocationURI:"https://evil.example/actions/runs/1/attempts/1"}}}}]' > "$tmp/s/att-backend.json"; expect_fail "foreign run URI refused" "no single release run id" run verify_release
reset; jq --arg u "https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/dev" '.[0].verificationResult.signature.certificate.buildSignerURI = $u' "$tmp/s/att-backend.json" > "$tmp/m" && mv "$tmp/m" "$tmp/s/att-backend.json"; expect_fail "foreign buildSignerURI refused" "no single release run id" run verify_release
reset; jq -n '[{verificationResult:{signature:{certificate:{buildSignerURI:"https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main",runInvocationURI:"https://github.com/gnovoab/online-casino/actions/runs/1/attempts/1"}}}},{verificationResult:{signature:{certificate:{buildSignerURI:"https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main",runInvocationURI:"https://github.com/gnovoab/online-casino/actions/runs/2/attempts/1"}}}}]' > "$tmp/s/att-backend.json"; expect_fail "two distinct run ids refused" "no single release run id" run verify_release
reset; jq -n --arg s "$SHA" '{"linux/arm64":{config:{Labels:{"org.opencontainers.image.revision":$s}}}}' > "$tmp/s/cfg-backend.json"; expect_fail "index map without linux/amd64 refused" "no valid org.opencontainers.image.revision" run verify_release
reset; echo '[]' > "$tmp/s/att-frontend.json"; expect_fail "empty attestation refused" "no single release run id" run verify_release
reset; jq -n '[{verificationResult:{signature:{certificate:{buildSignerURI:"https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main",runInvocationURI:"https://github.com/gnovoab/online-casino/actions/runs/9/attempts/1"}}}}]' > "$tmp/s/att-frontend.json"; expect_fail "different release runs refused" "different release runs" run verify_release
reset; jq -n '{config:{Labels:{}}}' > "$tmp/s/cfg-backend.json"; expect_fail "missing revision label refused" "no valid org.opencontainers.image.revision" run verify_release
reset; jq -n --arg s "$(printf 'c%.0s' $(seq 40))" '{config:{Labels:{"org.opencontainers.image.revision":$s}}}' > "$tmp/s/cfg-frontend.json"; expect_fail "revision mismatch refused" "revision labels differ" run verify_release
reset; jq -n --arg s "$SHA" '{"linux/amd64":{config:{Labels:{"org.opencontainers.image.revision":$s}}}}' > "$tmp/s/cfg-backend.json"; run verify_release > /dev/null 2>&1 && pass "platform-keyed image config read" || fail "platform-keyed config not read"
reset; jq -n --arg s "$SHA" '{gitSha:$s,releaseRunId:"9"}' > "$tmp/s/buildinfo.json"; expect_fail "baked frontend run id must match attested run" "RELEASE_RUN_ID" run verify_release
reset; jq -n --arg r "$RID" '{gitSha:"x",releaseRunId:$r}' > "$tmp/s/buildinfo.json"; expect_fail "baked sha must match revision" "baked git sha" run verify_release
reset; touch "$tmp/s/man-fail"; expect_fail "manifest unavailable refused" "not downloadable" run verify_release
reset; jq '.images.backend.digest = "sha256:0"' "$tmp/s/manifest.json" > "$tmp/m" && mv "$tmp/m" "$tmp/s/manifest.json"; expect_fail "manifest digest mismatch refused" "does not match" run verify_release
reset; jq '.workflow.run_id = 1' "$tmp/s/manifest.json" > "$tmp/m" && mv "$tmp/m" "$tmp/s/manifest.json"; expect_fail "manifest run id is compared, not trusted" "does not match" run verify_release
reset; jq '.dry_run = true' "$tmp/s/manifest.json" > "$tmp/m" && mv "$tmp/m" "$tmp/s/manifest.json"; expect_fail "dry-run manifest refused" "does not match" run verify_release

# ---- deploy ----
reset; run verify_release > /dev/null 2>&1
HB= expect_fail "missing backend hook fails closed, names it" "UAT_RENDER_BACKEND_HOOK" run deploy
HF= expect_fail "missing frontend hook fails closed, names it" "UAT_RENDER_FRONTEND_HOOK" run deploy
[ ! -s "$tmp/s/curl-stdin" ] && [ ! -e "$tmp/out/record.json" ] || fail "no request and no record when a hook is missing (nothing sent)"
HF='http://evil.example/x' expect_fail "malformed hook refused" "UAT_RENDER_FRONTEND_HOOK" run deploy
HB='https://api.render.com/deploy/srv-abc?key=a b' expect_fail "hook with space refused" "UAT_RENDER_BACKEND_HOOK" run deploy
[ ! -s "$tmp/s/curl-stdin" ] || fail "request sent despite bad hook"
pass "no request sent unless both hooks are present and well formed"
reset; run verify_release > /dev/null 2>&1; run deploy > "$tmp/o" 2>&1 || { cat "$tmp/o" >&2; fail "deploy failed"; }
! grep -q SECRET "$tmp/o" || fail "deploy output leaks a hook"
! grep -q SECRET "$tmp/s/calls" || fail "hook value reached argv"
head -1 "$tmp/s/curl-stdin" | grep -qF "srv-abc123?key=SECRETKEYB&imgURL=ghcr.io%2Fgnovoab%2Fcasino-backend%40sha256%3A$(printf 'b%.0s' $(seq 64))" || fail "backend request must carry the digest ref"
sed -n 2p "$tmp/s/curl-stdin" | grep -qF "srv-def456?key=SECRETKEYF&imgURL=ghcr.io%2Fgnovoab%2Fcasino-frontend%40sha256%3A" || fail "frontend request must carry the digest ref"
[ "$(grep -c 'imgURL=[^"]*%40sha256%3A[0-9a-f]\{64\}"' "$tmp/s/curl-stdin")" = 2 ] || fail "every request must select by @sha256 digest"
jq -e --arg b "ghcr.io/gnovoab/casino-backend@$BD" '.status == "triggered" and .kind == "uat-deploy-record" and .release.images.backend == $b and .render.backend_deploy_id == "dep-back1" and .render.frontend_deploy_id == "dep-front1" and .smoke == null and .rollback_target == null and .dry_run == false' "$tmp/out/record.json" > /dev/null || fail "record wrong"
! grep -q SECRET "$tmp/out/record.json" || fail "record leaks a hook"
pass "deploy triggers backend then frontend by digest, hooks never in argv, output or record, record written"
reset; run verify_release > /dev/null 2>&1; echo 500 > "$tmp/s/curl-code"; expect_fail "Render error stops" "backend: Render answered HTTP 500" run deploy
jq -e '.status == "backend-unconfirmed" and .render.backend_deploy_id == null and .render.frontend_deploy_id == null and .dry_run == false' "$tmp/out/record.json" > /dev/null || fail "backend-unconfirmed record missing or wrong (HTTP 500)"
[ "$(wc -l < "$tmp/s/curl-stdin" | tr -d ' ')" = 1 ] && [ "$(grep -c '^curl' "$tmp/s/calls")" = 1 ] || fail "exactly one request, frontend must not be triggered after a backend failure"
grep -q '^curl -q ' "$tmp/s/calls" || fail "curl must get -q first"
reset; run verify_release > /dev/null 2>&1; echo fail > "$tmp/s/curl-code"; expect_fail "transport failure withholds detail" "detail withheld" run deploy
jq -e '.status == "backend-unconfirmed" and .render.backend_deploy_id == null and .render.frontend_deploy_id == null' "$tmp/out/record.json" > /dev/null || fail "backend-unconfirmed record missing or wrong (transport)"
[ "$(grep -c '^curl' "$tmp/s/calls")" = 1 ] || fail "transport failure: exactly one request"
! grep -q SECRET "$tmp/out/record.json" || fail "record leaks a hook"
pass "any failure after the backend request writes backend-unconfirmed, one request only"
reset; run verify_release > /dev/null 2>&1; printf '%s' '#!/usr/bin/env bash
S="$(dirname "$0")/../s"; cat >> "$S/curl-stdin"; n=$(wc -l < "$S/curl-stdin" | tr -d " "); while [ $# -gt 0 ]; do [ "$1" = -o ] && o="$2"; shift; done
if [ "$n" = 1 ]; then echo "{\"deploy\":{\"id\":\"dep-b\"}}" > "$o"; printf 200; else printf 503; fi' > "$tmp/bin/curl"
expect_fail "frontend failure after backend still fails" "frontend: Render answered HTTP 503" run deploy
jq -e '.status == "partial" and .render.backend_deploy_id == "dep-b" and .render.frontend_deploy_id == null' "$tmp/out/record.json" > /dev/null || fail "partial record wrong"
pass "partial deploy is recorded and fails the job"
echo 'dry' > /dev/null
reset; run verify_release > /dev/null 2>&1; DRY=true run record verified | jq -e '.dry_run == true and .status == "verified"' > /dev/null || fail "dry record wrong"; pass "dry-run record marks dry_run true and status verified"
echo "ALL PASS"
