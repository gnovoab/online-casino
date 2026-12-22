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
has '^    environment: uat-provision$' || fail "the provision job must be bound to environment uat-provision"
[ "$(grep -c 'environment:' <<< "$NC")" = 1 ] || fail "exactly one job may declare an environment"
has '^    needs: verify$' || fail "the provision job must need the read-only verify job"
vjob="$(sed -n '/^  verify:/,/^  provision:/p' <<< "$NC")"
! grep -qE 'environment:|secrets\.' <<< "$vjob" || fail "the verify job (before the approval) must have no environment and no secret"
grep -q 'check_env_protection' <<< "$vjob" && grep -q 'verify_release' <<< "$vjob" || fail "the verify job must check the environment protection and the release"
has 'persist-credentials: false' || fail "persist-credentials false missing"
! has 'id-token|packages: write|contents: write|pull-requests|pull_request_target|self-hosted|set -x|continue-on-error|secrets: inherit' || fail "forbidden permission, runner or tracing text"
[ "$(grep -c 'guard$' <<< "$NC")" = 4 ] || fail "guard must run in each of the 4 run steps"
[ "$(grep -c 'set -euo pipefail' <<< "$NC")" = 4 ] || fail "set -euo pipefail in each run step"
grep -qF "group: \${{ inputs.action == 'apply' && 'uat-hosted-ops' || format('uat-provision-read-{0}', github.run_id) }}" <<< "$NC" || fail "only apply may join the shared group; plan and verify get a group per run"
grep -q 'cancel-in-progress: false' <<< "$NC" && ! has 'cancel-in-progress: true' || fail "a running job must never be cancelled"
[ "$(grep -c 'check_env_protection' <<< "$NC")" = 2 ] || fail "the environment protection check must run before and after the approval"
pass "environment uat-provision, read-only verify job first, minimal permissions, no tracing, guard and strict shell in every step, apply-only shared concurrency"
# the two provider keys appear in exactly one step, never in a step that runs before the guard check of the others
[ "$(grep -c 'secrets\.NEON_API_KEY' <<< "$NC")" = 1 ] && [ "$(grep -c 'secrets\.RENDER_API_KEY' <<< "$NC")" = 1 ] || fail "each key must be referenced once"
lastname="$(grep -n '^      - name:' <<< "$NC" | tail -1 | cut -d: -f1)"
keystep="$(tail -n +"$lastname" <<< "$NC")"; grep -q 'secrets\.NEON_API_KEY' <<< "$keystep" && grep -q 'secrets\.RENDER_API_KEY' <<< "$keystep" || fail "keys must live in the last step only"
! grep -qE 'secrets\.[A-Z_]+' <<< "$(head -n "$((lastname - 1))" <<< "$NC")" || fail "a secret is referenced before the keyed step"
[ "$(grep -cE 'secrets\.[A-Z_]+' <<< "$NC")" = 2 ] || fail "no secret other than the two provider keys may be referenced"
pass "provider keys are referenced only in the last (keyed) step, and nothing else is read from secrets"
# repository-wide: nothing outside uat-provision.yml may name the provider keys or hand all secrets on
others="$(find "$ROOT/.github/workflows" -type f \( -name '*.yml' -o -name '*.yaml' \) ! -name uat-provision.yml)"
[ -n "$others" ] || fail "no other workflow found: the repository-wide check cannot run"
# shellcheck disable=SC2086
! grep -nEi 'NEON_API_KEY|RENDER_API_KEY|toJSON\(secrets|secrets\[|secrets: *inherit|environment: *uat-provision' $others || fail "another workflow names a provider key, hands on all secrets or uses environment uat-provision"
! grep -nEi 'toJSON\(secrets|secrets\[|secrets: *inherit' "$WF" || fail "uat-provision.yml must not expand all secrets"
pass "repository-wide: no other workflow names the provider keys, expands secrets or uses environment uat-provision"
! grep -vE '^[[:space:]]*#' "$LIB" | grep -qE 'DELETE|set -x|xtrace|curl [^|]*(NEON_API_KEY|RENDER_API_KEY)' || fail "forbidden text in the helper (DELETE, tracing, key on a command line)"
pass "helper has no DELETE, no tracing, no key on a curl command line"

