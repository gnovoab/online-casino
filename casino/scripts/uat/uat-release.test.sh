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
# expect_fail <name> <die message fragment> <command...>: must fail AND print the fragment (a different failure does not count).
expect_fail() { local n="$1" m="$2"; shift 2; if ("$@") > "$tmp/o" 2>&1; then fail "$n unexpectedly passed"; fi; grep -qF -- "$m" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n failed for another reason (wanted: $m)"; }; pass "$n"; }
expect_ok() { local n="$1"; shift; ("$@") > "$tmp/o" 2>&1 || { cat "$tmp/o" >&2; fail "$n failed"; }; pass "$n"; }
# shellcheck source=uat-release.sh
. "$LIB"
# The comment-free workflow is captured once; every check reads it through a here-string (no pipe-to-grep -q SIGPIPE under pipefail).
NC="$(grep -vE '^[[:space:]]*#' "$WF")"
has() { grep -qE -- "$1" <<< "$NC"; }
count() { grep -cE -- "$1" <<< "$NC" || true; }
job() { awk -v j="$1" '$0 == "  " j ":" {p = 1; next} p && /^  [a-z-]+:$/ {p = 0} p' <<< "$NC"; }
jhas() { local t; t="$(job "$1")"; grep -qE -- "$2" <<< "$t"; }
JOBS="verify dry-run push scan attest tag-and-manifest"

# ---- static: workflow shape ----
[ "$(count '^on:')" = 1 ] || fail "on: block missing"
onblock="$(sed -n '/^on:/,/^permissions:/p' <<< "$NC")"
grep -qE '^  workflow_dispatch:' <<< "$onblock" || fail "workflow_dispatch trigger missing"
[ "$(grep -cE '^  [a-z_]+:' <<< "$onblock")" = 1 ] || fail "on: must contain only workflow_dispatch"
pass "workflow_dispatch is the only trigger"
! has 'pull_request_target|workflow_run|schedule:' || fail "forbidden trigger text present"
[ "$(sed -n '/^permissions:/,/^[a-z]/p' <<< "$NC" | grep -cE '^  contents: read$')" = 1 ] || fail "top-level permissions must be contents: read"
! has 'write-all|read-all' || fail "write-all or read-all permission"
pass "top-level permissions contents: read"
[ "$(awk '/^jobs:/{p=1;next} p && /^  [a-z-]+:$/{gsub(/[ :]/,""); printf "%s ", $0}' <<< "$NC")" = "verify dry-run push scan attest tag-and-manifest " ] || fail "unexpected job list"
# write scopes per job (generic: every ': write' line in the file must be accounted for by this table)
expected_writes() { case "$1" in push) echo "packages";; attest) echo "attestations id-token packages";; tag-and-manifest) echo "packages";; *) echo "";; esac; }
total=0
for j in $JOBS; do
  w="$(job "$j" | grep -oE '^      [a-z-]+: write$' | sed -e 's/^ *//' -e 's/: write$//' | sort | tr '\n' ' ' | sed 's/ $//' || true)"
  [ "$w" = "$(expected_writes "$j")" ] || fail "job $j write scopes '$w' != '$(expected_writes "$j")'"
  for _ in $w; do total=$((total + 1)); done
done
[ "$(count ': write$')" = "$total" ] || fail "a write scope exists outside the per-job permissions blocks"
jhas scan '^      packages: read$' || fail "scan must be read-only (packages: read)"
pass "write scopes per job exactly as designed (push: packages; attest: id-token attestations packages; tag: packages)"
# no third-party action in any job that holds a write scope
for j in push attest tag-and-manifest; do
  bad="$(job "$j" | grep -E '^\s*-?\s*uses:' | grep -vE 'uses: actions/' || true)"; [ -z "$bad" ] || fail "third-party action in write job $j: $bad"
