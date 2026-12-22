#!/usr/bin/env bash
# Offline tests for uat-smoke (ai-task-board#240, #317): a stub curl serves fixtures, no network, no credential.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
SMK="$ROOT/casino/scripts/uat/uat-smoke.sh"; WF="$ROOT/.github/workflows/uat-smoke.yml"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-smoke-test.XXXXXX")"; trap 'rm -rf "$tmp"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
FIX="$tmp/fix"; mkdir -p "$FIX" "$tmp/bin"; export FIX
# Stub curl: fixture <METHOD>_<path with / as _>.{code,hdr,body}; <name>.seq holds one status code per line, consumed one per call.
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
m=""; hf=""; of=""; url=""; args="$*"
while [ $# -gt 0 ]; do case "$1" in -X) m="$2"; shift 2 ;; -D) hf="$2"; shift 2 ;; -o) of="$2"; shift 2 ;; -w|--max-time|--proto|-H) shift 2 ;; https://*) url="$1"; shift ;; *) shift ;; esac; done
echo "$args" >> "$FIX/calls.log"
p="${url#https://*/}"; [ "$p" != "$url" ] || p=""; n="${m}_$(printf '%s' "$p" | tr '/' '_')"
case "$args" in *foreign.invalid*) n="${n}_foreign" ;; esac
[ -f "$FIX/$n.code" ] || [ -s "$FIX/$n.seq" ] || { echo "no fixture $n" >&2; printf '000'; exit 7; }
code="$(cat "$FIX/$n.code" 2> /dev/null || true)"
if [ -s "$FIX/$n.seq" ]; then code="$(head -n1 "$FIX/$n.seq")"; sed -i.bak 1d "$FIX/$n.seq"; fi
k=$(( $(cat "$FIX/$n.cnt" 2> /dev/null || echo 0) + 1 )); echo "$k" > "$FIX/$n.cnt"
h="$FIX/$n.hdr"; [ ! -f "$h.$k" ] || h="$h.$k"
cat "$h" > "$hf" 2> /dev/null || : > "$hf"; cat "$FIX/$n.body" > "$of" 2> /dev/null || : > "$of"; printf '%s' "$code"
STUB
chmod +x "$tmp/bin/curl"
BASEU="https://casino-uat-frontend.onrender.com"
SEC=$'content-security-policy: default-src \'self\'; object-src \'none\'; frame-ancestors \'none\'\r\nstrict-transport-security: max-age=2592000\r\nx-content-type-options: nosniff\r\nreferrer-policy: no-referrer\r\ncross-origin-opener-policy: same-origin\r\npermissions-policy: camera=()\r\nx-robots-tag: noindex, nofollow, noarchive\r\n'
fx() { printf '%s' "$2" > "$FIX/$1.code"; printf '%s%s' "HTTP/2 $2"$'\r\n' "${3-$SEC}" > "$FIX/$1.hdr"; printf '%s' "${4-}" > "$FIX/$1.body"; }
good() {
  rm -f "$FIX"/*; fx GET_healthz 200 "$SEC" ok
  fx GET_ 200 "$SEC" '<meta name="casino-environment" content="uat" />'
  fx GET_v1_lobby_games 200 "${SEC}content-type: application/json"$'\r\n' '[]'
  fx GET_v1_lobby_games_foreign 403 "$SEC" '{}'
  fx GET_v1_players_me 401 "$SEC" '{}'
  fx GET_actuator_health 200 "$SEC" '<html>spa</html>'
  fx POST_v1_auth_refresh 401 "${SEC}ratelimit-limit: 60"$'\r\n'"ratelimit-remaining: 59"$'\r\n' '{}'
  fx POST_v1_auth_logout 401 "${SEC}ratelimit-limit: 60"$'\r\n'"ratelimit-remaining: 58"$'\r\n' '{}'
}
# t <name> <expected exit> <fragment>...: run `run <fn>` with a fixed environment; stdout and stderr in $tmp/o.
t() {
  local n="$1" want="$2" fn="$3" rc=0 f; shift 3
  env PATH="$tmp/bin:$PATH" FIX="$FIX" GITHUB_REF="${REF-refs/heads/main}" UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON="${EX-2099-01-01}" BASE_URL="${BU-$BASEU}" \
    SMOKE_SLEEP=0 RETRY_S=10 WAKE_FRONTEND_S=20 WAKE_BACKEND_S=30 bash "$SMK" run "$fn" > "$tmp/o" 2>&1 || rc=$?
  [ "$rc" = "$want" ] || { cat "$tmp/o" >&2; fail "$n exit $rc, wanted $want"; }
  for f in "$@"; do grep -qF -- "$f" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n lacks: $f"; }; done
  echo "PASS: $n"
}
# v <name> <expected exit> <url>: validate_base_url only.
v() { local rc=0; bash "$SMK" validate_base_url "$3" > "$tmp/o" 2>&1 || rc=$?; [ "$rc" = "$2" ] || { cat "$tmp/o" >&2; fail "$1 exit $rc, wanted $2"; }; echo "PASS: $1"; }
v "valid base url" 0 "$BASEU"; v "trailing slash allowed" 0 "$BASEU/"; v "suffix on name clash" 0 "https://casino-uat-frontend-ab12.onrender.com"
v "http rejected" 1 "http://casino-uat-frontend.onrender.com"; v "backend service name rejected" 1 "https://casino-uat-backend.onrender.com"
v "other host rejected" 1 "https://evil.example"; v "lookalike suffix rejected" 1 "https://casino-uat-frontend.onrender.com.evil.example"
v "subdomain wildcard rejected" 1 "https://x.casino-uat-frontend.onrender.com"; v "userinfo rejected" 1 "https://casino-uat-frontend.onrender.com@evil.example"
v "port rejected" 1 "https://casino-uat-frontend.onrender.com:8443"; v "path rejected" 1 "https://casino-uat-frontend.onrender.com/x"
v "query rejected" 1 "https://casino-uat-frontend.onrender.com?x=1"; v "uppercase rejected" 1 "https://CASINO-UAT-FRONTEND.onrender.com"; v "empty rejected" 1 ""
good; t "all green" 0 smoke "DONE: smoke passed" "Nothing needed from you." "| PASS | RateLimit-Limit on refresh = 60 |" "Not covered: register/login round trip" "Rollback is never automatic"
! grep -q "FAIL" "$tmp/o" || fail "green run has a FAIL row"
! grep -qiE "authorization|cookie" "$FIX/calls.log" && ! grep -qE -- "--data| -d | -u " "$FIX/calls.log" || fail "a request carried a credential or body"
grep -q -- "--proto =https" "$FIX/calls.log" || fail "requests are not https-only"; ! grep -q -- " -L\| --location" "$FIX/calls.log" || fail "redirects followed"
good; fx GET_ 200 "$SEC" '<meta name="casino-environment" content="" />'; t "marker not uat" 1 smoke "WAITING ON YOU: smoke failed 1 check(s); nothing was rolled back" "| FAIL | SPA served with UAT marker |" "Ask: decide whether to roll back"
good; fx GET_ 200 "" '<meta name="casino-environment" content="uat" />'; t "headers missing" 1 smoke "| FAIL | security headers on / |" "Content-Security-Policy"
good; fx POST_v1_auth_refresh 401 "${SEC}ratelimit-limit: 20"$'\r\n'"ratelimit-remaining: 5"$'\r\n'; t "refresh limit not raised" 1 smoke "| FAIL | RateLimit-Limit on refresh = 60 |" "expected 60"
good; fx POST_v1_auth_logout 429 "${SEC}ratelimit-limit: 60"$'\r\n'; t "bucket exhausted" 1 smoke "429: the shared per-IP bucket is exhausted"
good; fx GET_v1_players_me 200 "$SEC" '{}'; t "auth not enforced" 1 smoke "| FAIL | auth enforced on /v1/players/me |"
good; fx GET_actuator_health 200 "$SEC" '{"status":"UP"}'; t "actuator exposed" 1 smoke "| FAIL | actuator not exposed via frontend |"
good; rm "$FIX/GET_v1_lobby_games.code"; printf '503\n503\n200\n' > "$FIX/GET_v1_lobby_games.seq"; t "backend wakes within budget" 0 smoke "| PASS | backend reachable via /v1/lobby/games |"
good; rm "$FIX/GET_v1_lobby_games.code"; printf '503\n503\n503\n503\n503\n503\n503\n200\n' > "$FIX/GET_v1_lobby_games.seq"; t "backend never wakes" 1 smoke "HTTP 503 after 30s"
good; rm "$FIX/GET_healthz.code"; : > "$FIX/GET_healthz.seq"; t "unreachable frontend" 1 smoke "| FAIL | frontend liveness /healthz |"
good; REF=refs/heads/other t "ref guard" 1 smoke "must run from refs/heads/main"
good; EN=false t "kill switch" 1 smoke "UAT_ENABLED is not 'true'"
good; EX=2020-01-01 t "expired window" 1 smoke "UAT window expired"
good; EX= t "expiry unset" 1 smoke "UAT_EXPIRES_ON missing"
good; : > "$FIX/calls.log"; BU=https://evil.example t "bad url makes no request" 1 smoke "allow-list"; [ ! -s "$FIX/calls.log" ] || fail "request made for a rejected url"
# P4 (optional): remaining must fall on every forged value; <name>.hdr.<k> is the header file of call k.
p4() { local k=0 r; good; rm -f "$FIX/POST_v1_auth_refresh.cnt"; for r in "$@"; do k=$((k + 1)); printf 'HTTP/2 401\r\nratelimit-limit: 60\r\nratelimit-remaining: %s\r\n' "$r" > "$FIX/POST_v1_auth_refresh.hdr.$k"; done; }
p4 59 58 57 56 55; t "P4 same bucket" 0 probe_p4 "DONE: probe-p4 passed" "| PASS | P4 forged value 4, same bucket |"
grep -q "X-Forwarded-For: 203.0.113.10" "$FIX/calls.log" || fail "P4 sent no forged address"
p4 59 58 59 56 55; t "P4 new bucket per forged value" 1 probe_p4 "| FAIL | P4 forged value 2, same bucket |" "High limiter bypass"
good; fx POST_v1_auth_refresh 401 "$SEC" '{}'; t "P4 no numeric remaining" 1 probe_p4 "no numeric RateLimit-Remaining"
EN=false t "P4 guarded too" 1 probe_p4 "UAT_ENABLED is not 'true'"
# Static checks on the workflow: dispatch only, guard in every job, pins, no ${{ }} in run, no guard-test variable, environment uat only.
grep -qE '^on:' "$WF" && ! grep -qE 'workflow_call|pull_request|push:|schedule' "$WF" || fail "trigger is not workflow_dispatch only"
! grep -rq "CASINO_GUARD_TEST" "$ROOT/.github" || fail "CASINO_GUARD_TEST appears under .github"
! grep -qE 'environment: *uat-(release|data)' "$WF" || fail "wrong environment"
awk '{ match($0, /^ */); ind = RLENGTH } /^ *(- )?run:/ { r = 1; ri = ind; if ($0 ~ /\$\{\{/) bad = 1; next } r && ind > ri { if ($0 ~ /\$\{\{/) bad = 1; next } { r = 0 } END { exit bad }' "$WF" || fail 'expression inside a run: line'
! grep -E 'uses:' "$WF" | grep -vE '@[0-9a-f]{40}( |$)' || fail "an action is not pinned by full sha"
[ "$(grep -c 'uat-smoke.sh run\|uat-smoke.sh validate_base_url\|guard' "$WF")" -ge 3 ] || fail "guard missing"
echo "PASS: workflow static checks"