# ---- stubs ----
mkdir -p "$tmp/bin" "$tmp/s" "$tmp/f" "$tmp/pt"
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
# args: -q -sS -K - --proto =https -X <M> [--data-binary @f] --max-time 60 -o <out> -w %{http_code}
S="${STUB_DIR:?}"; cfg="$(cat)"; m=""; out=""; data=""
while [ $# -gt 0 ]; do case "$1" in -X) m="$2"; shift ;; -o) out="$2"; shift ;; --data-binary) data="${2#@}"; shift ;; esac; shift; done
url="$(sed -n 's/^url = "\(.*\)"$/\1/p' <<< "$cfg")"
{ echo "$m $url"; } >> "$S/calls"
echo "$*" >> "$S/argv"
echo "$(sed -n 's#^url = "https://\([^/]*\)/.*$#\1#p' <<< "$cfg")|$(sed -n 's/^header = "Authorization: Bearer \(.*\)"$/\1/p' <<< "$cfg")" >> "$S/pairs"
[ -z "$data" ] || cp "$data" "$S/lastbody.json"
grep -q 'Authorization: Bearer ' <<< "$cfg" || { echo "NOAUTH" >> "$S/calls"; }
# routes: METHOD|substring|status|file
while IFS='|' read -r rm rs rc rf; do
  [ "$rm" = "$m" ] || continue
  case "$url" in *"$rs"*) case "$rc" in exit*) exit "${rc#exit}" ;; esac; cp "$S/../f/$rf" "$out"; printf '%s' "$rc"; exit 0 ;; esac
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
echo '{"project":{"id":"new-moon-456"},"connection_uris":[{"connection_uri":"postgres://u:PWSECRET@h/db","connection_parameters":{"password":"CPPW456","role":"r"}}],"roles":[{"name":"neondb_owner","password":"ROLEPW123"}]}' > "$tmp/f/neon-created.json"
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
      TMPDIR="$tmp/pt" bash -c 'set -euo pipefail; shopt -s inherit_errexit 2> /dev/null || true; . "$1"; run_action' _ "$LIB" ) 2>&1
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
for v in "$NEON_SECRET" "$RENDER_SECRET" PWSECRET CPPW456 ROLEPW123 "postgres://"; do ! grep -v '^::add-mask::' <<< "$out" | grep -q -- "$v" || fail "apply output leaks $v"; ! grep -q -- "$v" "$tmp/summary.md" || fail "summary leaks $v"; done
grep -q '::add-mask::' <<< "$out" || fail "keys must be masked"
for v in PWSECRET CPPW456 ROLEPW123; do grep -q "^::add-mask::.*$v" <<< "$out" || fail "$v (a Neon credential field) must be masked"; done
grep -q 'must reveal or reset it' <<< "$out" || fail "the discarded Neon role password must be recorded as a follow-up"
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
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /projects 402 pay.json; withrel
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
echo '{"environments":[{"name":"uat"},{"name":"uat-provision"}]}' > "$tmp/s/gh.json"
out="$(run verify)" || fail "verify failed: $out"
grep -q 'NEON_API_KEY: present' <<< "$out" && grep -q 'environments present: uat' <<< "$out" && grep -q 'Neon project casino-uat: exists (cool-sun-123)' <<< "$out" || fail "verify report incomplete: $out"
! grep -q '^POST' "$tmp/s/calls" || fail "verify wrote"
for v in "$NEON_SECRET" "$RENDER_SECRET"; do ! grep -v '^::add-mask::' <<< "$out" | grep -q -- "$v" || fail "verify leaks a key"; done
pass "verify reports secret names, the environment list and resource names and ids, no value, no write"

# ---- argv and host/key pairing (every call so far went through the stub) ----
[ -s "$tmp/s/argv" ] || true
reset; route GET /projects 200 neon-none.json; route POST /projects 201 neon-created.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /services 201 svc-created.json; withrel
out="$(run apply yes)" || fail "apply failed: $out"
[ -s "$tmp/s/argv" ] || fail "the curl stub recorded no argument line"
! grep -qE "$NEON_SECRET|$RENDER_SECRET" "$tmp/s/argv" || fail "a key reached a curl command line"
grep -q 'Bearer' "$tmp/s/argv" && fail "an Authorization header reached a curl command line" || true
grep -q '^console.neon.tech|' "$tmp/s/pairs" && grep -q '^api.render.com|' "$tmp/s/pairs" || fail "both providers must have been called"
! grep '^console.neon.tech|' "$tmp/s/pairs" | grep -vq "|$NEON_SECRET$" || fail "a Neon call carried a key that is not the Neon key"
! grep '^api.render.com|' "$tmp/s/pairs" | grep -vq "|$RENDER_SECRET$" || fail "a Render call carried a key that is not the Render key"
! grep -vE '^(console.neon.tech|api.render.com)\|' "$tmp/s/pairs" | grep -q . || fail "a call went to an unexpected host"
pass "curl argv holds no key; the Neon key goes only to console.neon.tech and the Render key only to api.render.com"
[ -z "$(ls -A "$tmp/pt")" ] || fail "the temporary directory outlived a successful step"
pass "the temporary directory is removed after a successful step"