done
jhas scan 'aquasecurity/trivy-action' && [ "$(count 'aquasecurity/trivy-action@')" = 2 ] || fail "Trivy must run only in the read-only scan job"
pass "no third-party action in a job that holds a write scope"
! has 'secrets\.' || fail "no secrets context allowed (built-in token only)"
! has 'render\.com|neon\.tech|RENDER_|NEON_|deploy[-_ ]?hook|api\.render' || fail "deploy or hosting reference in workflow"
! grep -riq 'CASINO_GUARD_TEST' "$ROOT/.github" || fail "CASINO_GUARD_TEST under .github"
pass "no secrets, no Render or Neon, no CASINO_GUARD_TEST under .github"
bad="$(grep -E '^\s*-?\s*uses:' <<< "$NC" | grep -vE 'uses: [A-Za-z0-9._/-]+@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' || true)"; [ -z "$bad" ] || fail "action not pinned to a full commit sha with an exact version comment: $bad"
pass "every action is pinned to a full commit sha with an exact version comment"
# no expression inside a run: value, block or single line (inputs and github context only reach the shell through env)
runs="$(awk '/^ *(- )?run: *[|>]/{match($0,/^ */); ind=RLENGTH; r=1; next} r{match($0,/^ */); if ($0 !~ /^ *$/ && RLENGTH<=ind) r=0} r && /\$\{\{/{print NR": "$0}' <<< "$NC")"
[ -z "$runs" ] || fail "expression interpolated into a shell block: $runs"
[ -z "$(grep -E '^ *(- )?run: [^|>].*\$\{\{' <<< "$NC" || true)" ] || fail "expression interpolated into a single-line run"
pass "no \${{ }} inside any run value"
[ "$(count '^  group: uat-release$')" = 1 ] && [ "$(count '^  cancel-in-progress: false$')" = 1 ] || fail "concurrency group missing"
[ "$(count 'persist-credentials: false')" = "$(count 'actions/checkout@')" ] || fail "every checkout must set persist-credentials: false"
pass "concurrency, credentials not persisted"
# the environment name lives on ONE line, on the push job (approval before any write); it is an owner-created, secret-free environment
[ "$(count 'environment:')" = 1 ] && [ "$(count '^    environment: uat-release$')" = 1 ] && jhas push '^    environment: uat-release$' || fail "environment line must be exactly one: push -> uat-release"
pass "single environment line (push job, uat-release)"
# job graph: needs and if conditions pinned exactly; every downstream job needs verify; never an always() in an if of a job
expected_needs() { case "$1" in dry-run|push) echo "needs: verify";; scan) echo "needs: [verify, push]";; attest) echo "needs: [verify, push, scan]";; tag-and-manifest) echo "needs: [verify, push, scan, attest]";; esac; }
for j in dry-run push scan attest tag-and-manifest; do
  [ "$(job "$j" | grep -cE '^    needs: ' || true)" = 1 ] && jhas "$j" "^    $(expected_needs "$j" | sed 's/[][]/\\&/g')\$" || fail "$j needs line is not '$(expected_needs "$j")'"
  if [ "$j" = dry-run ]; then c='^    if: \$\{\{ inputs\.dry_run \}\}$'; else c='^    if: \$\{\{ !inputs\.dry_run \}\}$'; fi
  jhas "$j" "$c" || fail "$j job if condition wrong"
done
[ "$(count 'always\(\)')" = 1 ] && jhas attest '^        if: \$\{\{ always\(\) \}\}$' || fail "always() is allowed only on the attest logout step"
[ "$(count '^    if: ')" = 5 ] || fail "if on a job other than the five downstream jobs"
pass "needs verify on every downstream job; exact if conditions; no always() on a job"
# TOCTOU guard: the source checkout is the verified sha; the workflow files come from github.sha (main)
[ "$(count 'path: src')" = 2 ] && [ "$(grep -E 'path: src' <<< "$NC" | grep -cF 'ref: "${{ needs.verify.outputs.sha }}"')" = 2 ] || fail "src checkout ref must be needs.verify.outputs.sha in both build jobs"
[ "$(count 'path: tools')" = 5 ] && [ "$(grep -E 'path: tools' <<< "$NC" | grep -cF 'ref: "${{ github.sha }}"')" = 5 ] || fail "tools checkout must use github.sha"
for j in dry-run push; do [ "$(job "$j" | grep -cE '^        with: \{ ref: "\$\{\{ needs\.verify\.outputs\.sha \}\}", path: src' || true)" = 1 ] || fail "$j src checkout"; done
pass "src checkout is the verified sha in both build jobs; tools from github.sha"
# window and main ref re-check (guard) precede every write, login, build, scan, attestation and upload in every job after verify
for j in dry-run push scan attest tag-and-manifest; do
  job "$j" | awk '!g && /guard/ {g = NR} !w && /docker (login|buildx)|trivy-action@|attest-build-provenance@|upload-artifact@|tag_image |build (backend|frontend)/ {w = NR} END {exit !(g && g < w)}' || fail "$j: guard must precede every login, build, scan, attestation, tag and upload"
