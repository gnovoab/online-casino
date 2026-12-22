#!/usr/bin/env bash
# Offline tests for the uat-provision workflow and helper (ai-task-board#240, ADR-008 s7.4). No network, no credential, no Docker:
# curl and gh are stubs on PATH driven by files in $tmp/s. The workflow itself has never run when this lands.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
WF="$ROOT/.github/workflows/uat-provision.yml"; LIB="$ROOT/casino/scripts/uat/uat-provision.sh"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-provision-test.XXXXXX")"; trap 'rm -rf "$tmp"' EXIT
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
NEON_SECRET="fake-neon-value-0123456789abcdef"; RENDER_SECRET="fake-render-value-0123456789abcdef"
BD="sha256:$(printf 'b%.0s' $(seq 64))"; FD="sha256:$(printf 'f%.0s' $(seq 64))"
NC="$(grep -vE '^[[:space:]]*#' "$WF")"
has() { grep -qE -- "$1" <<< "$NC"; }

# ---- static: workflow shape ----
onblock="$(sed -n '/^on:/,/^permissions:/p' <<< "$NC")"
[ "$(grep -cE '^  [a-z_]+:' <<< "$onblock")" = 1 ] && grep -qE '^  workflow_dispatch:' <<< "$onblock" || fail "workflow_dispatch must be the only trigger"
! has 'pull_request|workflow_run|schedule:|push:|workflow_call' || fail "forbidden trigger text"
grep -qE 'options: \[plan, verify, apply\]' <<< "$onblock" || fail "action must be a choice limited to plan, verify, apply"
pass "workflow_dispatch only; action restricted to plan, verify, apply"
bad="$(grep -E '^\s*-?\s*uses:' <<< "$NC" | grep -vE 'uses: actions/[a-z-]+@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' || true)"; [ -z "$bad" ] || fail "action not first-party sha-pinned: $bad"
pass "every action is first-party and pinned to a full sha with a version comment"
runs="$(awk '/^ *(- )?run: *[|>]/{match($0,/^ */); ind=RLENGTH; r=1; next} r{match($0,/^ */); if ($0 !~ /^ *$/ && RLENGTH<=ind) r=0} r && /\$\{\{/{print NR": "$0}' <<< "$NC")"
[ -z "$runs" ] || fail "expression inside a run block: $runs"
! has '^ *(- )?run: .*\$\{\{' || fail "expression inside a one-line run"
pass "no expression expansion inside run steps (inputs reach scripts only through env)"
has '^    environment: uat$' || fail "the job must be bound to environment uat"
! has 'environment: uat-' || fail "wrong environment named"
has 'persist-credentials: false' || fail "persist-credentials false missing"
! has 'id-token|packages: write|contents: write|pull-requests|pull_request_target|self-hosted|set -x|continue-on-error|secrets: inherit' || fail "forbidden permission, runner or tracing text"
[ "$(grep -c 'guard$' <<< "$NC")" = 3 ] || fail "guard must run in each of the 3 run steps"
[ "$(grep -c 'set -euo pipefail' <<< "$NC")" = 3 ] || fail "set -euo pipefail in each run step"
grep -q 'group: uat-hosted-ops' <<< "$NC" && grep -q 'cancel-in-progress: false' <<< "$NC" || fail "shared concurrency group, no cancel"
pass "environment uat, minimal permissions, no tracing, guard and strict shell in every step, shared concurrency"
# the two provider keys appear in exactly one step, never in a step that runs before the guard check of the others
[ "$(grep -c 'secrets\.NEON_API_KEY' <<< "$NC")" = 1 ] && [ "$(grep -c 'secrets\.RENDER_API_KEY' <<< "$NC")" = 1 ] || fail "each key must be referenced once"
keystep="$(awk '/^      - name:/{n++} n==3' <<< "$NC")"; grep -q 'secrets\.NEON_API_KEY' <<< "$keystep" && grep -q 'secrets\.RENDER_API_KEY' <<< "$keystep" || fail "keys must live in the last step only"
! grep -qE 'secrets\.[A-Z_]+' <<< "$(awk '/^      - name:/{n++} n<3' <<< "$NC")" || fail "a secret is referenced before the keyed step"
pass "provider keys are referenced only in the last (keyed) step"
! grep -vE '^[[:space:]]*#' "$LIB" | grep -qE 'DELETE|set -x|xtrace|curl [^|]*(NEON_API_KEY|RENDER_API_KEY)' || fail "forbidden text in the helper (DELETE, tracing, key on a command line)"
pass "helper has no DELETE, no tracing, no key on a curl command line"