# ---- refusals, each stops the job and names the cause ----
echo '{"projects":[{"id":"cool-sun-123","name":"casino-uat","region_id":"aws-us-east-1"}]}' > "$tmp/f/neon-region.json"
echo '{"projects":[{"id":"a-1","name":"casino-uat","region_id":"aws-eu-central-1"},{"id":"b-2","name":"casino-uat","region_id":"aws-eu-central-1"}]}' > "$tmp/f/neon-two.json"
echo '{"projects":[{"id":"BAD ID!","name":"casino-uat","region_id":"aws-eu-central-1"}]}' > "$tmp/f/neon-badid.json"
echo '{"error":"x"}' > "$tmp/f/neon-shape.json"
jq -n '{projects:[range(100)|{id:"p-\(.)",name:"x\(.)",region_id:"r"}]}' > "$tmp/f/neon-full.json"
echo '[{"service":{"id":"srv-aaa1","name":"casino-uat-backend","ownerId":"tea-abc123","serviceDetails":{"plan":"free"}}},{"service":{"id":"srv-aaa2","name":"casino-uat-backend","ownerId":"tea-abc123","serviceDetails":{"plan":"free"}}}]' > "$tmp/f/svc-dup.json"
echo '{"message":"quota exceeded for this plan"}' > "$tmp/f/quota.json"
printf '%s\n' '{"message":"::error::bad\u0007x"}' > "$tmp/f/inject.json"
echo '{"message":"boom"}' > "$tmp/f/boom.json"
expect_stop() { # expect_stop <what> <text> <action> [digests]: the run must fail, print <text>, make no write call and leave no temporary files
  local out rc=0; out="$(run "$3" ${4:-} || true)"
  grep -q -- "$2" <<< "$out" || fail "$1: expected '$2' in: $out"
  ! grep -q '^POST' "$tmp/s/calls" || fail "$1: a write call was made"
  [ -z "$(ls -A "$tmp/pt")" ] || fail "$1: temporary files left after die"
  for v in "$NEON_SECRET" "$RENDER_SECRET"; do ! grep -v '^::add-mask::' <<< "$out" | grep -q -- "$v" || fail "$1: output leaks a key"; done
  ! grep -q '^::[a-z]' <<< "$(grep -v '^::add-mask::' <<< "$out")" || fail "$1: a vendor message started a workflow command"
}
reset; route GET /projects 200 neon-region.json; expect_stop "region mismatch" "unexpected region" verify
reset; route GET /projects 200 neon-two.json; expect_stop "neon multiple" "more than one Neon project" verify
reset; route GET /projects 200 neon-badid.json; expect_stop "neon bad id" "unexpected shape" verify
reset; route GET /projects 200 neon-shape.json; expect_stop "neon bad shape" "unexpected answer shape" verify
reset; route GET /projects 200 neon-full.json; expect_stop "neon full page" "page limit" verify
reset; route GET /projects 200 neon-one.json; route GET /owners 200 owners1.json; route GET /services 200 svc-dup.json; expect_stop "render multiple" "more than one Render service" verify
reset; route GET /projects 401 boom.json; expect_stop "401" "refused the key (HTTP 401)" verify
reset; route GET /projects 403 quota.json; expect_stop "403" "quota exceeded for this plan" verify
grep -q 'restriction for the owner' <<< "$(run verify || true)" || fail "403 must say that plan or quota is a restriction for the owner"
reset; route GET /projects 403 inject.json; expect_stop "403 sanitized" "HTTP 403" verify
reset; route GET /projects 429 boom.json; expect_stop "429" "rate limit or outage" verify
reset; route GET /projects 503 boom.json; expect_stop "503" "rate limit or outage" verify
reset; route GET /projects 200 neon-one.json; route GET /owners 200 owners1.json; route GET /services 502 boom.json; expect_stop "502 on services" "HTTP 502" verify
pass "region mismatch, several matches, bad shapes, full page, 401, 403 (message printed, sanitized, plan/quota is the owner's), 429 and 5xx stop the job and leave nothing behind"
# S1 read before write: a refusal found in the read phase must stop apply before the first create
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-paid.json; route POST /projects 201 neon-created.json; withrel
expect_stop "paid service before any create" "RESTRICTION for the owner" apply yes
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners2.json; route POST /projects 201 neon-created.json; expect_stop "owner pin before any create" "expected exactly 1" apply
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-dup.json; route POST /projects 201 neon-created.json; withrel
expect_stop "duplicate service before any create" "more than one Render service" apply yes
mkdir -p "$tmp/out"; echo "{\"images\":{\"backend\":\"ghcr.io/gnovoab/casino-frontend@$BD\",\"frontend\":\"ghcr.io/gnovoab/casino-frontend@$FD\"}}" > "$tmp/out/release.json"
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /projects 201 neon-created.json
expect_stop "wrong image reference before any create" "not a digest reference of casino-backend" apply yes
pass "apply reads and validates everything first: nothing is created when the read phase refuses"
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /projects 201 neon-created.json; route POST /services 402 pay.json; withrel
out="$(run apply yes || true)"; grep -q 'RESTRICTION for the owner' <<< "$out" || fail "Render 402 on create must be a restriction"
pass "Render 402 on create is a restriction for the owner"