done
jhas verify '^          guard$' || fail "verify must run guard"
pass "guard (window and main ref) runs before any write in every job"
# push is digest-only, tag is last
! jhas push 'imagetools (create|import)|tag_image|--push| -t ' || fail "push job must not tag"
[ "$(count 'tag_image ')" = 2 ] && jhas tag-and-manifest 'tag_image backend' || fail "tag_image only in tag-and-manifest"
[ "$(count 'docker buildx imagetools')" = 1 ] && jhas push 'docker buildx imagetools inspect ' || fail "imagetools only through the helper, except the one read-only inspect in push (first_publish lookup)"
pass "push is digest-only; the sha tag is added last, in the last job"
# trivy: pinned binary version, same bar as CI (no ignore-unfixed)
[ "$(count 'version: "v0\.70\.0"')" = 2 ] && ! has 'ignore-unfixed' && [ "$(count 'exit-code: "1"')" = 2 ] || fail "trivy version pin, exit code or ignore-unfixed"
[ "$(count ': > "\$RUNNER_TEMP/backend\.log"')" = 2 ] || fail "partial backend log must be truncated on failure"
pass "trivy pinned to v0.70.0, no ignore-unfixed; partial log truncated"
# BuildKit builder image is digest-pinned, identically, in both jobs that create a builder (push holds the write token)
PINRE='--driver docker-container --driver-opt image=moby/buildkit:v[0-9]+\.[0-9]+\.[0-9]+@sha256:[0-9a-f]{64} --use$'
[ "$(count 'buildx create ')" = 2 ] && [ "$(count "buildx create --name uat $PINRE")" = 2 ] || fail "every buildx create must use the digest-pinned docker-container builder image"
[ "$(grep -oE 'image=moby/buildkit[^ ]*' <<< "$NC" | sort -u | wc -l | tr -d ' ')" = 1 ] || fail "builder image pins differ"
jhas push 'buildx create ' && jhas dry-run 'buildx create ' || fail "builder must be created in push and dry-run"
pass "BuildKit builder image pinned by tag and sha256 digest in push and dry-run"
# the :sha existence check runs in push after login and before the first build (a second dispatch must fail before any write)
job push | awk '!l && /docker login/ {l = NR} !a && /^            assert_tag_free$/ {a = NR} !b && /build (backend|frontend) / {b = NR} END {exit !(l && a && b && l < a && a < b)}' || fail "push: assert_tag_free must follow login and precede the first build"
[ "$(count '^            assert_tag_free$')" = 1 ] && [ "$(count '^          else$')" = 1 ] || fail "assert_tag_free call must appear exactly once, in the else branch of the FIRST_PUBLISH test"
# first_publish: exact-match test, then lookup-and-die on any successful :sha inspect (a failed lookup is tolerated), before login-after builds
[ "$(count '^          if \[ "\$\{FIRST_PUBLISH:-false\}" = true \]; then$')" = 1 ] || fail "push: FIRST_PUBLISH must be tested by exact match = true"
job push | awk '!i && /^          if \[ "\$\{FIRST_PUBLISH:-false\}" = true \]; then$/ {i = NR} !w && /^            echo "::warning::first_publish=true: assert_tag_free skipped; remove this input after the first successful publish"$/ {w = NR} !s && /^            echo "first_publish=true: assert_tag_free skipped; remove this input after the first successful publish" >> "\$GITHUB_STEP_SUMMARY"$/ {s = NR} !d && /^              if docker buildx imagetools inspect "\$\(image_name "\$n"\):\$SHA" >\/dev\/null 2>&1; then die "\$n:\$SHA exists; first_publish must not be used"; fi$/ {d = NR} !b && /build (backend|frontend) / {b = NR} END {exit !(i && w && s && d && i < w && w < s && s < d && d < b)}' || fail "first_publish: warning, step summary and :sha lookup-and-die must precede the first build"
! jhas push 'inspect .*\|\| *true|inspect .*\|\| *:' || fail "the :sha lookup must not swallow a successful inspect"
pass "first_publish: exact-match skip, warning and summary line, :sha lookup dies on any successful inspect before any push"
# first_publish: optional boolean, default false, read once into the push step env (never interpolated into run:)
grep -qE '^      first_publish:$' <<< "$onblock" && [ "$(sed -n '/^      first_publish:/,/^permissions:/p' <<< "$NC" | grep -cE '^        default: false$')" = 1 ] || fail "first_publish input must exist with default false"
[ "$(count 'inputs\.first_publish')" = 1 ] && jhas push '^          FIRST_PUBLISH: \$\{\{ inputs\.first_publish \}\}$' || fail "inputs.first_publish must be read once, into push env FIRST_PUBLISH"
pass "first_publish: default-false boolean input, push env only; tagging still never moves an existing tag"
pass "push: assert_tag_free after login, before any build"
# the attestation ids are checked before the first tag
job tag-and-manifest | awk '!r && /require_attestations/ {r = NR} !t && /tag_image / {t = NR} END {exit !(r && r < t)}' || fail "require_attestations must precede the first tag_image"
pass "attestation ids checked before tagging"
# guard cannot be neutralised: exact guard lines, no continue-on-error, no step-level if but the logout, no guard || true
G='\. tools/casino/scripts/uat/uat-release\.sh && guard'
for j in dry-run push tag-and-manifest; do [ "$(job "$j" | grep -cE "^        run: $G\$")" = 1 ] || fail "$j: exactly one exact guard step line"; done
for j in scan attest; do [ "$(job "$j" | grep -cE "^        run: $G && resolve\$")" = 1 ] || fail "$j: exactly one exact guard-and-resolve step line"; done
[ "$(job verify | grep -cE '^          guard$')" = 1 ] && [ "$(count 'guard')" = 6 ] || fail "guard must appear on exactly six lines (one per job)"
! has 'continue-on-error' || fail "continue-on-error present"
[ "$(count '^ +(- )?if:')" = 6 ] && [ "$(count '^        if: ')" = 1 ] && ! has '[{,] *if:' || fail "step-level if other than the logout always()"
! has 'guard *(\|\||;)|\|\| *(true|:)|set \+e' || fail "guard neutralised (|| true, ;, pipe, set +e)"
pass "guard lines exact per job; no continue-on-error, no step-level if but logout, guard not neutralised"

