#!/usr/bin/env bash
# uat-journeys (Product QA catalogue J1-J10, ADR-008 s4.4): customer journeys against the HOSTED UAT frontend and, through its same-origin /v1/, the backend.
# OWNER DIRECTIVE 2026-12-23: synthetic accounts (example.invalid emails), created against casino-uat only, never production, no real personal data, left in
# place, at most about 10 registrations per run. No secret, no vendor key: passwords are generated in the run, masked, held in files and shell variables only,
# never in argv (curl reads headers from a config on stdin and bodies from private files) and never in the evidence. Pure bash and curl (jq for JSON).
# Pacing is hard: register and login are 5 per minute per IP (ADR-008 s4.4, all testers combined), so at most WINDOW_MAX (3, security criterion M1) calls per bucket
# per window, then a PACE_S sleep. A run may still briefly share the bucket with testers: accepted risk R-UAT-RL1 (#244); the quiet window is a process rule, not a control.
# Any 429 aborts the run (no retry loop). Decision logic is tested offline by uat-journeys.test.sh with a stub curl. Bash 3.2 compatible.
set -euo pipefail
export LC_ALL=C
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=uat-smoke.sh
. "$HERE/uat-smoke.sh" # validate_base_url (the frontend allow-list), hval, san; sources uat-release.sh (die, guard, validate_digest, validate_sha)
WINDOW_MAX="${WINDOW_MAX:-3}" PACE_S="${PACE_S:-65}" REG_MAX="${REG_MAX:-10}" WAKE_FRONTEND_S="${WAKE_FRONTEND_S:-120}" WAKE_BACKEND_S="${WAKE_BACKEND_S:-300}" RETRY_S="${RETRY_S:-10}" # REQ_S (20 s per request) comes from uat-smoke.sh
PLAN="J1 lobby | J2 register (valid, under 18, duplicate email, duplicate username, bad field, gamstop prefix) | J3 login, wrong password, refresh, logout | J4 wallet | J5 deposits and idempotency | J6 withdrawals | J7 self-exclusion on a throwaway account | J10 hardening paths. Registrations: 7 requests, 2 accounts kept"
NOT_COVERED="J8 and J9 (games and virtual sports are not in this run); deployed digests are recorded inputs, not observed (Proxy: the running service digest needs the Render dashboard); UI rendering (API journeys only); email verification and real GAMSTOP (simulated adapter)"
HDRS="journey step call status expect result ratelimit-remaining utc"
# ---- environment checks ---------------------------------------------------------------------------------------------------------------------------------
# inputs: validates every input and prints the header lines; dies on a missing or malformed digest, sha, run id or provenance.
inputs() {
  BASE="$(validate_base_url "${BASE_URL:-}")"
  validate_sha "${GITHUB_SHA:-}"; validate_digest "${BACKEND_DIGEST:-}"; validate_digest "${FRONTEND_DIGEST:-}"
  [[ "${GITHUB_RUN_ID:-}" =~ ^[0-9]{1,15}$ && "${GITHUB_RUN_ATTEMPT:-1}" =~ ^[0-9]{1,3}$ ]] || die "GITHUB_RUN_ID or GITHUB_RUN_ATTEMPT missing or not numeric"
  PROV="$(san "${DIGEST_PROVENANCE:-}")"; [ -n "$PROV" ] || die "DIGEST_PROVENANCE is required: say where the two digests came from"
  RID="${GITHUB_RUN_ID}x${GITHUB_RUN_ATTEMPT:-1}" # the x keeps run 12 attempt 34 apart from run 123 attempt 4
}
# ---- evidence -------------------------------------------------------------------------------------------------------------------------------------------
# row <journey> <step> <call> <status> <expect> <PASS|FAIL|SKIP> <remaining>: one TSV line, only these fields, never a body, token or cookie value.
row() {
  printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$1" "$2" "$(san "$3")" "$4" "$(san "$5")" "$6" "$(san "${7:--}")" "$(date -u +%FT%TZ)" >> "$ROWS"
  printf '[%s] %s %s: %s %s\n' "$6" "$1" "$2" "$(san "$3")" "$4"
  [ "$6" = FAIL ] && FAILS=$((FAILS + 1)); return 0
}
# evidence: markdown and JSON from the rows file. Rows are appended straight into the evidence directory, so even a timeout kill (no trap) keeps them in the artifact.
evidence() {
  [ -n "${ROWS:-}" ] && [ -f "$ROWS" ] || return 0
  local md="$EVIDENCE_DIR/uat-journeys-$RID.md" js="$EVIDENCE_DIR/uat-journeys-$RID.json"
  {
    printf '# UAT journey evidence\n\n- run id: %s\n- main sha: %s\n- frontend url: %s\n- backend image digest: %s\n- frontend image digest: %s\n- digest provenance: %s\n' "$RID" "$GITHUB_SHA" "$BASE" "$BACKEND_DIGEST" "$FRONTEND_DIGEST" "$PROV"
    printf -- '- digest binding: Proxy (recorded inputs; the digest of the running service is not observable without a vendor key)\n- started UTC: %s\n- status: %s\n- synthetic accounts: example.invalid, casino-uat only, left in place (owner directive 2026-12-23)\n\n' "$STARTED" "${STATUS:-incomplete}"
    printf '| journey | step | call | status | expected | result | RateLimit-Remaining | UTC |\n| --- | --- | --- | --- | --- | --- | --- | --- |\n'
    awk -F'\t' '{ printf "| %s | %s | %s | %s | %s | %s | %s | %s |\n", $1, $2, $3, $4, $5, $6, $7, $8 }' "$ROWS"
  } > "$md"
  jq -R -s --arg id "$RID" --arg sha "$GITHUB_SHA" --arg url "$BASE" --arg bd "$BACKEND_DIGEST" --arg fd "$FRONTEND_DIGEST" --arg pv "$PROV" --arg st "$STARTED" --arg status "${STATUS:-incomplete}" '
    { run_id: $id, main_sha: $sha, frontend_url: $url, backend_image_digest: $bd, frontend_image_digest: $fd, digest_provenance: $pv, digest_binding: "Proxy", started_utc: $st, status: $status,
      steps: [ split("\n")[] | select(length > 0) | split("\t") | {journey: .[0], step: .[1], call: .[2], status: .[3], expected: .[4], result: .[5], ratelimit_remaining: .[6], utc: .[7]} ] }' "$ROWS" > "$js"
}
# ---- requests -------------------------------------------------------------------------------------------------------------------------------------------
# do_curl <method> <path>: one request. Headers (including any bearer) go to curl on stdin; the body is a private file. Sets CODE, HDR, BODY, CURL_RC.
# Globals read: C_BODY (body file), C_TOK (bearer), C_IDEM (Idempotency-Key), C_JAR (1: cookie jar). Never a redirect, https only, body capped at 1 MB.
do_curl() {
  local m="$1" p="$2" extra=()
  HDR="$WORK/h.$((++N))"; BODY="$WORK/b.$N"; : > "$HDR"; : > "$BODY"; CURL_RC=0
  [ "${C_JAR:-0}" = 1 ] && extra+=(-b "$WORK/jar" -c "$WORK/jar")
  CODE="$({
    printf 'header = "Origin: %s"\nheader = "X-Casino-Client: web"\nheader = "Content-Type: application/json"\n' "$BASE"
    [ -z "${C_TOK:-}" ] || printf 'header = "Authorization: Bearer %s"\n' "$C_TOK"
    [ -z "${C_IDEM:-}" ] || printf 'header = "Idempotency-Key: %s"\n' "$C_IDEM"
    [ -z "${C_BODY:-}" ] || printf 'data-binary = "@%s"\n' "$C_BODY"
  } | curl -sS --proto '=https' --tlsv1.2 --max-time "$REQ_S" --max-filesize 1048576 -X "$m" -D "$HDR" -o "$BODY" -w '%{http_code}' -K - ${extra[@]+"${extra[@]}"} "$BASE$p" 2> "$WORK/e")" || CURL_RC=$?
  [[ "$CODE" =~ ^[0-9]{3}$ ]] || CODE=000
}
# pace <register|login>: before the call. WINDOW_MAX calls per bucket per window, then sleep PACE_S (65) and start a new window. Counts every call, failed or not.
pace() {
  local v="CNT_$1" n; n="${!v:-0}"
  if (( n >= WINDOW_MAX )); then printf 'pace: %s bucket used %s of 5 per minute in this window, sleeping %ss\n' "$1" "$n" "$PACE_S"; sleep "$PACE_S"; CNT_register=0; CNT_login=0; n=0; fi
  printf -v "$v" '%s' $((n + 1))
  if [ "$1" = register ]; then REGS=$((REGS + 1)); (( REGS <= REG_MAX )) || die "registration cap $REG_MAX reached: refusing to create more accounts"; fi
}
# call <journey> <step> <expected-codes (regex alternation, e.g. 200|201)> <method> <path>: record one row, abort the run on 429, clear the per-call globals.
call() {
  local j="$1" s="$2" want="$3" m="$4" p="$5" res=FAIL
  case "$p" in /v1/auth/register) pace register ;; /v1/auth/login) pace login ;; esac
  do_curl "$m" "$p"
  C_BODY=""; C_TOK=""; C_IDEM=""; C_JAR=0
  [[ "$CODE" =~ ^($want)$ ]] && res=PASS
  row "$j" "$s" "$m $p" "$(hc | sed 's/^HTTP //')" "$want" "$res" "$(hval RateLimit-Remaining)"
  if [ "$CODE" = 429 ]; then STATUS="ABORTED on 429"; die "429 received on $m $p: the shared limit is exhausted; aborting without retry (partial evidence kept)"; fi
  [ "$res" = PASS ]
}
# need <journey> <step> <variable name>: SKIP row (counted as a failure) when a prerequisite from an earlier step is missing.
need() { [ -n "${!3:-}" ] && return 0; row "$1" "$2" "(prerequisite $3 missing)" - - SKIP -; FAILS=$((FAILS + 1)); return 1; }
# tok_ok <token>: S3, a bearer token goes into the curl config only if it is [A-Za-z0-9._-]+ (no newline or quote can add a header); then it is masked in the runner log (stderr).
tok_ok() { [[ "$1" =~ ^[A-Za-z0-9._-]+$ ]] && [ "$1" != null ] || return 1; [ "${GITHUB_ACTIONS:-}" != true ] || echo "::add-mask::$1" >&2; return 0; }
jget() { jq -r "$1" "$BODY" 2> /dev/null || true; }
# cents <decimal string>: integer cents, exact (no float).
cents() { printf '%s' "$1" | awk -F. 'NF == 2 { printf "%d", $1 * 100 + substr($2 "00", 1, 2); next } { printf "%d", $1 * 100 }'; }
wake() { # wake <path> <budget>: GET until 200 inside the wall-clock budget (free-tier cold start); no row, a failure surfaces in J1
  local start=$SECONDS; C_BODY=""; C_TOK=""; C_IDEM=""; C_JAR=0
  while :; do do_curl GET "$1"; [ "$CODE" = 200 ] && return 0; (( SECONDS - start + RETRY_S <= $2 )) || return 1; sleep "$RETRY_S"; done
}
newpw() { LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 24 || true; }
# reg_body <file> <email> <username> <password> <dob> <postcode>: private JSON body for register.
reg_body() { PWV="$4" jq -n --arg e "$2" --arg u "$3" --arg d "$5" --arg z "$6" '{firstName:"Synthetic", lastName:"Tester", dateOfBirth:$d, addressLine1:"1 Test Street", city:"Testville", postcode:$z, country:"GB", email:$e, username:$u, password:$ENV.PWV}' > "$1"; }
# ---- journeys -------------------------------------------------------------------------------------------------------------------------------------------
j1() {
  if wake /healthz "$WAKE_FRONTEND_S" && wake /v1/lobby/games "$WAKE_BACKEND_S"; then :; fi
  C_BODY=""; call J1 spa-served 200 GET / || true
  call J1 lobby-games 200 GET /v1/lobby/games || true
  [[ "$(hval Content-Type)" == *json* ]] && row J1 lobby-json "GET /v1/lobby/games" "$CODE" json PASS - || row J1 lobby-json "GET /v1/lobby/games" "$CODE" json FAIL -
}
j2() {
  local f="$WORK/reg.json" yr; yr="$(( $(date -u +%Y) - 10 ))"
  reg_body "$f" "$EMAIL_A" "$USER_A" "$PW_A" 1990-01-01 "SW1A 2AA"; C_BODY="$f"; call J2 register-valid 201 POST /v1/auth/register || true
  reg_body "$f" "pqa${RID}u@example.invalid" "pqa${RID}u" "$PW_A" "$yr-01-01" "SW1A 2AA"; C_BODY="$f"; call J2 register-under-18 422 POST /v1/auth/register || true
  reg_body "$f" "$EMAIL_A" "pqa${RID}d1" "$PW_A" 1990-01-01 "SW1A 2AA"; C_BODY="$f"; call J2 register-duplicate-email 409 POST /v1/auth/register || true
  reg_body "$f" "pqa${RID}d2@example.invalid" "$USER_A" "$PW_A" 1990-01-01 "SW1A 2AA"; C_BODY="$f"; call J2 register-duplicate-username 409 POST /v1/auth/register || true
  reg_body "$f" "pqa${RID}z@example.invalid" "pqa${RID}z" "$PW_A" 1990-01-01 "X"; C_BODY="$f"; call J2 register-bad-postcode 400 POST /v1/auth/register || true
  reg_body "$f" "gamstop-excluded.pqa${RID}@example.invalid" "pqa${RID}g" "$PW_A" 1990-01-01 "SW1A 2AA"; C_BODY="$f"; call J2 register-gamstop-excluded 403 POST /v1/auth/register || true
  reg_body "$f" "$EMAIL_B" "$USER_B" "$PW_B" 1990-01-01 "SW1A 2AA"; C_BODY="$f"; call J2 register-throwaway 201 POST /v1/auth/register && THROWAWAY_OK=1 || true
}
# cookie_flags: the flags (never the value) of the refresh cookie set in $HDR.
cookie_flags() { awk 'tolower($0) ~ /^set-cookie: __secure-casino_rt=/ { f = "__Secure-prefix"; if (tolower($0) ~ /; *secure/) f = f " Secure"; if (tolower($0) ~ /; *httponly/) f = f " HttpOnly"; print f }' "$HDR" | tail -n1; }
j3_login() {
  local f="$WORK/login.json" fl
  PWV="$PW_A" jq -n --arg i "$EMAIL_A" '{identifier:$i, password:$ENV.PWV}' > "$f"; C_BODY="$f"; C_JAR=1
  if call J3 login 200 POST /v1/auth/login; then TOK_A="$(jget .accessToken)"; fl="$(cookie_flags)"
    [ "$fl" = "__Secure-prefix Secure HttpOnly" ] && row J3 cookie-flags "Set-Cookie refresh" "$fl" "Secure HttpOnly" PASS - || row J3 cookie-flags "Set-Cookie refresh" "${fl:-absent}" "Secure HttpOnly" FAIL -
    tok_ok "$TOK_A" || { TOK_A=""; row J3 access-token "login body" "absent or unsafe" present FAIL -; }
  fi
  PWV="$(newpw)" jq -n --arg i "$EMAIL_A" '{identifier:$i, password:$ENV.PWV}' > "$f"; C_BODY="$f"; call J3 login-wrong-password 401 POST /v1/auth/login || true
}
j4() { need J4 wallet-view TOK_A || return 0; C_TOK="$TOK_A"; if call J4 wallet-view 200 GET /v1/wallets/me; then
    [ "$(cents "$(jget .balance)")" = 0 ] && row J4 opening-balance "GET /v1/wallets/me" 200 0.00 PASS - || row J4 opening-balance "GET /v1/wallets/me" 200 0.00 FAIL -; fi; }