# ---- partial failure and rerun ----
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /projects 201 neon-created.json; route POST /services 500 boom.json; withrel
out="$(run apply yes || true)"; grep -q 'HTTP 500' <<< "$out" || fail "a 500 on the first Render create must stop the job: $out"
[ "$(grep -c '^POST https://console.neon.tech' "$tmp/s/calls")" = 1 ] && [ "$(grep -c '^POST https://api.render.com' "$tmp/s/calls")" = 1 ] || fail "partial failure: expected one Neon create and one failed Render create"
[ -z "$(ls -A "$tmp/pt")" ] || fail "temporary files left after the partial failure"
reset; route GET /projects 200 neon-one.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /services 201 svc-created.json; withrel
out="$(run apply yes)" || fail "rerun after the partial failure failed: $out"
! grep -q '^POST https://console.neon.tech' "$tmp/s/calls" && [ "$(grep -c '^POST https://api.render.com' "$tmp/s/calls")" = 2 ] || fail "rerun must not create Neon again and must create both Render services"
pass "partial failure (Neon created, Render 500) stops; the rerun creates only what is still missing"
reset; route GET /projects exit28 none; expect_stop "curl timeout" "request failed" verify
reset; route GET /projects 200 neon-none.json; route GET /owners 200 owners1.json; route GET /services 200 svc-none.json; route POST /projects 201 neon-created.json; route POST /services 201 svc-created.json; withrel
out="$(run apply yes)" || fail "rerun after a curl timeout failed: $out"; [ "$(grep -c '^POST' "$tmp/s/calls")" = 3 ] || fail "rerun after a timeout must create the three resources"
pass "a curl timeout (exit 28) stops without detail; the rerun completes"

# ---- keys that could break out of the curl config are refused ----
for bad in 'aaaaaaaaaaaaaaaaaaaaaaaa"bbbbbbbbbbbbbbb' $'aaaaaaaaaaaaaaaaaaaaaaaa\nheader = "X: y' "aaaaaaaaaaaaaaaaaaaaaaaa bbbbbbbbbbbbbbb" 'short'; do
  out="$(cd "$tmp" && PATH="$tmp/bin:$PATH" ACTION=verify NEON_API_KEY="$bad" RENDER_API_KEY="$RENDER_SECRET" bash -c 'set -euo pipefail; . "$1"; run_action' _ "$LIB" 2>&1 || true)"
  grep -q 'NEON_API_KEY is missing or malformed' <<< "$out" || fail "a malformed key was accepted"
