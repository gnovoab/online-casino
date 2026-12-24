#!/usr/bin/env bash
# Static tests for .github/workflows/uat-provision.yml (ai-task-board#240). Offline; the workflow itself has never run when this lands.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"; WF="$ROOT/.github/workflows/uat-provision.yml"; LIB="$ROOT/casino/scripts/uat/uat-provision.sh"
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
NC="$(grep -vE '^[[:space:]]*#' "$WF")"
has() { grep -qE -- "$1" <<< "$NC"; }
job() { awk -v j="$1" '$0 == "  " j ":" {p = 1; next} p && /^  [a-z-]+:$/ {p = 0} p' <<< "$NC"; }
onblock="$(sed -n '/^on:/,/^permissions:/p' <<< "$NC")"
[ "$(grep -cE '^  [a-z_]+:' <<< "$onblock")" = 1 ] && grep -qE '^  workflow_dispatch:' <<< "$onblock" || fail "workflow_dispatch must be the only trigger"
! has 'pull_request|workflow_run|schedule:|push:|workflow_call' || fail "forbidden trigger"
pass "workflow_dispatch only"
# no free text: only two digests (validated by regex in the script) and two booleans
[ "$(grep -cE '^      [a-z_]+:$' <<< "$onblock")" = 4 ] || fail "exactly four inputs expected"
[ "$(grep -cE 'type: boolean' <<< "$onblock")" = 2 ] && [ "$(grep -cE 'type: string' <<< "$onblock")" = 2 ] || fail "inputs must be two digests and two booleans"
sed -n '/dry_run:/,/force_rotate:/p' <<< "$onblock" | grep -q 'default: true' || fail "dry_run must default to true"
sed -n '/force_rotate:/,$p' <<< "$onblock" | grep -q 'default: false' || fail "force_rotate must default to false"
fd="$(sed -n '/force_rotate:/,/default:/p' <<< "$onblock")"; for w in 'sessions end' 'identity hashes' 'RECORDED owner decision' 'mismatched key pair' 'force_rotate=true'; do grep -qF "$w" <<< "$fd" || fail "force_rotate description must warn: $w"; done
! grep -qiE 'force_[s]ecrets' <<< "$NC" || fail "the input is named force_rotate"
pass "four inputs: two digests, two booleans; dry_run defaults to true, force_rotate to false and carries the warning"
bad="$(grep -E '^\s*-?\s*uses:' <<< "$NC" | grep -vE 'uses: actions/[a-z-]+@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' || true)"; [ -z "$bad" ] || fail "action not first-party sha-pinned: $bad"
pass "every action is first-party and pinned to a full sha"
runs="$(awk '/^ *(- )?run: *[|>]/{match($0,/^ */); ind=RLENGTH; r=1; next} r{match($0,/^ */); if ($0 !~ /^ *$/ && RLENGTH<=ind) r=0} r && /\$\{\{/{print NR": "$0}' <<< "$NC")"
[ -z "$runs" ] || fail "expression inside a run block: $runs"
pass "no expression expansion inside run steps (inputs reach the script only through env)"
[ "$(grep -c 'secrets\.' <<< "$NC")" = 2 ] && grep -q 'secrets\.RENDER_API_KEY' <<< "$NC" && grep -q 'secrets\.NEON_API_KEY' <<< "$NC" || fail "exactly the two account keys may be read from secrets"
! job verify | grep -q 'secrets\.' || fail "verify must hold no secret"
[ "$(grep -cE '^    environment: uat-provision$' <<< "$NC")" = 1 ] && [ "$(grep -c 'environment:' <<< "$NC")" = 1 ] || fail "the environment must be named once, as the constant uat-provision"
! has 'environment: uat($|-release|-data)' || fail "wrong environment named"
job provision | grep -qE '^    environment: uat-provision$' || fail "provision must use environment uat-provision"
keystep="$(job provision | awk '/- name: Provision/{p=1} p')"
[ "$(grep -c 'secrets\.' <<< "$keystep")" = 2 ] && ! job provision | awk '/- name: Provision/{exit} {print}' | grep -q 'secrets\.' || fail "the keys live in the last step only"
! grep -qE 'uses:' <<< "$keystep" || fail "no action in the key step"
pass "keys: two secrets, only in the provision step of environment uat-provision; verify and the re-check step hold none"
! has 'upload-artifact|actions/cache|GITHUB_OUTPUT|GITHUB_ENV|outputs:' || fail "no artifact, cache, job output, GITHUB_OUTPUT or GITHUB_ENV"
! has 'ACTIONS_STEP_DEBUG|RUNNER_DEBUG' || fail "debug is checked by the script, not set here"
! has 'continue-on-error|set -x|secrets: inherit|workflow_dispatch:.*ref' || fail "unexpected construct"
for j in verify provision; do job "$j" | grep -qF 'refuse_debug' && [ "$(job "$j" | grep -cE '^          guard$')" -ge 1 ] || fail "$j must call refuse_debug and guard"; done
[ "$(grep -E '^          (guard|refuse_debug)$' <<< "$NC" | sed 's/ //g' | paste -sd' ' -)" = "guard refuse_debug guard refuse_debug" ] || fail "guard must run before refuse_debug in each checking step"
[ "$(grep -cE '^          provision$' <<< "$NC")" = 1 ] || fail "provision must be called once"
grep -qE '^  group: uat-hosted-ops$' <<< "$NC" && grep -qE '^  cancel-in-progress: false$' <<< "$NC" || fail "shared concurrency group uat-hosted-ops without cancel"
# tied to the siblings: the same group name as uat-deploy and uat-rollback (one serialized hosted-ops queue), cancel-in-progress false in each
mine="$(sed -n 's/^  group: //p' "$WF")"
for sib in uat-deploy uat-rollback; do sf="$ROOT/.github/workflows/$sib.yml"
  [ "$(sed -n 's/^  group: //p' "$sf")" = "$mine" ] && grep -qE '^  cancel-in-progress: false$' "$sf" || fail "concurrency group differs from $sib or it cancels"; done
