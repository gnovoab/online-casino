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
  UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON="${EX-2027-01-20}" TODAY="${TD-2026-12-22}" GITHUB_REF=refs/heads/main GITHUB_SHA=abc123 bash "$CHK" check "$tmp/e.json" "$tmp/rs.json" > "$tmp/o" 2>&1 || rc=$?
  [ "$rc" = "$want" ] || { cat "$tmp/o" >&2; fail "$n exit $rc, wanted $want"; }
  for f in "$@"; do grep -qF -- "$f" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n lacks: $f"; }; done
  echo "PASS: $n"
}
mkenv "$OK" false "$POL" false
t "correct" 0 "DONE: the checked UAT settings are correct (see Not checked)" "Nothing needed from you." "Days remaining: 29" "equivalent to main only, and only while main is protected; branch protection details not checked" "Accepted setting: prevent self-review = off until the agent dispatch identity (#276) exists." "Run: ref refs/heads/main, sha abc123" "Not checked: branch protection details (strict, enforce_admins, required checks), secrets, rulesets bypass details, environment-scoped variables (would override for the publish job)." "Not checked: main being the only protected branch"
! grep -q '^| ' "$tmp/o" || fail "correct report must have no rows"
mkenv '[]' false "$POL" false;  t "missing reviewer" 1 "WAITING ON YOU" "| required reviewer |" "| none |" "equivalent to main only, and only while main is protected" "prevent self-review = off"
mkenv "$OK" true "$POL" false;  t "admin bypass true" 1 "| admin bypass |" "Allow administrators to bypass"
mkenv '[{"type":"User","reviewer":{"login":"someone","id":1}}]' false "$POL" false; t "wrong reviewer" 1 "| User someone (1) |"
mkenv '[{"type":"User","reviewer":{"login":"gnovoab","id":6390215}},{"type":"User","reviewer":{"login":"x","id":2}}]' false "$POL" false; t "extra reviewer" 1 "| required reviewer |"
mkenv '[{"type":"User","reviewer":{"login":"gnovoab","id":7}}]' false "$POL" false; t "right login, wrong id" 1 "| required reviewer |"
mkenv "$OK" false '{"protected_branches":false,"custom_branch_policies":true}' false; t "custom policy" 1 "custom branch policy"
mkenv "$OK" false null false;   t "no branch policy" 1 "all branches"
mkenv "$OK" false "$POL" true;  t "prevent self-review on" 1 "| prevent self-review |"
echo '{"environments":[{"name":"other"}]}' > "$tmp/e.json"; t "environment missing" 1 "| environment uat-release |" "missing"
mkenv "$OK" false "$POL" false
EN=false t "kill switch" 1 "| UAT_ENABLED |" "not exactly true"
EN= t "UAT_ENABLED empty" 1 "not set"
EX=2026-12-21 t "past date" 1 "(expired)"
EX=2027-02-01 t "beyond backstop" 1 "at most 2027-01-31"
EX=2027-01-31 t "backstop date allowed" 0 "Days remaining: 40"
EX=2027-02-30 t "impossible date" 1 "| UAT_EXPIRES_ON |"
EX= t "date unset" 1 "not set"
EX=soon t "date garbage" 1 "| soon |"
EX=2026-12-27 t "5 days left warns" 0 "WAITING ON YOU: UAT window ends in 5 day(s)" "(5 left)" "Ask: renew UAT_EXPIRES_ON" "::warning::UAT window ends soon"
EX=2026-12-28 t "6 days left is quiet" 0 "DONE: the checked UAT settings are correct"
! grep -q '::warning::' "$tmp/o" || fail "6 days left must not warn"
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
mkenv "$OK" false "$POL" false
mkenv "$OK" false '{"protected_branches":true,"custom_branch_policies":true}' false; t "both policies true" 1 "BLOCKED" "Re-run once; if it repeats, DevOps looks."
mkenv "$OK" false '{"protected_branches":"yes","custom_branch_policies":false}' false; t "non-boolean policy" 1 "BLOCKED"
mkenv "$OK" false '{"protected_branches":false,"custom_branch_policies":false}' false; t "neither policy" 1 "BLOCKED"
mkenv "$OK" false "$POL" '"no"'; t "non-boolean prevent_self_review" 1 "BLOCKED"
mkenv "$OK" false "$POL" null;   t "missing prevent_self_review" 1 "BLOCKED"
mkenv '[{"type":"Team","reviewer":{"slug":"core","id":3}}]' false "$POL" false; t "team reviewer" 1 "| required reviewer |"
jq '.environments[0].protection_rules=[]' <<< "$(mkenv "$OK" false "$POL" false; cat "$tmp/e.json")" > "$tmp/e2.json"; mv "$tmp/e2.json" "$tmp/e.json"; t "protection_rules empty" 1 "| none |" "equivalent to main only, and only while main is protected"
mkenv "$OK" false "$POL" false; jq '.environments[0].protection_rules="x"' "$tmp/e.json" > "$tmp/e2.json"; mv "$tmp/e2.json" "$tmp/e.json"; t "protection_rules not an array" 1 "BLOCKED"
mkenv "$OK" false "$POL" false; jq 'del(.environments[0].protection_rules)' "$tmp/e.json" > "$tmp/e2.json"; mv "$tmp/e2.json" "$tmp/e.json"; t "protection_rules missing" 1 "BLOCKED"
mkenv "$OK" false "$POL" false; jq 'del(.environments[0].deployment_branch_policy)' "$tmp/e.json" > "$tmp/e2.json"; mv "$tmp/e2.json" "$tmp/e.json"; t "deployment_branch_policy key absent" 1 "BLOCKED"
mkenv "$OK" false "$POL" false
echo '[1,"x"]' > "$tmp/rs.json"; t "non-object ruleset entries" 1 "BLOCKED"
echo '[]' > "$tmp/rs.json"
# ---- run path: stub gh and date on PATH ----
mkdir "$tmp/bin"; mkenv "$OK" false "$POL" false; cp "$tmp/e.json" "$tmp/ok-e.json"
printf '#!/usr/bin/env bash\necho "gh: Resource not accessible by integration (HTTP 403)" >&2; echo "{secret-body}"; exit 1\n' > "$tmp/bin/gh-fail"
printf '#!/usr/bin/env bash\ncase "$*" in *environments*) cat "%s";; *rulesets*) echo "[]";; *) exit 2;; esac\n' "$tmp/ok-e.json" > "$tmp/bin/gh-ok"
printf '#!/usr/bin/env bash\necho 2026-12-22\n' > "$tmp/bin/date"; chmod +x "$tmp/bin/"*
runp() { # runp <gh stub name> <want exit>
  local rc=0; cp "$tmp/bin/$1" "$tmp/bin/gh"; : > "$tmp/sum"
  PATH="$tmp/bin:$PATH" GH_TOKEN=x GITHUB_REPOSITORY=o/r UAT_ENABLED=true UAT_EXPIRES_ON=2027-01-20 GITHUB_STEP_SUMMARY="$tmp/sum" bash "$CHK" run > "$tmp/o" 2>&1 || rc=$?
  [ "$rc" = "$2" ] || { cat "$tmp/o" >&2; fail "run $1 exit $rc, wanted $2"; }
}
runp gh-fail 1; grep -qF "BLOCKED" "$tmp/o" && grep -qF "HTTP 403" "$tmp/o" && grep -qF "BLOCKED" "$tmp/sum" || fail "run with failing gh must be BLOCKED with the cause"
! grep -qF "secret-body" "$tmp/o" || fail "raw body leaked into the report"
echo "PASS: run path, gh fails"
runp gh-ok 0; grep -qF "DONE: the checked UAT settings are correct" "$tmp/o" && grep -qF "DONE: the checked" "$tmp/sum" || fail "run with fixtures must be DONE and reach the step summary"
echo "PASS: run path, fixtures"
# ---- static: workflow shape ----
NC="$(grep -vE '^[[:space:]]*#' "$WF")"
has() { grep -qE -- "$1" <<< "$NC"; }
[ "$(awk '/^on:/{o=1;next} /^[^ #]/{o=0} o && /^  [a-z_]+:/{sub(/:.*/,"");gsub(/ /,"");print}' <<< "$NC" | sort | tr '\n' ' ')" = "workflow_call workflow_dispatch " ] || fail "on: keys must be exactly workflow_dispatch and workflow_call"
! has 'pull_request|schedule:|workflow_run|environment:|: write|write-all|read-all|continue-on-error' || fail "forbidden trigger, environment key or write scope"
! has '(^|[^A-Za-z_])secrets([^A-Za-z_]|$)' || fail "secrets must not appear (no secrets.X, secrets: inherit, secrets[...])"
[ -z "$(grep -E ': (read|write|none)$' <<< "$NC" | grep -vE '^ *contents: read$' || true)" ] || fail "the only permissions entries may be contents: read"
SC="$(grep -vE '^[[:space:]]*#' "$CHK")"
! grep -qE '(^|[[:space:]])(-X|--method|--field|-f|-F)([[:space:]]|$)|curl|wget|GITHUB_OUTPUT|GITHUB_ENV' <<< "$SC" || fail "script must not write, call other tools or use GITHUB_OUTPUT/GITHUB_ENV"
[ "$(grep -cE '^ *contents: read$' <<< "$NC")" = 2 ] || fail "contents: read at top level and job level"
bad="$(grep -E '^\s*-?\s*uses:' <<< "$NC" | grep -vE 'uses: actions/[A-Za-z0-9._-]+@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' || true)"; [ -z "$bad" ] || fail "action not first-party and sha-pinned: $bad"
! awk '/^ *(- )?run:/{r=1} r && /\$\{\{/{f=1} END{exit !f}' <<< "$NC" || fail "expression inside a run block"
! grep -riq 'CASINO_GUARD_TEST' "$ROOT/.github" || fail "CASINO_GUARD_TEST under .github"
echo "PASS: workflow is credential-free, read-only, first-party and sha-pinned"
