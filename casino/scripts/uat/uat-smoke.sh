#!/usr/bin/env bash
# uat-smoke (ai-task-board#240, #317; ADR-008 s4, s5, s6): read-mostly, credential-free smoke of the HOSTED UAT frontend and,
# through its same-origin /v1/ proxy, the backend. Depends only on the base URL of the frontend. Sends no credential, creates no
# account, never rolls back (a failed smoke reports; rollback only after owner approval, ADR-008 s6). Decision logic is tested
# offline by uat-smoke.test.sh with a stub curl. Reuses die/valid_date/guard from uat-release.sh. Bash 3.2 compatible.
set -euo pipefail
export LC_ALL=C
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=uat-release.sh
. "$HERE/uat-release.sh"
# Allow-list of UAT frontend service names (runbook casino/docs/uat-smoke.md). Exactly one label under onrender.com; no wildcard beyond the optional suffix Render adds on a name clash.
HOST_PATTERN='^casino-uat-frontend(-[a-z0-9]{1,8})?\.onrender\.com$'
# Optional exact-host pin: repository variable UAT_FRONTEND_HOST (owner sets it once the Render service exists). Empty or unset: the pattern alone applies.
# Wake budgets are wall-clock seconds. Worst case: 120 + 300 + the last request of each wake (15 s) + six requests (20 s) is about 10 minutes; the job allows 20.
WAKE_FRONTEND_S="${WAKE_FRONTEND_S:-120}"; WAKE_BACKEND_S="${WAKE_BACKEND_S:-300}"; RETRY_S="${RETRY_S:-10}"; WAKE_REQ_S="${WAKE_REQ_S:-15}"; REQ_S="${REQ_S:-20}"
# Pinned UAT per-IP limits (ADR-008 s4.4) asserted on the routes the smoke can reach without a credential.
EXPECT_REFRESH_LIMIT=60; EXPECT_LOGOUT_LIMIT=60
NOT_COVERED="register/login round trip (ADR-008 allows no synthetic smoke account; per-IP login and register limits are 5 and shared); login and register RateLimit-Limit; active Spring profile uat (not observable from outside, deploy asserts it); deployed digest and revision (owner reads the Render dashboard); backend direct URL (smoke depends on the frontend URL only); client-IP probes P1-P3 (two networks); authenticated journeys (Product QA)"
san() { printf '%s' "$1" | tr -c '[:alnum:] ._()@:/,+=;-' '?' | cut -c1-80; }
# validate_base_url <url>: https only, no userinfo, port, path, query or fragment, host on the allow-list. Prints the origin.
validate_base_url() {
  local u="${1:-}" host
  [[ "$u" =~ ^[[:graph:]]*$ ]] || die "base_url must be plain printable ASCII (no whitespace, newline or non-ASCII)"
  [[ "$u" =~ ^https://([^/?#@:]+)/?$ ]] || die "base_url must be https://<host> with no userinfo, port, path, query or fragment"
  host="${BASH_REMATCH[1]}"
  [[ "$host" =~ $HOST_PATTERN ]] || die "base_url host is not on the UAT frontend allow-list (casino/docs/uat-smoke.md)"
  [ -z "${UAT_FRONTEND_HOST:-}" ] || [ "$host" = "$UAT_FRONTEND_HOST" ] || die "base_url host is not the pinned UAT_FRONTEND_HOST"
  echo "https://$host"
}
# req <method> <path> [curl header args...]: one request, no redirects, https only, no cookie jar, body capped at 1 MB. Sets CODE, CURL_RC, HDR, BODY.
# HDR and BODY always exist (empty when curl wrote nothing), so an unreachable route still yields a row and the report.
req() {
  local m="$1" p="$2"; shift 2
  HDR="$WORK/h.$((++N))"; BODY="$WORK/b.$N"; : > "$HDR"; : > "$BODY"; CURL_RC=0
  CODE="$(curl -sS --proto '=https' --tlsv1.2 --max-time "$REQ_S" --max-filesize 1048576 -X "$m" -D "$HDR" -o "$BODY" -w '%{http_code}' "$@" "$BASE$p" 2> "$WORK/e")" || CURL_RC=$?
  [[ "$CODE" =~ ^[0-9]{3}$ ]] || CODE=000
}
# hc: "HTTP <code>", plus the curl exit status (a number, nothing else) when no HTTP status was received.
hc() { if [ "$CODE" = 000 ]; then echo "HTTP 000 (curl exit $CURL_RC)"; else echo "HTTP $CODE"; fi; }
# hval <header name>: value of the last matching header in $HDR (case-insensitive, CR removed, printable only; row() truncates for display).
hval() { awk -v n="$(printf '%s' "$1" | tr '[:upper:]' '[:lower:]')" -F': *' 'tolower($1) == n { v = $2 } END { print v }' "$HDR" | tr -d '\r' | tr -c '[:alnum:] ._()@:/,+=;'"'"'\n-' '?'; }
# row <PASS|FAIL> <check> <detail>
row() { printf '| %s | %s | %s |\n' "$1" "$2" "$(san "$3")" >> "$WORK/rows"; printf '[%s] %s: %s\n' "$1" "$2" "$(san "$3")"; [ "$1" = PASS ] || FAILS=$((FAILS + 1)); }
# expect <check> <ok: 0|1> <detail>
expect() { if [ "$2" = 0 ]; then row PASS "$1" "$3"; else row FAIL "$1" "$3"; fi; }
# wake <path> <budget seconds>: GET until 200 or the wall-clock budget is spent (free-tier cold starts, ADR-008 s2). Short per-request limit while waking.
# SMOKE_SLEEP (tests only) shortens the sleep; the skipped time is still counted so the budget logic is the one that runs in CI.
wake() {
  local start=$SECONDS skew=0 s="${SMOKE_SLEEP:-$RETRY_S}" REQ_S="$WAKE_REQ_S"
  while :; do
    req GET "$1"; [ "$CODE" = 200 ] && return 0
    (( SECONDS - start + skew + RETRY_S <= $2 )) || return 1
    sleep "$s"; skew=$((skew + RETRY_S - s))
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
  elif [ "$got" = "$3" ] && [[ "$rem" =~ ^[0-9]+$ ]]; then expect "$1" 0 "$(hc), RateLimit-Limit $got, remaining $rem"
  else expect "$1" 1 "$(hc), RateLimit-Limit '${got:-absent}', expected $3"; fi
}
# smoke: the gate. Env: BASE_URL. Exit 0 only if every check passes.
smoke() {
  local body
  BASE="$(validate_base_url "$BASE_URL")"; WORK="$(mktemp -d "${TMPDIR:-/tmp}/uat-smoke.XXXXXX")"; trap 'rm -rf "$WORK"' EXIT; N=0; FAILS=0; : > "$WORK/rows"
  if wake /healthz "$WAKE_FRONTEND_S"; then expect "frontend liveness /healthz" 0 "HTTP 200"; else expect "frontend liveness /healthz" 1 "$(hc) after ${WAKE_FRONTEND_S}s"; fi
  req GET /; body="$(cat "$BODY")"
  if [ "$CODE" = 200 ] && [[ "$body" == *'<meta name="casino-environment" content="uat" />'* ]]; then expect "SPA served with UAT marker" 0 "HTTP 200, casino-environment=uat"; else expect "SPA served with UAT marker" 1 "$(hc), marker not uat"; fi
  headers_ok "security headers on /"
  if wake /v1/lobby/games "$WAKE_BACKEND_S" && [[ "$(hval Content-Type)" == *json* ]]; then expect "backend reachable via /v1/lobby/games" 0 "HTTP 200 JSON (backend and database awake)"; else expect "backend reachable via /v1/lobby/games" 1 "$(hc) after ${WAKE_BACKEND_S}s"; fi
  headers_ok "security headers on /v1/"
  req GET /v1/players/me
  if [ "$CODE" = 401 ]; then expect "auth enforced on /v1/players/me" 0 "HTTP 401 without credential"; else expect "auth enforced on /v1/players/me" 1 "$(hc), expected 401"; fi
  req GET /v1/lobby/games -H 'Origin: https://foreign.invalid'
  if [ "$CODE" = 403 ]; then expect "edge drops a foreign Origin on /v1/" 0 "HTTP 403"; else expect "edge drops a foreign Origin on /v1/" 1 "$(hc), expected 403"; fi
  req GET /actuator/health; body="$(cat "$BODY")"
  if [[ "$body" == *'"status"'* && "$body" == *'"UP"'* ]]; then expect "actuator not exposed via frontend" 1 "health JSON returned"; else expect "actuator not exposed via frontend" 0 "no health JSON via the frontend"; fi
  limit_check "RateLimit-Limit on refresh = $EXPECT_REFRESH_LIMIT" /v1/auth/refresh "$EXPECT_REFRESH_LIMIT"
  limit_check "RateLimit-Limit on logout = $EXPECT_LOGOUT_LIMIT" /v1/auth/logout "$EXPECT_LOGOUT_LIMIT"
  report smoke
}
# probe_p4: OPTIONAL, not a gate (ADR-008 s4.5). Forged X-Forwarded-For must not mint a new bucket on the frontend path: RateLimit-Remaining must fall on every call.
# Four calls on top of one baseline, refresh with no cookie, documentation-range addresses only. P1-P3 need two networks and stay a manual procedure.
# Skipped as inconclusive when the baseline RateLimit-Limit is not the pinned 60 (PR #107 not deployed). BYPASS counts only same-bucket failures.
probe_p4() {
  local i prev="" cur lim
  BASE="$(validate_base_url "$BASE_URL")"; WORK="$(mktemp -d "${TMPDIR:-/tmp}/uat-smoke.XXXXXX")"; trap 'rm -rf "$WORK"' EXIT; N=0; FAILS=0; BYPASS=0; : > "$WORK/rows"
  for i in 0 1 2 3 4; do
    if [ "$i" = 0 ]; then req POST /v1/auth/refresh -H "Origin: $BASE" -H 'X-Casino-Client: web' -H 'Content-Length: 0'
    else req POST /v1/auth/refresh -H "Origin: $BASE" -H 'X-Casino-Client: web' -H 'Content-Length: 0' -H "X-Forwarded-For: 203.0.113.$((i * 10))"; fi
    cur="$(hval RateLimit-Remaining)"; lim="$(hval RateLimit-Limit)"
    if ! [[ "$cur" =~ ^[0-9]+$ ]]; then expect "P4 call $i" 1 "$(hc), no numeric RateLimit-Remaining"; continue; fi
    if [ "$i" = 0 ] && [ "$lim" != "$EXPECT_REFRESH_LIMIT" ]; then expect "P4 skipped" 1 "baseline RateLimit-Limit '${lim:-absent}' is not $EXPECT_REFRESH_LIMIT (PR #107 limit not deployed)"; break; fi
    if [ -z "$prev" ]; then expect "P4 baseline" 0 "remaining $cur"
    elif (( cur < prev )); then expect "P4 forged value $i, same bucket" 0 "remaining $prev to $cur"
    else BYPASS=1; expect "P4 forged value $i, same bucket" 1 "remaining $prev to $cur (new bucket, or window reset)"; fi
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
  if [ "$1" = probe-p4 ] && [ "$FAILS" != 0 ]; then
    if [ "$BYPASS" != 0 ]; then
      echo "::error title=P4 limiter bypass::a forged X-Forwarded-For did not draw down the same bucket; see the run summary"
      echo "Re-run once (a window reset also looks like this). A repeat is a High limiter bypass (ADR-008 s4.5): UAT must not open."
    else
      echo "::warning title=P4 inconclusive::a P4 call failed or the 60 per minute limit is not deployed; this is not evidence of a bypass"
      echo "Inconclusive, not a bypass: fix the failed call or deploy the 60 per minute limit (PR #107), then re-run P4."
    fi
  fi
  [ "$FAILS" = 0 ] || printf '\nAsk: decide whether to roll back (owner approval) or fix forward.\n'
  [ "$FAILS" = 0 ]
}
# run <smoke|probe_p4>: guard first (main, kill switch, expiry), then the checks in a subshell so set -e applies. Output streams to the log as each check
# completes and is appended to the step summary live (tee), so a timeout still leaves the partial rows.
run() {
  guard
  case "${1:-}" in smoke | probe_p4) ;; *) die "run: unknown check '${1:-}'" ;; esac
  ( "$1" ) | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
}
if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  case "${1:-}" in validate_base_url | run) "$@" ;; *) die "usage: uat-smoke.sh validate_base_url <url> | run <smoke|probe_p4>" ;; esac
fi