[ "$(grep -c ': write$' <<< "$NC")" = 0 ] || fail "no write scope"
grep -qE 'DRY_RUN: \$\{\{ inputs.dry_run \}\}' <<< "$NC" && grep -qE 'FORCE_ROTATE: \$\{\{ inputs.force_rotate \}\}' <<< "$NC" || fail "booleans reach the script through env"
pass "debug refused, guard in each job, shared concurrency group, no artifact/cache/output, no write scope"
DOC="$ROOT/casino/docs/uat-provision.md"
ADR="$ROOT/casino/adr-008-hosted-uat-topology.md"
grep -qF 'issues/240#issuecomment-7970850587' "$DOC" && ! grep -qF 'NOT YET RECORDED' "$DOC" && ! grep -qiE 'force_[s]ecrets' "$DOC" || fail "docs: the recorded directive link is missing; the input is force_rotate"
! grep -qiE 'not[ -]in[ -]force|not[ -]yet[ -]recorded' "$DOC" "$ADR" || fail "docs or ADR still say the authority is not in force or not yet recorded"
! grep -qF '/blob/1a50475' "$DOC" && grep -qF 'blob/main/casino/adr-008-hosted-uat-topology.md#74-' "$DOC" || fail "docs: the ADR link must point at main, not a pinned head"
grep -qF 'only once the guard allow entries are applied; until then the owner dispatches by clicking' "$DOC" || fail "docs: agent dispatch must wait for the guard allow entries"
grep -qF 'secrets written, deploy failed or not live' "$DOC" && grep -qF 'redeploy through uat-deploy once the hooks are on uat' "$DOC" || fail "docs: recovery case for secrets written but deploy not live is missing"
grep -qF 'never resets the DB password' "$DOC" && grep -qF 'never resets the DB password' "$ADR" && ! grep -qF 'reset it only with' "$ADR" || fail "docs and ADR: force_rotate re-reads and never resets the DB password"
grep -qF 'owner acceptance pending; not covered by the #240 directive record' "$ADR" && ! grep -qF 'not yet built' <<< "$(grep -F 'uat-provision` workflow' "$ADR")" || fail "ADR: residual-risk wording or the stale not-yet-built line"
grep -qF 'force_rotate=true' "$DOC" && grep -qF 'recorded owner decision' "$DOC" && grep -qF 'sessions end' "$DOC" && grep -qF 'identity hashes break' "$DOC" || fail "docs: S15 recovery text missing"
pass "docs: recorded directive link present, S15 and deploy-not-live recovery, force_rotate warnings, no stale authority wording"
# the deploy wait: 120 polls of 5 s per service, two services, plus creates and the 60 s curl cap; the job timeout must exceed that and stay one bounded queue slot
grep -qE '^  WAIT_POLLS: "120"$' <<< "$NC" || fail "WAIT_POLLS 120 must be set in the workflow env"
to="$(job provision | sed -n 's/^    timeout-minutes: //p')"; [ "$to" -ge $(( 2 * 120 * 5 / 60 + 20 )) ] && [ "$to" -le 60 ] || fail "provision timeout ($to) must cover two 120-poll waits plus creates and stay at most 60"
pass "WAIT_POLLS 120 with a provision job timeout of $to minutes"
# the functions the workflow calls must resolve when the script is sourced (a rename here would otherwise only fail at run time)
for fn in guard refuse_debug verify_release provision; do [ "$(bash -c '. "$1"; type -t "$2"' _ "$LIB" "$fn")" = function ] || fail "function $fn does not resolve after sourcing the script"; done
pass "the functions called by the workflow resolve in the sourced script"
echo "ALL PASS"