# ---- logic: input validation, dates, window, guard ----
S=0123456789abcdef0123456789abcdef01234567
expect_ok "sha accepted" validate_sha "$S"
for v in "" abc "${S}0" "$(echo "$S" | tr a-f A-F)" "$(echo "$S" | cut -c1-39)g" "$S;id" "refs/heads/main"; do expect_fail "sha rejected: ${v:0:12}" "40 lowercase hex" validate_sha "$v"; done
for d in 2027-01-31 2028-02-29 2000-02-29 2027-12-01; do expect_ok "date valid $d" valid_date "$d"; done
for d in 2027-02-30 2027-02-29 1900-02-29 2027-13-01 2027-00-10 2027-04-31 2027-01-00 2027-1-1 soon ""; do if (valid_date "$d"); then fail "date $d accepted"; fi; pass "date rejected $d"; done
expect_ok "window open" env UAT_ENABLED=true UAT_EXPIRES_ON=2027-01-05 TODAY=2027-01-05 bash -c ". '$LIB'; window"
expect_fail "window expired" "expired on 2027-01-05" env UAT_ENABLED=true UAT_EXPIRES_ON=2027-01-05 TODAY=2027-01-06 bash -c ". '$LIB'; window"
expect_fail "window kill switch" "UAT_ENABLED" env UAT_ENABLED=false UAT_EXPIRES_ON=2027-01-05 TODAY=2027-01-01 bash -c ". '$LIB'; window"
expect_fail "window unset fails closed" "UAT_ENABLED" env -u UAT_ENABLED -u UAT_EXPIRES_ON TODAY=2027-01-01 bash -c ". '$LIB'; window"
expect_fail "window bad date" "not a real" env UAT_ENABLED=true UAT_EXPIRES_ON=soon TODAY=2027-01-01 bash -c ". '$LIB'; window"
expect_fail "window impossible date" "not a real" env UAT_ENABLED=true UAT_EXPIRES_ON=2027-02-30 TODAY=2027-01-01 bash -c ". '$LIB'; window"
expect_ok "guard: main and open window" env GITHUB_REF=refs/heads/main UAT_ENABLED=true UAT_EXPIRES_ON=2999-12-31 bash -c ". '$LIB'; guard"
expect_fail "guard: not main" "refs/heads/main" env GITHUB_REF=refs/heads/feature/x UAT_ENABLED=true UAT_EXPIRES_ON=2999-12-31 bash -c ". '$LIB'; guard"
expect_fail "guard: window closed after approval" "expired on 2000-01-01" env GITHUB_REF=refs/heads/main UAT_ENABLED=true UAT_EXPIRES_ON=2000-01-01 bash -c ". '$LIB'; guard"
expect_fail "guard: kill switch off" "UAT_ENABLED" env GITHUB_REF=refs/heads/main UAT_ENABLED=false UAT_EXPIRES_ON=2999-12-31 bash -c ". '$LIB'; guard"

# ---- logic: digest-pin check ----
D="@sha256:$(printf 'a%.0s' $(seq 1 64))"
printf 'FROM node:22%s AS build\nRUN x\nFROM nginx:1%s\nCOPY --from=build /a /b\n' "$D" "$D" > "$tmp/ok.Dockerfile"
expect_ok "pins: two pinned" check_pins "$tmp/ok.Dockerfile" 2
expect_fail "pins: wrong count" "expected 3" check_pins "$tmp/ok.Dockerfile" 3
printf 'FROM eclipse-temurin:21-jdk-alpine AS build\nFROM eclipse-temurin:21-jre-alpine%s AS rb\nFROM rb AS runtime\n' "$D" > "$tmp/bad.Dockerfile"
expect_fail "pins: unpinned external FROM" "not digest-pinned" check_pins "$tmp/bad.Dockerfile" 2
printf 'FROM img%s AS rb\nFROM rb AS a\nFROM --platform=linux/amd64 b%s\n' "$D" "$D" > "$tmp/alias.Dockerfile"
expect_ok "pins: stage alias and --platform" check_pins "$tmp/alias.Dockerfile" 2
printf 'ARG B=x\nFROM ${B}\n' > "$tmp/var.Dockerfile"; expect_fail "pins: variable image" "not digest-pinned" check_pins "$tmp/var.Dockerfile" 1
printf 'FROM x@sha256:abc\n' > "$tmp/short.Dockerfile"; expect_fail "pins: short digest" "not digest-pinned" check_pins "$tmp/short.Dockerfile" 1
expect_ok "pins: real frontend Dockerfile" check_pins "$ROOT/casino/frontend/Dockerfile" 2
if (check_pins "$ROOT/casino/backend/Dockerfile" 2) > /dev/null 2>&1; then echo "INFO: backend Dockerfile is digest-pinned"; else echo "INFO: backend Dockerfile NOT digest-pinned yet (separate prerequisite PR); uat-release refuses until it is"; fi

# ---- logic: CI gate evidence ----
mkrun() { printf '{"workflow_runs":[{"id":%s,"run_number":%s,"run_attempt":1,"head_sha":"%s","event":"%s","head_branch":"%s","status":"%s","conclusion":"success"}]}' "$1" "$2" "$3" "$4" "${5:-main}" "${6:-completed}"; }
mkjobs() { # name:conclusion ...
  local out='{"jobs":[' sep='' i=100 kv; for kv in "$@"; do out="$out$sep{\"id\":$i,\"name\":\"${kv%%:*}\",\"conclusion\":\"${kv##*:}\",\"completed_at\":\"2026-12-21T20:00:00Z\"}"; sep=','; i=$((i+1)); done; echo "$out]}"; }