# ---- stubs ----
mkdir -p "$tmp/bin" "$tmp/s" "$tmp/f"
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
# args: -q -sS -K - --proto =https -X <M> [--data-binary @f] --max-time 60 -o <out> -w %{http_code}
S="${STUB_DIR:?}"; cfg="$(cat)"; m=""; out=""; data=""
while [ $# -gt 0 ]; do case "$1" in -X) m="$2"; shift ;; -o) out="$2"; shift ;; --data-binary) data="${2#@}"; shift ;; esac; shift; done
url="$(sed -n 's/^url = "\(.*\)"$/\1/p' <<< "$cfg")"
{ echo "$m $url"; } >> "$S/calls"
[ -z "$data" ] || cp "$data" "$S/lastbody.json"
grep -q 'Authorization: Bearer ' <<< "$cfg" || { echo "NOAUTH" >> "$S/calls"; }
# routes: METHOD|substring|status|file
while IFS='|' read -r rm rs rc rf; do
  [ "$rm" = "$m" ] || continue
  case "$url" in *"$rs"*) cp "$S/../f/$rf" "$out"; printf '%s' "$rc"; exit 0 ;; esac
done < "$S/routes"
printf '404'; echo '{"message":"no route"}' > "$out"
STUB
cat > "$tmp/bin/gh" <<'STUB'
#!/usr/bin/env bash
echo "gh $*" >> "${STUB_DIR:?}/calls"; [ -f "$STUB_DIR/gh.json" ] && cat "$STUB_DIR/gh.json" || exit 1
STUB
chmod +x "$tmp/bin/curl" "$tmp/bin/gh"
export STUB_DIR="$tmp/s"
reset() { rm -f "$tmp/s/"*; : > "$tmp/s/routes"; : > "$tmp/s/calls"; }
route() { printf '%s|%s|%s|%s\n' "$1" "$2" "$3" "$4" >> "$tmp/s/routes"; }
echo '{"projects":[]}' > "$tmp/f/neon-none.json"
echo '{"projects":[{"id":"cool-sun-123","name":"casino-uat","region_id":"aws-eu-central-1"}]}' > "$tmp/f/neon-one.json"
echo '{"project":{"id":"new-moon-456"},"connection_uris":[{"connection_uri":"postgres://u:PWSECRET@h/db"}]}' > "$tmp/f/neon-created.json"
echo '[{"owner":{"id":"tea-abc123","name":"w"}}]' > "$tmp/f/owners1.json"
echo '[{"owner":{"id":"tea-abc123"}},{"owner":{"id":"usr-zzz"}}]' > "$tmp/f/owners2.json"
echo '[]' > "$tmp/f/svc-none.json"
echo '[{"service":{"id":"srv-aaa1","name":"casino-uat-backend","ownerId":"tea-abc123","serviceDetails":{"plan":"free","region":"frankfurt"}}}]' > "$tmp/f/svc-b.json"
echo '[{"service":{"id":"srv-aaa1","name":"casino-uat-backend","ownerId":"tea-abc123","serviceDetails":{"plan":"free","region":"frankfurt"}}},{"service":{"id":"srv-bbb2","name":"casino-uat-frontend","ownerId":"tea-abc123","serviceDetails":{"plan":"free","region":"frankfurt"}}}]' > "$tmp/f/svc-both.json"
echo '[{"service":{"id":"srv-aaa1","name":"casino-uat-backend","ownerId":"tea-abc123","serviceDetails":{"plan":"standard","region":"frankfurt"}}}]' > "$tmp/f/svc-paid.json"
echo '{"service":{"id":"srv-new9","serviceDetails":{"plan":"free"}}}' > "$tmp/f/svc-created.json"
echo '{"service":{"id":"srv-new9","serviceDetails":{"plan":"starter"}}}' > "$tmp/f/svc-created-paid.json"
echo '{"message":"payment information required"}' > "$tmp/f/pay.json"
run() { # run <action> [digests yes|no]; prints combined output; env: routes already set
  ( cd "$tmp" && PATH="$tmp/bin:$PATH" ACTION="$1" NEON_API_KEY="$NEON_SECRET" RENDER_API_KEY="$RENDER_SECRET" GITHUB_REPOSITORY=gnovoab/online-casino \
      GITHUB_STEP_SUMMARY="$tmp/summary.md" OUT_DIR="$tmp/out" REGISTRY_OWNER=gnovoab BACKEND_DIGEST="${2:+$BD}" FRONTEND_DIGEST="${2:+$FD}" \
      bash -c '. "$1"; run_action' _ "$LIB" ) 2>&1
}
withrel() { mkdir -p "$tmp/out"; echo "{\"images\":{\"backend\":\"ghcr.io/gnovoab/casino-backend@$BD\",\"frontend\":\"ghcr.io/gnovoab/casino-frontend@$FD\"}}" > "$tmp/out/release.json"; }
: > "$tmp/summary.md"

