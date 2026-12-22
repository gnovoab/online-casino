#!/usr/bin/env bash
# Offline tests for uat-probes (ai-task-board#240): a stub curl serves fixtures, no network, no credential, no real host.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
PRB="$ROOT/casino/scripts/uat/uat-probes.sh"; WF="$ROOT/.github/workflows/uat-probes.yml"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-probes-test.XXXXXX")"; trap 'rm -rf "${tmp:?}"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
FIX="$tmp/fix"; mkdir -p "$FIX" "$tmp/bin"; export FIX
reset() { rm -f "${FIX:?}"/*; }
# Stub curl: fixture <METHOD>_<host and path with . / - as _>.{code,body}; header file .hdr.<k> for call k, else .hdr. No -o means the body goes to stdout.
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
m=GET; hf=""; of=""; url=""; args="$*"
while [ $# -gt 0 ]; do case "$1" in -X) m="$2"; shift 2 ;; -D) hf="$2"; shift 2 ;; -o) of="$2"; shift 2 ;; -w|--max-time|--max-filesize|--proto|-H) shift 2 ;; https://*) url="$1"; shift ;; *) shift ;; esac; done
echo "$args" >> "$FIX/calls.log"
n="${m}_$(printf '%s' "${url#https://}" | tr './-' '___')"
[ -f "$FIX/$n.code" ] || { echo "no fixture $n" >&2; exit 7; }
k=$(( $(cat "$FIX/$n.cnt" 2> /dev/null || echo 0) + 1 )); echo "$k" > "$FIX/$n.cnt"
h="$FIX/$n.hdr"; [ ! -f "$h.$k" ] || h="$h.$k"
[ -z "$hf" ] || { cat "$h" > "$hf" 2> /dev/null || : > "$hf"; }
if [ -n "$of" ]; then cat "$FIX/$n.body" > "$of" 2> /dev/null || : > "$of"; printf '%s' "$(cat "$FIX/$n.code")"; else cat "$FIX/$n.body" 2> /dev/null || true; fi
STUB
chmod +x "$tmp/bin/curl"
FE=https://casino-uat-frontend.onrender.com; BE=https://casino-uat-backend.onrender.com; RAWIP=198.51.100.77
RL() { printf 'HTTP/2 401\r\nratelimit-limit: %s\r\nratelimit-remaining: %s\r\n' "$1" "$2"; }
# hdrs <fixture> <limit> <remaining>...: one header file per call.
hdrs() { local n="$1" lim="$2" k=0 r; shift 2; rm -f "${FIX:?}/${n:?}.cnt"; printf '401' > "$FIX/$n.code"; for r in "$@"; do k=$((k + 1)); RL "$lim" "$r" > "$FIX/$n.hdr.$k"; done; }
# t <name> <expected exit> <fragment>...: runs "uat-probes.sh run $CMD" with extra env words in $XE (no spaces inside a value).
t() {
  local n="$1" want="$2" rc=0 f; shift 2
  # shellcheck disable=SC2086
  env PATH="$tmp/bin:$PATH" FIX="$FIX" GITHUB_REF="${REF-refs/heads/main}" UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON=2099-01-01 FRONTEND_URL="${FU-$FE}" BACKEND_URL="${BU-$BE}" \
    UAT_BACKEND_HOST="${BPIN-}" UAT_FRONTEND_HOST= START_AT="${SA-0}" GITHUB_RUN_ID=42 SMOKE_SLEEP=0 GITHUB_OUTPUT="$tmp/out" $XE bash "$PRB" run $CMD > "$tmp/o" 2>&1 || rc=$?
  [ "$rc" = "$want" ] || { cat "$tmp/o" >&2; fail "$n exit $rc, wanted $want"; }
  for f in "$@"; do grep -qF -- "$f" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n lacks: $f"; }; done
  ! grep -qF "$RAWIP" "$tmp/o" "$tmp/out" 2> /dev/null || fail "$n printed the raw egress IP"
  echo "PASS: $n"
}
XE=; CMD=plan
t "plan accepts both urls" 0 "Targets accepted"; grep -qE '^start_at=[0-9]+$' "$tmp/out" || fail "no start_at"
FU=http://casino-uat-frontend.onrender.com t "http frontend rejected" 1 "https://<host>"
BU="$FE" t "frontend host as backend rejected" 1 "backend allow-list"
BU=http://casino-uat-backend.onrender.com t "http backend rejected" 1 "https://<host>"
BU="https://casino-uat-backend.onrender.com@evil.example" t "userinfo backend rejected" 1 "no userinfo"
BU="https://casino-uat-backend.onrender.com:8443" t "port backend rejected" 1 "no userinfo"
BU="https://casino-uat-backend-ab12.onrender.com" t "suffix backend accepted" 0 "Targets accepted"
BU="https://casino-uat-backend-ab12.onrender.com" BPIN=casino-uat-backend.onrender.com t "backend pin enforced" 1 "pinned UAT_BACKEND_HOST"
BU="https://evil.example" t "other backend host rejected" 1 "backend allow-list"
REF=refs/heads/other t "ref guard" 1 "must run from refs/heads/main"; EN=false t "kill switch" 1 "UAT_ENABLED is not 'true'"
CMD=bogus t "unknown probe refused" 1 "unknown probe"; CMD="sample C" t "bad runner id refused" 1 "expected A or B"
# egress and sample: the raw address never appears, only a mask and a hash.
reset; printf '200' > "$FIX/GET_api_ipify_org.code"; printf '%s\n' "$RAWIP" > "$FIX/GET_api_ipify_org.body"
hdrs POST_casino_uat_backend_onrender_com_v1_auth_refresh 60 59 58 57; hdrs POST_casino_uat_frontend_onrender_com_v1_auth_refresh 60 59 58 57
CMD="sample A"; t "sample masks the egress IP" 0 "egress 198.51.100.x" "calls made: 6"
grep -qE '^result=[0-9a-f]{16},198\.51\.100\.x,1,60,57,[0-9]+,[0-9]+,1,60,57,[0-9]+,[0-9]+$' "$tmp/out" || { cat "$tmp/out" >&2; fail "result line shape"; }
grep -q -- "-H Origin: $FE" "$FIX/calls.log" && ! grep -qE "[Aa]uthorization|[Cc]ookie|--data| -d | -u | -L|--location" "$FIX/calls.log" || fail "request carried a credential, body or followed a redirect"
for tok in $(cat "$FIX/calls.log"); do case "$tok" in -sS | --proto | --tlsv1.2 | --max-time | --max-filesize | -X | -D | -o | -w | -H) ;; -*) fail "curl flag outside the allow-list: $tok" ;; esac; done
printf 'not-an-ip' > "$FIX/GET_api_ipify_org.body"; t "unreadable egress still samples" 0 "egress unknown"; grep -q '^result=unknown,unknown,' "$tmp/out" || fail "unknown egress result"
SA=99999999999 t "start time far in the future refused" 1 "more than 300 s"
# classify through compare. A result is key,mask,direct(ok,limit,min,t0,t1),front(ok,limit,min,t0,t1).
KA=aaaaaaaaaaaaaaaa; KB=bbbbbbbbbbbbbbbb
res() { echo "$1,10.0.0.x,1,60,$2,1000,1002,1,60,$3,1000,1002"; }
cmp() { XE="A_RESULT=$1 B_RESULT=$2"; CMD=compare; }
cmp "$(res $KA 57 57)" "$(res $KB 57 57)"; t "P1 separate buckets pass, P3 separate warns" 0 "| PASS | P1" "::warning title=P3 open item 1::" "each runner saw only its own 3 draws"
cmp "$(res $KA 54 55)" "$(res $KB 55 54)"; t "P1 shared bucket fails" 1 "| FAIL | P1" "::error title=P1 shared bucket::" "STOP" "as modelled"
cmp "$(res $KA 57 57)" "$(res $KA 57 57)"; t "same egress is inconclusive, not a pass" 0 "| INCONCLUSIVE | P1" "::warning title=P1 inconclusive::" "not a pass"; ! grep -qE '\| PASS \||::error' "$tmp/o" || fail "same egress reported as pass or error"
cmp "$(res $KA 57 57)" "$(res unknown 57 57)"; t "unknown egress inconclusive" 0 "could not be read"
cmp "$(res $KA 57 57 | sed 's/,1,60/,0,60/')" "$(res $KB 57 57)"; t "failed call inconclusive" 0 "| INCONCLUSIVE | P1" "429"
cmp "$(res $KA 57 57 | sed 's/1002/1050/g')" "$(res $KB 57 57)"; t "span over 40 s inconclusive" 0 "window reset"
cmp "$(res $KA 55 55)" "$(res $KB 55 55)"; t "unexpected draw count inconclusive" 0 "other traffic or a window reset"; ! grep -q '::error' "$tmp/o" || fail "noise reported as bypass"
cmp "" ""; t "empty results (a job failed) inconclusive" 0 "| INCONCLUSIVE | P1"
cmp "$KA,10.0.0.x,1,60" "$(res $KB 57 57)"; t "truncated result inconclusive" 0 "| INCONCLUSIVE | P1"
cmp "$(res $KA 57 57 | sed 's/,60,/,20,/')" "$(res $KB 57 57)"; t "different limits inconclusive" 0 "different RateLimit-Limit"
# P2: forged X-Forwarded-For on the backend direct URL must not mint a bucket.
XE=; CMD=p2; reset; B=POST_casino_uat_backend_onrender_com_v1_auth_refresh
hdrs $B 60 59 58 57 56 55; t "P2 same bucket passes" 0 "DONE: P2 passed" "| PASS | P2 forged value 4, same bucket |"; grep -q "X-Forwarded-For: 203.0.113.10" "$FIX/calls.log" || fail "P2 sent no forged address"
! grep -q "casino-uat-frontend.onrender.com/v1" "$FIX/calls.log" || fail "P2 hit the frontend"
hdrs $B 60 59 58 59 56 55; t "P2 new bucket per forged value fails" 1 "| FAIL | P2 forged value 2, same bucket |" "::error title=P2 limiter bypass::" "High"
hdrs $B 60 59 59 59 59 59; t "P2 stuck remaining fails" 1 "::error title=P2 limiter bypass::"
reset; printf '401' > "$FIX/$B.code"; : > "$FIX/$B.hdr"; t "P2 no numeric remaining is inconclusive" 0 "::warning title=P2 inconclusive::"; ! grep -qE 'High|::error' "$tmp/o" || fail "failed call reported as bypass"
hdrs $B 20 19 18 17 16 15; t "P2 skipped when 60 limit not deployed" 0 "| FAIL | P2 skipped |" "::warning title=P2 inconclusive::"; ! grep -q '::error' "$tmp/o" || fail "skip reported as bypass"
reset; t "P2 unreachable is inconclusive" 0 "::warning title=P2 inconclusive::" "curl exit 7"
# Static checks on the workflow: same pins as uat-smoke.
grep -qE '^on:' "$WF" && grep -qE '^  workflow_dispatch:' "$WF" && ! grep -qE 'workflow_call|pull_request|push:|schedule' "$WF" || fail "trigger is not workflow_dispatch only"
! grep -qE '^ *environment *:' "$WF" || fail "an environment key is present"
! grep -qE 'secrets\.|write|GITHUB_TOKEN' "$WF" || fail "a secret or a write permission appears in the workflow"
[ "$(grep -cE '^ +contents: read$' "$WF")" = "$(( $(grep -cE '^    runs-on:' "$WF") + 1 ))" ] || fail "the workflow and every job must hold contents: read only"
awk '/^      dry_run:/ { f = 1; next } /^      [a-z_]+:/ { f = 0 } f && /default: true$/ { ok = 1 } END { exit !ok }' "$WF" || fail "dry_run does not default to true"
awk '{ match($0, /^ */); ind = RLENGTH } /^ *(- )?run:/ { r = 1; ri = ind; if ($0 ~ /\$\{\{/) bad = 1; next } r && ind > ri { if ($0 ~ /\$\{\{/) bad = 1; next } { r = 0 } END { exit bad }' "$WF" || fail 'expression inside a run: line'
! grep -E 'uses:' "$WF" | grep -vE '@[0-9a-f]{40}( |$)' || fail "an action is not pinned by full sha"
! grep -E '^ +run:' "$WF" | grep -vE 'run: bash casino/scripts/uat/uat-probes(\.test)?\.sh( run (plan|sample [AB]|compare|p2))?$' || fail "a run: line outside the allow-list"
[ "$(grep -cE 'uat-probes.sh run ' "$WF")" = 5 ] || fail "expected exactly five guarded probe steps"
[ "$(grep -cE '^    if: \$\{\{ (always\(\) && needs.plan.result == .success. && )?!inputs.dry_run \}\}$' "$WF")" = 4 ] || fail "every probe job must be skipped on dry_run"
! grep -qE 'continue-on-error' "$WF" || fail "continue-on-error would hide a proven bypass"
! grep -qiE 'uat-rollback|workflow_run' "$WF" || fail "workflow must never trigger a rollback"
echo "PASS: workflow static checks"