amount() { printf '{"amount":%s}\n' "$1" > "$WORK/amt.json"; C_BODY="$WORK/amt.json"; }
j5() {
  need J5 deposit TOK_A || return 0; local k1="pqa-$RID-d1" k2="pqa-$RID-d2" tx1 tx2
  amount 1.00; C_TOK="$TOK_A"; C_IDEM="$k1"; call J5 deposit-min 200 POST /v1/wallets/me/deposits || true; tx1="$(jget .transactionId)"
  amount 10000.00; C_TOK="$TOK_A"; C_IDEM="$k2"; call J5 deposit-max 200 POST /v1/wallets/me/deposits || true
  amount 1.00; C_TOK="$TOK_A"; C_IDEM="$k1"; call J5 deposit-replay 200 POST /v1/wallets/me/deposits || true; tx2="$(jget .transactionId)"
  [ -n "$tx1" ] && [ "$tx1" != null ] && [ "$tx1" = "$tx2" ] && row J5 replay-same-transaction "replay" same same PASS - || row J5 replay-same-transaction "replay" differs same FAIL -
  amount 2.00; C_TOK="$TOK_A"; C_IDEM="$k1"; call J5 deposit-key-conflict 409 POST /v1/wallets/me/deposits || true
  amount 0.99; C_TOK="$TOK_A"; C_IDEM="pqa-$RID-d3"; call J5 deposit-below-min 400 POST /v1/wallets/me/deposits || true
  amount 10000.01; C_TOK="$TOK_A"; C_IDEM="pqa-$RID-d4"; call J5 deposit-above-max 400 POST /v1/wallets/me/deposits || true
  C_TOK="$TOK_A"; call J5 wallet-after-deposits 200 GET /v1/wallets/me || true
  [ "$(cents "$(jget .balance)")" = 1000100 ] && row J5 balance-10001.00 "GET /v1/wallets/me" 200 10001.00 PASS - || row J5 balance-10001.00 "GET /v1/wallets/me" 200 10001.00 FAIL -
}
j6() {
  need J6 withdraw TOK_A || return 0
  amount 1.00; C_TOK="$TOK_A"; C_IDEM="pqa-$RID-w1"; call J6 withdraw-small 200 POST /v1/wallets/me/withdrawals || true
  amount 10000.00; C_TOK="$TOK_A"; C_IDEM="pqa-$RID-w2"; call J6 withdraw-rest 200 POST /v1/wallets/me/withdrawals || true
  amount 1.00; C_TOK="$TOK_A"; C_IDEM="pqa-$RID-w3"; call J6 over-withdraw-refused 422 POST /v1/wallets/me/withdrawals || true
  C_TOK="$TOK_A"; call J6 wallet-unchanged 200 GET /v1/wallets/me || true
  [ "$(cents "$(jget .balance)")" = 0 ] && row J6 balance-0.00 "GET /v1/wallets/me" 200 0.00 PASS - || row J6 balance-0.00 "GET /v1/wallets/me" 200 0.00 FAIL -
  C_TOK="$TOK_A"; call J6 history 200 GET "/v1/wallets/me/transactions?pageSize=100" || true
  local net; net="$(jq -r '[.items[]? | (.amount | tostring | tonumber * 100 | round) * (if .type == "DEPOSIT" then 1 elif .type == "WITHDRAWAL" then -1 else 0 end)] | add // "none"' "$BODY" 2> /dev/null || echo none)"
  [ "$net" = 0 ] && row J6 history-sum-equals-balance "ledger" 0 0 PASS - || row J6 history-sum-equals-balance "ledger" "$net" 0 FAIL -
}
j3_session() { # refresh, logout, then refresh must be refused (needs the cookie jar of j3_login)
  need J3 refresh TOK_A || return 0
  C_JAR=1; call J3 refresh 200 POST /v1/auth/refresh || true
  C_JAR=1; call J3 logout 204 POST /v1/auth/logout || true
  C_JAR=1; call J3 refresh-after-logout 401 POST /v1/auth/refresh || true
}
j7() {
  local f="$WORK/login.json" tok
  # L1: self-exclusion is irreversible, so only on the account THIS run created (register-throwaway returned 201 in this run, a run-scoped name), never on any other account.
  need J7 login-throwaway THROWAWAY_OK || return 0
  PWV="$PW_B" jq -n --arg i "$USER_B" '{identifier:$i, password:$ENV.PWV}' > "$f"; C_BODY="$f"; C_JAR=0
  call J7 login-throwaway 200 POST /v1/auth/login || { need J7 self-exclude NOPE || return 0; }; tok="$(jget .accessToken)"
  tok_ok "$tok" || { row J7 access-token "login body" "absent or unsafe" present FAIL -; return 0; }
  PWV="$PW_B" jq -n '{duration:"SIX_MONTHS", currentPassword:$ENV.PWV}' > "$WORK/se.json"; C_BODY="$WORK/se.json"; C_TOK="$tok"; call J7 self-exclude 201 POST /v1/players/me/self-exclusions || true
  PWV="$PW_B" jq -n --arg i "$USER_B" '{identifier:$i, password:$ENV.PWV}' > "$f"; C_BODY="$f"; call J7 login-refused 403 POST /v1/auth/login || true
  C_TOK="$tok"; call J7 wallet-refused "401|403" GET /v1/wallets/me || true
}
j10() {
  local p
  for p in /v1/v3/api-docs /v1/swagger-ui/index.html /v1/actuator/health; do call J10 "hardening $p" "401|403|404" GET "$p" || true; done
  for p in /v3/api-docs /swagger-ui/index.html /actuator/health; do # not proxied by the frontend: the SPA or an error, never API docs or health JSON
    C_BODY=""; do_curl GET "$p"
    if [ "$CODE" != 200 ] || { [[ "$(hval Content-Type)" != *json* ]] && ! grep -q '"openapi"\|"status" *: *"UP"\|swagger-ui-bundle' "$BODY"; }; then row J10 "frontend $p" "GET $p" "$CODE" "not docs, not health" PASS "$(hval RateLimit-Remaining)"
    else row J10 "frontend $p" "GET $p" "$CODE" "not docs, not health" FAIL "$(hval RateLimit-Remaining)"; fi
  done
}
# record_digests <uat-deploy-record.json>: prints backend_digest= and frontend_digest= from a REAL, triggered deploy record (artifact uat-deploy-record of UAT Deploy).
# A dry-run, partial or unconfirmed record is refused. The record proves what was triggered, not what runs (Proxy).
record_digests() {
  local b f
  jq -e '.kind == "uat-deploy-record" and .status == "triggered" and .dry_run == false' "$1" > /dev/null 2>&1 || die "deploy record is not a real, triggered deploy (dry run, partial or unconfirmed)"
  b="$(jq -r '.release.images.backend // empty | split("@")[1] // empty' "$1")"; f="$(jq -r '.release.images.frontend // empty | split("@")[1] // empty' "$1")"
  validate_digest "$b"; validate_digest "$f"; printf 'backend_digest=%s\nfrontend_digest=%s\n' "$b" "$f"
}
# rec_check <dir>: S4, the downloaded artifact is exactly one regular, non-symlink record.json of at most 64 KB that parses as JSON; anything else dies (never silently "no record").
rec_check() {
  [ -d "${1:-}" ] && [ "$(find "$1" -mindepth 1 | wc -l | tr -d ' ')" = 1 ] && [ -f "$1/record.json" ] && [ ! -L "$1/record.json" ] || die "artifact is not exactly one regular record.json"
  [ "$(wc -c < "$1/record.json" | tr -d ' ')" -le 65536 ] || die "record.json is larger than 64 KB"
  jq -e . "$1/record.json" > /dev/null 2>&1 || die "record.json is not valid JSON"
}
# run_limit: refuse when 6 or more REAL uat-journeys runs on main were created in the last 24 hours. Owner decision 2026-12-23
# (condition RELEASE-GATES-20261223-01): 6 permits up to three baseline + post-deploy verification pairs in 24 hours, still bounded against
# repeated dispatch (security estimate: up to 400 to 550 leftover synthetic accounts a day if dispatched repeatedly). A fixed constant, not an
# input, so it holds even when the helper is bypassed. Real = everything whose run name does not end in "(dry)" (run-name in the
# workflow; a run with an unknown name counts as real) and whose conclusion is not "skipped"; this run is excluded. Needs GH_TOKEN, REPO,
# GITHUB_RUN_ID. Any API error or odd answer dies.
RUNS_MAX_24H=6
# A re-run keeps the run id and the original created_at, so it would not count itself: only attempt 1 may start real journeys (missing, non-numeric, 0 or more than 1 refuses).
# Only real runs call run_limit; a dry-run plan re-run sends nothing, so it is not blocked (the name stays "(dry)").
run_limit() {
  local s since out n
  [ "${GITHUB_RUN_ATTEMPT:-}" = 1 ] || die "run limit: re-run or unknown attempt '${GITHUB_RUN_ATTEMPT:-}' refused, start a new dispatch instead"
  [[ "${GITHUB_RUN_ID:-}" =~ ^[0-9]{1,15}$ && "${REPO:-}" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]] || die "run limit: REPO or GITHUB_RUN_ID missing or malformed"
  s=$(( $(date -u +%s) - 86400 )); since="$(date -u -d "@$s" +%FT%TZ 2> /dev/null || date -u -r "$s" +%FT%TZ)" || die "run limit: cannot compute the 24-hour start"
  out="$(gh api "repos/$REPO/actions/workflows/uat-journeys.yml/runs?branch=main&per_page=100&created=%3E%3D$since")" || die "run limit: API error, refusing (fail closed)"
  n="$(printf '%s' "$out" | jq -er --arg self "$GITHUB_RUN_ID" --arg since "$since" 'if (.workflow_runs | type) == "array" and .total_count <= 100 then [.workflow_runs[] | select((.id | tostring) != $self and .created_at >= $since and .conclusion != "skipped" and ((.display_title // "") | endswith("(dry)") | not))] | length else error("unexpected answer") end' 2> /dev/null)" || die "run limit: unreadable or truncated answer, refusing (fail closed)"
  [[ "$n" =~ ^[0-9]+$ ]] || die "run limit: count is not a number, refusing"
  [ "$n" -lt "$RUNS_MAX_24H" ] || die "run limit: $n real journey runs in the last 24 hours (limit $RUNS_MAX_24H), refusing"
  echo "run limit: $n of $RUNS_MAX_24H real runs in the last 24 hours, ok"
}
# ---- entry ----------------------------------------------------------------------------------------------------------------------------------------------
# journey_run <plan|journeys>: guard first (main, kill switch, expiry), then inputs; plan sends nothing at all.
journey_run() {
  guard
  case "${1:-}" in plan | journeys) ;; *) die "run: unknown mode '${1:-}'" ;; esac
  inputs
  printf 'Target: %s | run %s | sha %s\nPlan: %s\nPacing: at most %s calls per bucket per window, %ss between windows, abort on any 429\n' "$BASE" "$RID" "$GITHUB_SHA" "$PLAN" "$WINDOW_MAX" "$PACE_S"
  if [ "$1" = plan ]; then echo "DONE: plan only (dry run), no request was sent, no account was created"; return 0; fi
  umask 077; WORK="$(mktemp -d "${TMPDIR:-/tmp}/uat-journeys.XXXXXX")"; : > "$WORK/jar"
  EVIDENCE_DIR="${EVIDENCE_DIR:-$PWD/uat-journey-evidence}"; mkdir -p "$EVIDENCE_DIR"; ROWS="$EVIDENCE_DIR/uat-journeys-$RID.rows.tsv"; : > "$ROWS"; STARTED="$(date -u +%FT%TZ)"; STATUS=""; N=0; FAILS=0; REGS=0; THROWAWAY_OK=""; CNT_register=0; CNT_login=0; TOK_A=""
  trap 'evidence; rm -rf "$WORK"' EXIT
  [[ "${SETTLE_S:-0}" =~ ^[0-9]{1,4}$ ]] && [ "${SETTLE_S:-0}" != 0 ] && { echo "settle: waiting ${SETTLE_S}s after a deploy"; sleep "$SETTLE_S"; }
  PW_A="$(newpw)"; PW_B="$(newpw)"
  [ "${GITHUB_ACTIONS:-}" != true ] || { echo "::add-mask::$PW_A" >&2; echo "::add-mask::$PW_B" >&2; } # stderr: never through the tee into GITHUB_STEP_SUMMARY
  USER_A="pqa${RID}a"; EMAIL_A="pqa${RID}a@example.invalid"; USER_B="pqa${RID}b"; EMAIL_B="pqa${RID}b@example.invalid"
  j1; j2; j3_login; j4; j5; j6; j3_session; j7; j10
  if [ "$FAILS" = 0 ]; then STATUS="PASS"; echo "DONE: all journeys passed (see Not covered)"; echo "Nothing needed from you."
  else STATUS="FAIL ($FAILS)"; echo "WAITING ON YOU: $FAILS journey step(s) failed or were skipped"; echo "Action: read the evidence rows marked FAIL or SKIP | Where: run summary and artifact | Paste: nothing"; fi
  evidence; cat "$EVIDENCE_DIR/uat-journeys-$RID.md"; printf '\nNot covered: %s.\n' "$NOT_COVERED"
  [ "$FAILS" = 0 ]
}
if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  case "${1:-}" in
    run) shift; journey_run "${1:-}" | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"; exit "${PIPESTATUS[0]}" ;;
    run_limit) run_limit ;;
    rec_check) rec_check "${2:-}" ;;
    record_digests) record_digests "${2:-/nonexistent}" ;;
    *) die "usage: uat-journeys.sh run <plan|journeys> | run_limit | rec_check <dir> | record_digests <record.json>" ;;
  esac
fi