# ---- inputs and keys ----
for a in plan apply verify; do (ACTION=$a; . "$LIB"; validate_action) || fail "valid action $a refused"; done
for a in "" delete "plan;x" "Apply" "apply "; do (ACTION="$a"; . "$LIB"; validate_action) > /dev/null 2>&1 && fail "bad action '$a' accepted" || true; done
pass "action allowlist: plan, apply, verify only"
(ACTION=apply; BACKEND_DIGEST="$BD"; FRONTEND_DIGEST=""; . "$LIB"; validate_prov_inputs) > /dev/null 2>&1 && fail "one digest only accepted" || true
(ACTION=apply; BACKEND_DIGEST="v1.2"; FRONTEND_DIGEST="$FD"; . "$LIB"; validate_prov_inputs) > /dev/null 2>&1 && fail "tag accepted" || true
(ACTION=apply; BACKEND_DIGEST="$BD"; FRONTEND_DIGEST="$FD"; . "$LIB"; validate_prov_inputs) > /dev/null 2>&1 || fail "good digests refused"
pass "digests: both or none, sha256 form only, a tag is refused"
reset; out="$( (cd "$tmp" && PATH="$tmp/bin:$PATH" ACTION=verify NEON_API_KEY="" RENDER_API_KEY="$RENDER_SECRET" bash -c '. "$1"; run_action' _ "$LIB") 2>&1 || true)"
grep -q 'NEON_API_KEY is missing' <<< "$out" && ! grep -q "$RENDER_SECRET" <<< "$out" && [ ! -s "$tmp/s/calls" ] || fail "missing key must stop before any call and name only the secret name"
pass "a missing key stops before any call and names only the secret name"

# ---- plan: reads only, no write ----
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; withrel
out="$(run plan yes)" || fail "plan failed: $out"
! grep -q '^POST' "$tmp/s/calls" || fail "plan made a write call"
grep -q 'would be created' <<< "$out" || fail "plan must say what apply would do"
pass "plan: GET calls only, reports would-create"
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json
out="$(run plan)" || fail "plan without digests failed"; grep -q 'NOT created' <<< "$out" || fail "plan without digests must say Render is not created"
pass "without digests the Render services are never created"

# ---- apply: create if missing, idempotent, no secrets in output ----
reset; route GET /projects 200 neon-none.json; route POST /projects 201 neon-created.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /services 201 svc-created.json; withrel
out="$(run apply yes)" || fail "apply failed: $out"
[ "$(grep -c '^POST' "$tmp/s/calls")" = 3 ] || fail "apply must create exactly 3 resources, got: $(grep '^POST' "$tmp/s/calls")"
grep -q 'CREATED (new-moon-456)' <<< "$out" && grep -q 'CREATED (srv-new9)' <<< "$out" || fail "apply must report the created ids"
for v in "$NEON_SECRET" "$RENDER_SECRET" PWSECRET "postgres://"; do ! grep -v '^::add-mask::' <<< "$out" | grep -q -- "$v" || fail "apply output leaks $v"; ! grep -q -- "$v" "$tmp/summary.md" || fail "summary leaks $v"; done
grep -q '::add-mask::' <<< "$out" || fail "keys must be masked"
! grep -q 'NOAUTH' "$tmp/s/calls" || fail "a call went without auth"
jq -e '.type == "web_service" and .serviceDetails.plan == "free" and .serviceDetails.region == "frankfurt" and (has("envVars") | not) and (.image.imagePath | test("@sha256:[0-9a-f]{64}$"))' "$tmp/s/lastbody.json" > /dev/null || fail "render create body wrong (plan, region, env vars, digest)"
pass "apply creates the three missing resources, masks keys, prints no credential, create body has no env vars and a digest image"
reset; route GET /projects 200 neon-one.json; route GET /owners 200 owners1.json; route GET /services 200 svc-both.json; withrel
out="$(run apply yes)" || fail "idempotent apply failed: $out"
! grep -q '^POST' "$tmp/s/calls" || fail "apply on existing resources must not write"
pass "apply is idempotent: nothing is written when the resources exist"

