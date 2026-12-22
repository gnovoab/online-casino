#!/usr/bin/env bash
# Offline tests for uat-setup-check (ai-task-board#240, #317): fixture JSON, no network, no credential.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
CHK="$ROOT/casino/scripts/uat/uat-setup-check.sh"; WF="$ROOT/.github/workflows/uat-setup-check.yml"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-setup-test.XXXXXX")"; trap 'rm -rf "$tmp"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
OK='[{"type":"User","reviewer":{"login":"gnovoab","id":6390215}}]'
POL='{"protected_branches":true,"custom_branch_policies":false}'
# mkenv <reviewers> <bypass> <policy> <prevent_self_review> -> environments.json with one uat-release environment
mkenv() { jq -n --argjson r "$1" --argjson b "$2" --argjson p "$3" --argjson s "$4" '{total_count: 1, environments: [{name: "uat-release", can_admins_bypass: $b,
  protection_rules: [{type: "required_reviewers", prevent_self_review: $s, reviewers: $r}], deployment_branch_policy: $p}]}' > "$tmp/e.json"; }
echo '[]' > "$tmp/rs.json"
# t <name> <expected exit> <fragment>...: run the check with EN EX TD (UAT_ENABLED, UAT_EXPIRES_ON, TODAY) against $tmp/e.json, $tmp/rs.json
t() {
  local n="$1" want="$2" rc=0 f; shift 2
  UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON="${EX-2027-01-20}" TODAY="${TD-2026-12-22}" bash "$CHK" check "$tmp/e.json" "$tmp/rs.json" > "$tmp/o" 2>&1 || rc=$?
  [ "$rc" = "$want" ] || { cat "$tmp/o" >&2; fail "$n exit $rc, wanted $want"; }
  for f in "$@"; do grep -qF -- "$f" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n lacks: $f"; }; done
  echo "PASS: $n"
}
mkenv "$OK" false "$POL" false
t "correct" 0 "DONE: UAT setup is correct" "Nothing needed from you." "Days remaining: 29" "equivalent to main only only while main is protected; branch protection details not checked" "Not checked: branch protection details (strict, enforce_admins, required checks), secrets, rulesets bypass details"
! grep -q '^| ' "$tmp/o" || fail "correct report must have no rows"
mkenv '[]' false "$POL" false;  t "missing reviewer" 1 "WAITING ON YOU" "| required reviewer |" "| none |"
mkenv "$OK" true "$POL" false;  t "admin bypass true" 1 "| admin bypass |" "Allow administrators to bypass"
mkenv '[{"type":"User","reviewer":{"login":"someone","id":1}}]' false "$POL" false; t "wrong reviewer" 1 "| User someone (1) |"
mkenv '[{"type":"User","reviewer":{"login":"gnovoab","id":6390215}},{"type":"User","reviewer":{"login":"x","id":2}}]' false "$POL" false; t "extra reviewer" 1 "| required reviewer |"
mkenv '[{"type":"User","reviewer":{"login":"gnovoab","id":7}}]' false "$POL" false; t "right login, wrong id" 1 "| required reviewer |"
mkenv "$OK" false '{"protected_branches":false,"custom_branch_policies":true}' false; t "custom policy" 1 "custom branch policy"
mkenv "$OK" false null false;   t "no branch policy" 1 "all branches"
mkenv "$OK" false "$POL" true;  t "prevent self-review on" 1 "| prevent self-review |"
echo '{"environments":[{"name":"other"}]}' > "$tmp/e.json"; t "environment missing" 1 "| environment uat-release |" "missing"
mkenv "$OK" false "$POL" false
EN=false t "kill switch" 1 "| UAT_ENABLED |" "kill switch"
EN= t "UAT_ENABLED empty" 1 "not set"
EX=2026-12-21 t "past date" 1 "(expired)"
EX=2027-02-01 t "beyond backstop" 1 "at most 2027-01-31"
EX=2027-01-31 t "backstop date allowed" 0 "Days remaining: 40"
EX=2027-02-30 t "impossible date" 1 "| UAT_EXPIRES_ON |"
EX= t "date unset" 1 "not set"
EX=soon t "date garbage" 1 "| soon |"
EX=2026-12-27 t "5 days left warns" 0 "WAITING ON YOU: UAT window ends in 5 day(s)" "(5 left)" "Ask: renew UAT_EXPIRES_ON"
EX=2026-12-28 t "6 days left is quiet" 0 "DONE: UAT setup is correct"
EX=2026-12-22 t "last day warns" 0 "(0 left)"
EX=2027-01-05 TD=2026-12-31 t "year boundary days" 0 "Days remaining: 5"
echo '[{"id":9,"name":"extra"}]' > "$tmp/rs.json"; t "unexpected ruleset" 1 "| extra (id 9) |"
echo '[]' > "$tmp/rs.json"
echo 'not json' > "$tmp/e.json";   t "malformed environments" 1 "BLOCKED"
: > "$tmp/e.json";                 t "empty environments body" 1 "BLOCKED" "Not checked: everything"
echo '{"message":"Not Found"}' > "$tmp/e.json"; t "API error object" 1 "BLOCKED"
mkenv "$OK" false "$POL" false; : > "$tmp/rs.json"; t "empty rulesets body" 1 "BLOCKED"
echo '[]' > "$tmp/rs.json"
jq 'del(.environments[0].can_admins_bypass)' <<< "$(mkenv "$OK" false "$POL" false; cat "$tmp/e.json")" > "$tmp/e2.json"; mv "$tmp/e2.json" "$tmp/e.json"; t "missing field fails closed" 1 "BLOCKED"
# ---- static: workflow shape ----
NC="$(grep -vE '^[[:space:]]*#' "$WF")"
has() { grep -qE -- "$1" <<< "$NC"; }
has '^  workflow_dispatch:' && has '^  workflow_call:' || fail "needs workflow_dispatch and workflow_call"
! has 'pull_request|schedule:|workflow_run|secrets\.|environment:|: write|write-all|continue-on-error' || fail "forbidden trigger, secret, environment key or write scope"
[ "$(grep -cE '^ *contents: read$' <<< "$NC")" = 2 ] || fail "contents: read at top level and job level"
bad="$(grep -E '^\s*-?\s*uses:' <<< "$NC" | grep -vE 'uses: actions/[A-Za-z0-9._-]+@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' || true)"; [ -z "$bad" ] || fail "action not first-party and sha-pinned: $bad"
! awk '/^ *(- )?run:/{r=1} r && /\$\{\{/{f=1} END{exit !f}' <<< "$NC" || fail "expression inside a run block"
! grep -riq 'CASINO_GUARD_TEST' "$ROOT/.github" || fail "CASINO_GUARD_TEST under .github"
echo "PASS: workflow is credential-free, read-only, first-party and sha-pinned"