mkrun 7 3 "$S" push > "$tmp/runs.json"
mkjobs backend:success frontend:success security:success frontend-image:success slot-engine:success > "$tmp/jobs.json"
printf '2026-12-21T20:00:01.123Z > Task :test FROM-CACHE\n2026-12-21T20:00:02.123Z > Task :pitest FROM-CACHE\n' > "$tmp/cache.log"
printf '2026-12-21T20:00:01.123Z > Task :test\n2026-12-21T20:00:02.123Z > Task :pitest\n' > "$tmp/fresh.log"
expect_ok "gates: all success" gates "$tmp/runs.json" "$tmp/jobs.json" "$S"
gp() { gates "$tmp/runs.json" "$tmp/jobs.json" "$S" "$1" | jq -r '.backend_gradle.pitest'; }
[ "$(gp "$tmp/cache.log")" = FROM-CACHE ] || fail "cache replay not recorded"
[ "$(gp "$tmp/fresh.log")" = executed ] || fail "executed not recorded"
[ "$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" | jq -r '.backend_gradle.pitest')" = not-recorded ] || fail "missing log not recorded"
[ "$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" | jq '.checks | length')" = 4 ] || fail "evidence must list the four required checks"
pass "gates: pitest and test outcome recorded as evidence, not judged"
for st in UP-TO-DATE NO-SOURCE SKIPPED FAILED; do printf '2026-12-21T20:00:02.123Z > Task :pitest %s\n' "$st" > "$tmp/st.log"; [ "$(gradle_outcome "$tmp/st.log" pitest)" = "$st" ] || fail "gradle status $st"; done
printf '2026-12-21T20:00:02.123Z > Task :pitest WEIRD\n' > "$tmp/st.log"; [ "$(gradle_outcome "$tmp/st.log" pitest)" = unrecognised ] || fail "unknown status must not read as executed"
printf '> Task :pitest FROM-CACHE\r\n' > "$tmp/st.log"; [ "$(gradle_outcome "$tmp/st.log" pitest)" = FROM-CACHE ] || fail "CRLF line"
printf '> Task :pitestReport\n> Task :compileJava\n' > "$tmp/st.log"; [ "$(gradle_outcome "$tmp/st.log" pitest)" = not-found ] || fail "prefix task names must not match"
pass "gradle_outcome: FROM-CACHE UP-TO-DATE NO-SOURCE SKIPPED FAILED executed unrecognised not-found, timestamps and CRLF"
mkjobs backend:success frontend:success security:failure frontend-image:success > "$tmp/j2.json"; expect_fail "gates: security failed" "security" gates "$tmp/runs.json" "$tmp/j2.json" "$S"
mkjobs backend:success frontend:success security:success > "$tmp/j3.json"; expect_fail "gates: frontend-image missing" "frontend-image" gates "$tmp/runs.json" "$tmp/j3.json" "$S"
mkjobs backend:success backend:success frontend:success security:success frontend-image:success > "$tmp/j4.json"; expect_fail "gates: duplicate job name" "backend" gates "$tmp/runs.json" "$tmp/j4.json" "$S"
mkjobs backend:success backend:failure frontend:success security:success frontend-image:success > "$tmp/j6.json"; expect_fail "gates: one success and one failure of the same name" "backend" gates "$tmp/runs.json" "$tmp/j6.json" "$S"
mkjobs backend:skipped frontend:success security:success frontend-image:success > "$tmp/j5.json"; expect_fail "gates: skipped is not success" "backend" gates "$tmp/runs.json" "$tmp/j5.json" "$S"
mkrun 8 4 "$S" pull_request > "$tmp/r2.json"; expect_fail "gates: pull_request run is not accepted" "no completed" gates "$tmp/r2.json" "$tmp/jobs.json" "$S"
mkrun 9 5 ffffffffffffffffffffffffffffffffffffffff push > "$tmp/r3.json"; expect_fail "gates: other sha" "no completed" gates "$tmp/r3.json" "$tmp/jobs.json" "$S"
echo '{"workflow_runs":[]}' > "$tmp/r4.json"; expect_fail "gates: no run" "no completed" gates "$tmp/r4.json" "$tmp/jobs.json" "$S"
mkrun 10 6 "$S" push feature/x > "$tmp/r5.json"; expect_fail "gates: head_branch not main" "no completed" gates "$tmp/r5.json" "$tmp/jobs.json" "$S"
mkrun 11 7 "$S" push main in_progress > "$tmp/r6.json"; expect_fail "gates: run not completed" "no completed" gates "$tmp/r6.json" "$tmp/jobs.json" "$S"
printf '{"workflow_runs":[{"id":21,"run_number":9,"head_sha":"%s","event":"push","head_branch":"main","status":"completed","conclusion":"success"},{"id":20,"run_number":12,"head_sha":"%s","event":"push","head_branch":"main","status":"completed","conclusion":"success"},{"id":19,"run_number":4,"head_sha":"%s","event":"push","head_branch":"main","status":"completed","conclusion":"success"}]}' "$S" "$S" "$S" > "$tmp/r7.json"
[ "$(select_run "$tmp/r7.json" "$S")" = 20 ] || fail "highest run_number must win for the same sha"
pass "select_run: several runs of one sha, highest run_number wins"