# ---- restrictions and refusals ----
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-paid.json
out="$(run verify || true)"; grep -q 'RESTRICTION for the owner' <<< "$out" || fail "a service on a paid plan must stop the job as a restriction"
pass "existing service on a non-free plan stops the job as a restriction"
reset; route GET /projects 200 neon-none.json; route POST /projects 402 pay.json; withrel
out="$(run apply yes || true)"; grep -q 'RESTRICTION for the owner' <<< "$out" || fail "HTTP 402 must be a restriction"
pass "HTTP 402 on create stops the job as a restriction"
reset; route GET /projects 200 neon-one.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /services 201 svc-created-paid.json; withrel
out="$(run apply yes || true)"; grep -q 'RESTRICTION for the owner' <<< "$out" || fail "a created service on a paid plan must be a restriction"
pass "a created service that comes back on a non-free plan is reported as a restriction"
reset; route GET /projects 200 neon-one.json; route GET /owners 200 owners2.json
out="$(run verify || true)"; grep -q 'expected exactly 1' <<< "$out" || fail "more than one workspace must stop the job"
pass "more than one Render workspace stops the job (owner pin)"
reset
for call in "api neon DELETE /projects/x" "api render POST /services/srv-a/suspend" "api render GET /services/srv-a/env-vars" "api neon GET /api_keys" "api render POST /jobs"; do
  out="$(cd "$tmp" && PATH="$tmp/bin:$PATH" WRITE=true NEON_API_KEY="$NEON_SECRET" RENDER_API_KEY="$RENDER_SECRET" PTMP="$tmp" bash -c '. "$1"; shift; "$@"' _ "$LIB" $call 2>&1 || true)"
  grep -q 'refused' <<< "$out" || fail "not refused: $call ($out)"
done
[ ! -s "$tmp/s/calls" ] || fail "a refused call was sent"
pass "DELETE, suspend, env-var reads, api_keys and jobs are refused before sending"
out="$(cd "$tmp" && PATH="$tmp/bin:$PATH" WRITE=false NEON_API_KEY="$NEON_SECRET" PTMP="$tmp" bash -c '. "$1"; api neon POST /projects /dev/null' _ "$LIB" 2>&1 || true)"
grep -q 'refused a write call' <<< "$out" || fail "POST outside apply not refused"
pass "POST is refused outside apply"

# ---- verify prints names, never values ----
reset; route GET /projects 200 neon-one.json; route GET /owners 200 owners1.json; route GET /services 200 svc-both.json
echo '{"environments":[{"name":"uat","can_admins_bypass":false,"deployment_branch_policy":{"protected_branches":true,"custom_branch_policies":false},"protection_rules":[{"type":"required_reviewers","reviewers":[{"reviewer":{"login":"gnovoab"}}]}]}]}' > "$tmp/s/gh.json"
out="$(run verify)" || fail "verify failed: $out"
grep -q 'NEON_API_KEY: present' <<< "$out" && grep -q 'required reviewers = gnovoab' <<< "$out" && grep -q 'Neon project casino-uat: exists (cool-sun-123)' <<< "$out" || fail "verify report incomplete: $out"
! grep -q '^POST' "$tmp/s/calls" || fail "verify wrote"
for v in "$NEON_SECRET" "$RENDER_SECRET"; do ! grep -v '^::add-mask::' <<< "$out" | grep -q -- "$v" || fail "verify leaks a key"; done
pass "verify reports secret names, environment settings and resource names and ids, no value, no write"
echo "ALL PASS"