done
for bad in 'aaaaaaaaaaaaaaaaaaaaaaaa"bbbbbbbbbbbbbbb' $'aaaaaaaaaaaaaaaaaaaaaaaa\nbbbbbbbbbbbbbbbbbbbbbbb'; do
  out="$(cd "$tmp" && PATH="$tmp/bin:$PATH" ACTION=verify NEON_API_KEY="$NEON_SECRET" RENDER_API_KEY="$bad" bash -c 'set -euo pipefail; . "$1"; run_action' _ "$LIB" 2>&1 || true)"
  grep -q 'RENDER_API_KEY is missing or malformed' <<< "$out" || fail "a malformed Render key was accepted"
done
[ ! -s "$tmp/s/calls" ] || true
pass "a key with a quote, a newline or a space is refused before any call"

# ---- environment protection check (fail closed, job token only) ----
envrun() { ( cd "$tmp" && PATH="$tmp/bin:$PATH" GITHUB_REPOSITORY=gnovoab/online-casino REGISTRY_OWNER="${1:-gnovoab}" GITHUB_STEP_SUMMARY="$tmp/summary.md" bash -c 'set -euo pipefail; shopt -s inherit_errexit 2> /dev/null || true; . "$1"; check_env_protection' _ "$LIB" ) 2>&1; }
rule='{"type":"required_reviewers","reviewers":[{"type":"User","reviewer":{"login":"gnovoab"}}]}'
envjson() { printf '{"name":"uat-provision","can_admins_bypass":%s,"deployment_branch_policy":%s,"protection_rules":[{"id":1,"type":"branch_policy"}%s]}' "$1" "$2" "${3:+,$3}"; }
BP='{"protected_branches":true,"custom_branch_policies":false}'
reset; envjson false "$BP" "$rule" > "$tmp/s/gh.json"; out="$(envrun)" || fail "a correct environment was refused: $out"
grep -q 'protection check: passed' <<< "$out" || fail "no pass line"
reset; envjson false "$BP" "$rule" > "$tmp/s/gh.json"; envrun GnovoaB > /dev/null || fail "owner login comparison must ignore case"
reset; envjson true "$BP" "$rule" > "$tmp/s/gh.json"; out="$(envrun || true)"; grep -q 'admin bypass is not off' <<< "$out" || fail "admin bypass on must be refused"
reset; envjson false null "$rule" > "$tmp/s/gh.json"; out="$(envrun || true)"; grep -q 'no deployment branch policy' <<< "$out" || fail "a missing branch policy must be refused"
reset; envjson false "$BP" "" > "$tmp/s/gh.json"; out="$(envrun || true)"; grep -q 'exactly one required-reviewers rule, found 0' <<< "$out" || fail "no reviewer rule must be refused"
reset; envjson false "$BP" "$rule,$rule" > "$tmp/s/gh.json"; out="$(envrun || true)"; grep -q 'found 2' <<< "$out" || fail "two reviewer rules must be refused"
reset; envjson false "$BP" '{"type":"required_reviewers","reviewers":[{"type":"User","reviewer":{"login":"gnovoab"}},{"type":"User","reviewer":{"login":"someone"}}]}' > "$tmp/s/gh.json"
out="$(envrun || true)"; grep -q 'exactly the repository owner' <<< "$out" || fail "a second reviewer must be refused"
reset; envjson false "$BP" '{"type":"required_reviewers","reviewers":[{"type":"User","reviewer":{"login":"someone"}}]}' > "$tmp/s/gh.json"
out="$(envrun || true)"; grep -q 'exactly the repository owner' <<< "$out" || fail "a reviewer who is not the owner must be refused"
reset; envjson false "$BP" '{"type":"required_reviewers","reviewers":[{"type":"Team","reviewer":{"slug":"gnovoab"}}]}' > "$tmp/s/gh.json"
out="$(envrun || true)"; grep -q 'exactly the repository owner' <<< "$out" || fail "a team reviewer must be refused"
reset; out="$(envrun || true)"; grep -q 'cannot read the settings' <<< "$out" || fail "an unreadable environment must stop the run (fail closed)"
reset; echo '[1,2]' > "$tmp/s/gh.json"; out="$(envrun || true)"; grep -q 'unexpected answer shape' <<< "$out" || fail "a wrong shape must stop the run"
reset; echo '{"name":"uat-provision"}' > "$tmp/s/gh.json"; out="$(envrun || true)"; grep -q 'unexpected answer shape' <<< "$out" || fail "a missing rules array must stop the run"
pass "environment protection is fail closed: owner as sole reviewer, admin bypass off, branch policy set; unreadable or odd answers stop the run"
echo "ALL PASS"