# ---- logic: build, resolve and tag with a docker stub (test-only mode) ----
mkdir -p "$tmp/bin" "$tmp/out"
cat > "$tmp/bin/docker" <<'STUB'
#!/usr/bin/env bash
echo "$*" >> "$STUB_LOG"
if [ "${1:-}" = buildx ] && [ "${2:-}" = imagetools ]; then
  case "${3:-}" in
    inspect) if [[ " $* " == *" --format "* ]]; then
        [ -z "${STUB_INSPECT_ERR:-}" ] || { echo "$STUB_INSPECT_ERR" >&2; exit 1; }
        [ -z "${STUB_INSPECT_OUT:-}" ] || { printf '%s' "$STUB_INSPECT_OUT"; exit 0; }
        [ -s "$STUB_TAGFILE" ] || { echo "${STUB_ABSENT_MSG:-ERROR: $4: not found}" >&2; exit 1; }; printf '{"mediaType":"x","digest":"%s"}' "$(cat "$STUB_TAGFILE")"; exit 0; fi; exit "${STUB_INSPECT_RC:-0}" ;;
    create) [ "${STUB_INSPECT_RC:-0}" = 0 ] || exit 1; printf '%s' "${STUB_CREATE_DIGEST:-${!###*@}}" > "$STUB_TAGFILE"; exit 0 ;;
  esac
