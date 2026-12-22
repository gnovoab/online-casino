#!/usr/bin/env bash
# uat-smoke (ai-task-board#240, #317; ADR-008 s4, s5, s6): read-mostly, credential-free smoke of the HOSTED UAT frontend and,
# through its same-origin /v1/ proxy, the backend. Depends only on the base URL of the frontend. Sends no credential, creates no
# account, never rolls back (a failed smoke reports; rollback only after owner approval, ADR-008 s6). Decision logic is tested
# offline by uat-smoke.test.sh with a stub curl. Reuses die/valid_date/guard from uat-release.sh. Bash 3.2 compatible.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=uat-release.sh
. "$HERE/uat-release.sh"
# Allow-list of UAT frontend service names (runbook casino/docs/uat-smoke.md). Exactly one label under onrender.com; no wildcard beyond the optional suffix Render adds on a name clash.
HOST_PATTERN='^casino-uat-frontend(-[a-z0-9]{1,8})?\.onrender\.com$'
WAKE_FRONTEND_S="${WAKE_FRONTEND_S:-120}"; WAKE_BACKEND_S="${WAKE_BACKEND_S:-300}"; RETRY_S="${RETRY_S:-10}"
# Pinned UAT per-IP limits (ADR-008 s4.4) asserted on the routes the smoke can reach without a credential.
EXPECT_REFRESH_LIMIT=60; EXPECT_LOGOUT_LIMIT=60
NOT_COVERED="register/login round trip (ADR-008 allows no synthetic smoke account; per-IP login and register limits are 5 and shared); login and register RateLimit-Limit; active Spring profile uat (not observable from outside, deploy asserts it); deployed digest and revision (owner reads the Render dashboard); backend direct URL (smoke depends on the frontend URL only); client-IP probes P1-P3 (two networks); authenticated journeys (Product QA)"
san() { printf '%s' "$1" | tr -c '[:alnum:] ._()@:/,+=;-' '?' | cut -c1-80; }
# validate_base_url <url>: https only, no userinfo, port, path, query or fragment, host on the allow-list. Prints the origin.
validate_base_url() {
  local u="${1:-}" host
  [[ "$u" =~ ^https://([^/?#@:]+)/?$ ]] || die "base_url must be https://<host> with no userinfo, port, path, query or fragment"
  host="${BASH_REMATCH[1]}"
  [[ "$host" =~ $HOST_PATTERN ]] || die "base_url host is not on the UAT frontend allow-list (casino/docs/uat-smoke.md)"
  echo "https://$host"
}
# req <method> <path> [curl header args...]: one request, no redirects, https only, no cookie jar. Sets CODE, HDR (file), BODY (file).
req() {
  local m="$1" p="$2"; shift 2
  HDR="$WORK/h.$((++N))"; BODY="$WORK/b.$N"
  CODE="$(curl -sS --proto '=https' --tlsv1.2 --max-time 30 -X "$m" -D "$HDR" -o "$BODY" -w '%{http_code}' "$@" "$BASE$p" 2> "$WORK/e" || true)"
  [[ "$CODE" =~ ^[0-9]{3}$ ]] || CODE=000
}
# hval <header name>: value of the last matching header in $HDR (case-insensitive, CR removed, printable only; row() truncates for display).
hval() { awk -v n="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')" -F': *' 'tolower($1) == n { v = $2 } END { print v }' "$HDR" | tr -d '\r' | tr -c '[:alnum:] ._()@:/,+=;'"'"'-\n' '?'; }
# row <PASS|FAIL> <check> <detail>
row() { printf '| %s | %s | %s |\n' "$1" "$2" "$(san "$3")" >> "$WORK/rows"; [ "$1" = PASS ] || FAILS=$((FAILS + 1)); }
# expect <check> <ok: 0|1> <detail>
expect() { if [ "$2" = 0 ]; then row PASS "$1" "$3"; else row FAIL "$1" "$3"; fi; }
# wake <path> <budget seconds>: GET until 200 or the budget is spent (free-tier cold starts, ADR-008 s2).
wake() {
  local waited=0
  while :; do
    req GET "$1"; [ "$CODE" = 200 ] && return 0
    (( waited + RETRY_S <= $2 )) || return 1
    sleep "${SMOKE_SLEEP:-$RETRY_S}"; waited=$((waited + RETRY_S))
  done
}
# headers_ok <check>: the edge security headers (ADR-008 s5, #269) are present on the response in $HDR.
headers_ok() {
  local h bad="" csp
  for h in Content-Security-Policy Strict-Transport-Security X-Content-Type-Options Referrer-Policy Cross-Origin-Opener-Policy Permissions-Policy X-Robots-Tag; do
    [ -n "$(hval "$h")" ] || bad="$bad $h"
  done
  csp="$(hval Content-Security-Policy)"
  [ "$(hval X-Content-Type-Options)" = nosniff ] || bad="$bad nosniff"
  [ "$(hval Cross-Origin-Opener-Policy)" = same-origin ] || bad="$bad coop-value"
  [[ "$csp" == *"object-src 'none'"* && "$csp" == *"frame-ancestors 'none'"* ]] || bad="$bad csp-value"
  [[ "$(hval X-Robots-Tag)" == *noindex* ]] || bad="$bad noindex"
  if [ -z "$bad" ]; then expect "$1" 0 "all 7 headers present, values as pinned"; else expect "$1" 1 "missing or wrong:$bad"; fi
}
# limit_check <check> <route> <expected limit>: POST with no cookie; the per-IP limiter runs before any session check (ADR-005), so no account is touched.
limit_check() {
  local got rem
  req POST "$2" -H "Origin: $BASE" -H 'X-Casino-Client: web' -H 'Content-Length: 0'
  got="$(hval RateLimit-Limit)"; rem="$(hval RateLimit-Remaining)"
  if [ "$CODE" = 429 ]; then expect "$1" 1 "429: the shared per-IP bucket is exhausted, retry after the window"
  elif [ "$got" = "$3" ] && [[ "$rem" =~ ^[0-9]+$ ]]; then expect "$1" 0 "HTTP $CODE, RateLimit-Limit $got, remaining $rem"
  else expect "$1" 1 "HTTP $CODE, RateLimit-Limit '${got:-absent}', expected $3"; fi
}
# smoke: the gate. Env: BASE_URL. Exit 0 only if every check passes.
smoke() {
  local origin body
  BASE="$(validate_base_url "$BASE_URL")"; WORK="$(mktemp -d "${TMPDIR:-/tmp}/uat-smoke.XXXXXX")"; trap 'rm -rf "$WORK"' EXIT; N=0; FAILS=0; : > "$WORK/rows"
  if wake /healthz "$WAKE_FRONTEND_S"; then expect "frontend liveness /healthz" 0 "HTTP 200"; else expect "frontend liveness /healthz" 1 "HTTP $CODE after ${WAKE_FRONTEND_S}s"; fi
  req GET /; body="$(cat "$BODY")"
  if [ "$CODE" = 200 ] && [[ "$body" == *'<meta name="casino-environment" content="uat" />'* ]]; then expect "SPA served with UAT marker" 0 "HTTP 200, casino-environment=uat"; else expect "SPA served with UAT marker" 1 "HTTP $CODE, marker not uat"; fi
  headers_ok "security headers on /"
  if wake /v1/lobby/games "$WAKE_BACKEND_S" && [[ "$(hval Content-Type)" == *json* ]]; then expect "backend reachable via /v1/lobby/games" 0 "HTTP 200 JSON (backend and database awake)"; else expect "backend reachable via /v1/lobby/games" 1 "HTTP $CODE after ${WAKE_BACKEND_S}s"; fi
  headers_ok "security headers on /v1/"
  req GET /v1/players/me
  if [ "$CODE" = 401 ]; then expect "auth enforced on /v1/players/me" 0 "HTTP 401 without credential"; else expect "auth enforced on /v1/players/me" 1 "HTTP $CODE, expected 401"; fi
  req GET /v1/lobby/games -H 'Origin: https://foreign.invalid'
  if [ "$CODE" = 403 ]; then expect "edge drops a foreign Origin on /v1/" 0 "HTTP 403"; else expect "edge drops a foreign Origin on /v1/" 1 "HTTP $CODE, expected 403"; fi
  req GET /actuator/health; body="$(cat "$BODY")"
  if [[ "$body" == *'"status"'* && "$body" == *'"UP"'* ]]; then expect "actuator not exposed via frontend" 1 "health JSON returned"; else expect "actuator not exposed via frontend" 0 "no health JSON via the frontend"; fi
  limit_check "RateLimit-Limit on refresh = $EXPECT_REFRESH_LIMIT" /v1/auth/refresh "$EXPECT_REFRESH_LIMIT"
  limit_check "RateLimit-Limit on logout = $EXPECT_LOGOUT_LIMIT" /v1/auth/logout "$EXPECT_LOGOUT_LIMIT"
  report smoke
}
# probe_p4: OPTIONAL, not a gate (ADR-008 s4.5). Forged X-Forwarded-For must not mint a new bucket on the frontend path: RateLimit-Remaining must fall on every call.
# Four calls on top of one baseline, refresh with no cookie, documentation-range addresses only. P1-P3 need two networks and stay a manual procedure.
probe_p4() {
  local i prev="" cur
  BASE="$(validate_base_url "$BASE_URL")"; WORK="$(mktemp -d "${TMPDIR:-/tmp}/uat-smoke.XXXXXX")"; trap 'rm -rf "$WORK"' EXIT; N=0; FAILS=0; : > "$WORK/rows"
  for i in 0 1 2 3 4; do
    if [ "$i" = 0 ]; then req POST /v1/auth/refresh -H "Origin: $BASE" -H 'X-Casino-Client: web' -H 'Content-Length: 0'
    else req POST /v1/auth/refresh -H "Origin: $BASE" -H 'X-Casino-Client: web' -H 'Content-Length: 0' -H "X-Forwarded-For: 203.0.113.$((i * 10))"; fi
    cur="$(hval RateLimit-Remaining)"
    if ! [[ "$cur" =~ ^[0-9]+$ ]]; then expect "P4 call $i" 1 "HTTP $CODE, no numeric RateLimit-Remaining"; continue; fi
    if [ -z "$prev" ]; then expect "P4 baseline" 0 "remaining $cur"
    elif (( cur < prev )); then expect "P4 forged value $i, same bucket" 0 "remaining $prev to $cur"
    else expect "P4 forged value $i, same bucket" 1 "remaining $prev to $cur (new bucket, or window reset)"; fi
    prev="$cur"
  done
  report probe-p4
}
# report <smoke|probe-p4>: Owner Message Standard shape (state, action, table, details). Never prints a body or a credential.
report() {
  if [ "$FAILS" = 0 ]; then echo "DONE: $1 passed (see Not covered)"; echo "Nothing needed from you."
  else
    echo "WAITING ON YOU: $1 failed $FAILS check(s); nothing was rolled back"
    echo "Action: read the failed rows, then decide on rollback or a fix | Where: this run summary | Paste: nothing"
  fi
  printf '\n| Result | Check | Detail |\n| --- | --- | --- |\n'; cat "$WORK/rows"
  printf '\nDetails\nTarget: %s (UTC %s)\nRollback is never automatic (ADR-008 s6); only the owner approves it.\n' "$BASE" "$(date -u +%FT%TZ)"
  [ "$1" = smoke ] && printf 'Not covered: %s.\n' "$NOT_COVERED"
  [ "$1" != probe-p4 ] || [ "$FAILS" = 0 ] || echo "Re-run once (a window reset also looks like this). A repeat is a High limiter bypass (ADR-008 s4.5): UAT must not open."
  [ "$FAILS" = 0 ] || printf '\nAsk: decide whether to roll back (owner approval) or fix forward.\n'
  [ "$FAILS" = 0 ]
}
# run <smoke|probe_p4>: guard first (main, kill switch, expiry), then the checks in a child bash so set -e applies; summary to the step summary.
run() {
  local out rc=0
  guard
  out="$(bash "${BASH_SOURCE[0]}" "$1")" || rc=$?
  echo "$out"; [ -z "${GITHUB_STEP_SUMMARY:-}" ] || echo "$out" >> "$GITHUB_STEP_SUMMARY"
  return "$rc"
}
[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