fi
meta=""; while [ $# -gt 0 ]; do [ "$1" = --metadata-file ] && meta="$2"; shift; done
[ -z "$meta" ] || printf '{"containerimage.digest":"%s"}' "${STUB_DIGEST:-sha256:$(printf 'b%.0s' $(seq 1 64))}" > "$meta"
STUB
chmod +x "$tmp/bin/docker"
run_build() { STUB_LOG="$tmp/log" PATH="$tmp/bin:$PATH" REGISTRY_OWNER=GnovoAB SHA="$S" RUN_ID=42 OUT_DIR="$tmp/out" bash -c ". '$LIB'; build $*"; }
BD="sha256:$(printf 'b%.0s' $(seq 1 64))"; FD="sha256:$(printf 'c%.0s' $(seq 1 64))"
: > "$tmp/log"; expect_ok "build backend push" run_build backend ctx push
grep -q -- "--provenance=mode=min" "$tmp/log" && grep -q -- "push-by-digest=true,name-canonical=true,push=true" "$tmp/log" && grep -q -- "name=ghcr.io/gnovoab/casino-backend," "$tmp/log" && grep -q -- "--target runtime" "$tmp/log" || fail "backend push args: $(cat "$tmp/log")"
! grep -qE -- "--push| -t |:$S" "$tmp/log" || fail "push mode must not tag: $(cat "$tmp/log")"
grep -q -- "imagetools inspect ghcr.io/gnovoab/casino-backend@$BD" "$tmp/log" || fail "pushed digest not resolved"
[ "$(cat "$tmp/out/backend.digest")" = "$BD" ] || fail "digest not captured"
pass "build: digest-only push (no tag), lowercase owner, digest captured from metadata and resolved"
: > "$tmp/log"; expect_ok "build frontend local" run_build frontend ctx local
grep -q -- "-o type=image,name=ghcr.io/gnovoab/casino-frontend:$S,push=false" "$tmp/log" && ! grep -qE -- "push=true|--push|--load" "$tmp/log" && grep -q "GIT_SHA=$S" "$tmp/log" && ! grep -q "imagetools" "$tmp/log" || fail "local mode must not push or inspect: $(cat "$tmp/log")"
pass "build: local mode never pushes (type=image push=false, as the publish build shape)"
grep -q -- "--provenance=mode=min" "$tmp/log" || fail "provenance mode must be explicit in local mode"
expect_fail "build: malformed digest" "malformed" env STUB_DIGEST=sha256:short bash -c "$(declare -f run_build); tmp='$tmp' LIB='$LIB' S=$S; run_build backend ctx push"
expect_fail "build: digest does not resolve" "does not resolve" env STUB_INSPECT_RC=1 bash -c "$(declare -f run_build); tmp='$tmp' LIB='$LIB' S=$S; run_build backend ctx push"
run_tag() { STUB_LOG="$tmp/log" STUB_TAGFILE="$tmp/tag" PATH="$tmp/bin:$PATH" REGISTRY_OWNER=GnovoAB SHA="$S" bash -c ". '$LIB'; tag_image $*"; }
tagenv() { env STUB_LOG="$tmp/log" STUB_TAGFILE="$tmp/tag" PATH="$tmp/bin:$PATH" REGISTRY_OWNER=GnovoAB SHA="$S" "$@" bash -c ". '$LIB'; tag_image backend $BD"; }
: > "$tmp/log"; : > "$tmp/tag"; expect_ok "tag_image" run_tag backend "$BD"
grep -q -- "buildx imagetools create --prefer-index=false -t ghcr.io/gnovoab/casino-backend:$S ghcr.io/gnovoab/casino-backend@$BD" "$tmp/log" || fail "tag args: $(cat "$tmp/log")"
grep -q -- "imagetools inspect ghcr.io/gnovoab/casino-backend:$S --format {{json .Manifest}}" "$tmp/log" || fail "post-tag digest not read back: $(cat "$tmp/log")"
[ "$(cat "$tmp/tag")" = "$BD" ] || fail "stub did not record the tag"
printf '%s' "$BD" > "$tmp/tag"; expect_ok "tag_image: idempotent when :sha already equals the digest" run_tag backend "$BD"
printf '%s' "$FD" > "$tmp/tag"; : > "$tmp/log"; expect_fail "tag_image: existing :sha at another digest is not moved" "refusing to move" run_tag backend "$BD"
! grep -q "imagetools create" "$tmp/log" || fail "existing tag must not be rewritten"
: > "$tmp/tag"; expect_fail "tag_image: :sha resolves to another digest after tagging" "not the attested" tagenv STUB_CREATE_DIGEST="$FD"
: > "$tmp/tag"; expect_fail "tag_image: bad digest" "malformed" run_tag backend sha256:zz
: > "$tmp/tag"; expect_fail "tag_image: registry failure" "tagging failed" tagenv STUB_INSPECT_RC=1
# lookup failures other than not-found never read as an absent tag (fail closed, nothing created)
for err in "denied: 403 Forbidden" "unauthorized: 401" "429 Too Many Requests" "500 Internal Server Error" "dial tcp: i/o timeout" "toomanyrequests: rate limited"; do
  for have in "" "$FD"; do
    printf '%s' "$have" > "$tmp/tag"; : > "$tmp/log"
    expect_fail "tag_image: lookup error '${err:0:20}' (tag $([ -n "$have" ] && echo exists || echo absent)) dies" "refusing to tag blind: $err" tagenv STUB_INSPECT_ERR="$err"
    ! grep -q "imagetools create" "$tmp/log" || fail "nothing may be created after a lookup error"
  done
done
: > "$tmp/tag"; expect_fail "tag_image: empty failure output dies" "refusing to tag blind: no output" tagenv STUB_INSPECT_ERR=" "
for err in "ERROR: x: not found" "MANIFEST_UNKNOWN: manifest unknown" "name unknown: repository" "unexpected status 404 Not Found"; do
  : > "$tmp/tag"; expect_ok "tag_image: '${err:0:20}' reads as absent and tags" tagenv STUB_ABSENT_MSG="$err"
done
: > "$tmp/tag"; expect_fail "tag_image: inspect output without .digest fails closed" "returned no digest" tagenv STUB_INSPECT_OUT='{"mediaType":"x"}'
: > "$tmp/tag"; expect_fail "tag_image: inspect output null digest fails closed" "returned no digest" tagenv STUB_INSPECT_OUT='{"digest":null}'
: > "$tmp/tag"; expect_fail "tag_image: inspect output not json fails closed" "returned no digest" tagenv STUB_INSPECT_OUT='garbage'
run_free() { env STUB_LOG="$tmp/log" STUB_TAGFILE="$tmp/tag" PATH="$tmp/bin:$PATH" REGISTRY_OWNER=GnovoAB SHA="$S" "$@" bash -c ". '$LIB'; assert_tag_free"; }
: > "$tmp/tag"; expect_ok "assert_tag_free: both tags absent" run_free
printf '%s' "$FD" > "$tmp/tag"; expect_fail "assert_tag_free: existing :sha at any digest dies" "already exists at $FD" run_free
: > "$tmp/tag"; expect_fail "assert_tag_free: lookup error dies" "refusing to tag blind: denied" run_free STUB_INSPECT_ERR="denied: 403"
expect_fail "assert_tag_free: bad sha" "40 lowercase hex" env SHA=x bash -c ". '$LIB'; assert_tag_free"
# a sha containing 404, with error text that repeats the ref and the manifest URL: the 404 in them must never read as "absent"
S0="$S"; S=0123a404b56789abcdef0123456789abcdef0123; R4="ghcr.io/gnovoab/casino-backend:$S"; U4="https://ghcr.io/v2/gnovoab/casino-backend/manifests/$S"
for st in "denied: 403 Forbidden" "unauthorized: 401" "429 Too Many Requests" "500 Internal Server Error" "503 Service Unavailable" "i/o timeout" "dial tcp 1.2.3.4:443: connection refused" "unexpected EOF" "denied: requested access to the resource is denied, not found"; do
  err="ERROR: $R4: $st (GET $U4 digest sha256:$(printf '4%.0s' $(seq 1 64)))"
  for have in "" "$FD"; do
    printf '%s' "$have" > "$tmp/tag"; : > "$tmp/log"
    expect_fail "tag_image: 404-sha, ref repeated, '${st:0:18}' dies (tag $([ -n "$have" ] && echo exists || echo absent))" "refusing to tag blind" tagenv STUB_INSPECT_ERR="$err"
    ! grep -q "imagetools create" "$tmp/log" || fail "nothing may be created after a lookup error (404 sha)"
  done
  : > "$tmp/tag"; : > "$tmp/log"; expect_fail "assert_tag_free: 404-sha, ref repeated, '${st:0:18}' dies" "refusing to tag blind" run_free STUB_INSPECT_ERR="$err"
  ! grep -q "imagetools create" "$tmp/log" || fail "assert_tag_free must create nothing"
done
: > "$tmp/tag"; expect_fail "tag_image: combined 'denied ... not found' dies" "refusing to tag blind" tagenv STUB_INSPECT_ERR="denied: $R4: not found"
for err in "ERROR: $R4: NOT FOUND" "Manifest_Unknown: manifest unknown" "NAME_UNKNOWN: repository name not known" "name unknown" "unexpected status from HEAD $U4: 404 Not Found"; do
  : > "$tmp/tag"; expect_ok "tag_image: 404-sha, '${err:0:24}' reads as absent and tags" tagenv STUB_ABSENT_MSG="$err"
  : > "$tmp/tag"; expect_ok "assert_tag_free: 404-sha, '${err:0:24}' reads as absent" run_free STUB_ABSENT_MSG="$err"
done
: > "$tmp/tag"; err="$(printf 'denied: x\n::error::injected\n::set-output name=a::b\n%0600d' 0)"
tagenv STUB_INSPECT_ERR="$err" > "$tmp/o" 2>&1 && fail "multi-line error unexpectedly passed"
[ "$(wc -l < "$tmp/o" | tr -d ' ')" = 1 ] && ! grep -q '^::' "$tmp/o" && [ "$(wc -c < "$tmp/o")" -lt 700 ] || { cat "$tmp/o" >&2; fail "die message must be one line, no leading ::, capped"; }
pass "die message: registry text collapsed to one line and capped"
# the ref itself is stripped from the text: an owner containing 404 must not read as absent, one containing 502 must not hide an absent tag
OR="ghcr.io/team-404/casino-backend:$S"
: > "$tmp/tag"; expect_fail "tag_image: owner with 404 in the ref, unclassified failure dies" "refusing to tag blind" tagenv REGISTRY_OWNER=team-404 STUB_INSPECT_ERR="Bad Gateway for $OR"
: > "$tmp/tag"; expect_fail "assert_tag_free: owner with 404 in the ref, unclassified failure dies" "refusing to tag blind" run_free REGISTRY_OWNER=team-404 STUB_INSPECT_ERR="Bad Gateway for $OR"
: > "$tmp/tag"; expect_ok "tag_image: owner with 502 in the ref, absent tag still proceeds" tagenv REGISTRY_OWNER=team-502 STUB_ABSENT_MSG="ERROR: ghcr.io/team-502/casino-backend:$S: not found"
S="$S0"
expect_fail "require_attestations: both ids needed before the first tag" "attestation ids" env BACKEND_ATTESTATION=1 FRONTEND_ATTESTATION= bash -c ". '$LIB'; require_attestations"
expect_ok "require_attestations: both present" env BACKEND_ATTESTATION=1 FRONTEND_ATTESTATION=2 bash -c ". '$LIB'; require_attestations"
pass "tag step: prefer-index=false, digest read back, existing tag not moved, attestation ids first"
run_resolve() { GITHUB_OUTPUT="$tmp/gho" REGISTRY_OWNER=GnovoAB BACKEND_DIGEST="$1" FRONTEND_DIGEST="$2" bash -c ". '$LIB'; resolve"; }
: > "$tmp/gho"; expect_ok "resolve" run_resolve "$BD" "$FD"
grep -qx "frontend_ref=ghcr.io/gnovoab/casino-frontend@$FD" "$tmp/gho" && grep -qx "backend_name=ghcr.io/gnovoab/casino-backend" "$tmp/gho" || fail "resolve outputs: $(cat "$tmp/gho")"
expect_fail "resolve: empty digest" "malformed" run_resolve "" "$FD"
expect_fail "resolve: injected digest" "malformed" run_resolve "$BD" "sha256:$(printf 'c%.0s' $(seq 1 63))g"

# ---- logic: manifest ----
G="$(gates "$tmp/runs.json" "$tmp/jobs.json" "$S" "$tmp/fresh.log" | jq -c .)"
W=dddddddddddddddddddddddddddddddddddddddd
mf() { SHA="$S" WORKFLOW_SHA="${WSHA-$W}" RUN_ID=42 RUN_ATTEMPT=1 NOW=2026-12-21T20:00:00Z REGISTRY_OWNER=GnovoAB GATES_JSON="$G" bash -c ". '$LIB'; $*; manifest"; }
out="$(DRY_RUN=false BACKEND_DIGEST=$BD FRONTEND_DIGEST=$FD BACKEND_ATTESTATION=11 FRONTEND_ATTESTATION=12 mf :)"
jq -e --arg bd "$BD" --arg s "$S" --arg w "$W" '.schema_version == "1.0" and .dry_run == false and .source.git_sha == $s and .workflow.sha == $w and .workflow.run_id == 42
  and .images.backend.ref == ("ghcr.io/gnovoab/casino-backend@" + $bd) and .images.frontend.attestation_id == "12" and (.gates.checks | length) == 4
  and has("deploy") and .deploy == null and has("smoke") and has("rollback_target")' <<< "$out" > /dev/null || fail "manifest content: $out"
pass "manifest: schema 1.0, source and workflow sha, digests by ref, gate evidence, reserved deploy fields null"
out="$(DRY_RUN=true mf :)"; jq -e '.dry_run == true and .images.backend == null and .images.frontend == null' <<< "$out" > /dev/null || fail "dry-run manifest"
pass "manifest: dry run has no images"
expect_fail "manifest: publish without digests" "malformed" env DRY_RUN=false BACKEND_ATTESTATION=1 FRONTEND_ATTESTATION=2 bash -c "$(declare -f mf); S=$S W=$W G='$G' LIB='$LIB'; mf :"
expect_fail "manifest: publish without attestation ids" "attestation ids" env DRY_RUN=false BACKEND_DIGEST=$BD FRONTEND_DIGEST=$FD BACKEND_ATTESTATION=11 bash -c "$(declare -f mf); S=$S W=$W G='$G' LIB='$LIB'; mf :"
expect_fail "manifest: missing workflow sha" "40 lowercase hex" env DRY_RUN=true WSHA= bash -c "$(declare -f mf); S=$S W=$W G='$G' LIB='$LIB'; mf :"
echo "ALL PASS"
