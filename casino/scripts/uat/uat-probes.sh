#!/usr/bin/env bash
# uat-probes (ai-task-board#240; ADR-008 s4.3 to s4.6): client-IP probes P1, P2, P3 from GitHub-hosted runners instead of an owner network. Credential-free, no write,
# never rolls back. P1/P3 compare two runners with different egress IPs on one rate-limit bucket; P2 sends a forged X-Forwarded-For to the backend direct URL.
# Reuses die/guard/validate_base_url/req/hval from uat-smoke.sh. Decision logic is tested offline by uat-probes.test.sh with a stub curl. Bash 3.2 compatible.
set -euo pipefail
export LC_ALL=C
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=uat-smoke.sh
. "$HERE/uat-smoke.sh"
BACKEND_PATTERN='^casino-uat-backend(-[a-z0-9]{1,8})?\.onrender\.com$'
EGRESS_URL="https://api.ipify.org"
PROBE_CALLS=3 # calls per runner per target; separate buckets show 3 draws in total, one shared bucket shows 6
MAX_SPAN_S=40 # all P1/P3 calls of both runners must fall inside this many seconds, well inside the 60 s window, or a window reset would look like separate buckets
# validate_backend_url <url>: same shape rules as the frontend, backend allow-list, optional exact pin UAT_BACKEND_HOST. Prints the origin.
validate_backend_url() {
  local u="${1:-}" host
  [[ "$u" =~ ^[[:graph:]]*$ ]] || die "backend_url must be plain printable ASCII"
  [[ "$u" =~ ^https://([^/?#@:]+)/?$ ]] || die "backend_url must be https://<host> with no userinfo, port, path, query or fragment"
  host="${BASH_REMATCH[1]}"
  [[ "$host" =~ $BACKEND_PATTERN ]] || die "backend_url host is not on the UAT backend allow-list (casino/docs/uat-smoke.md)"
  [ -z "${UAT_BACKEND_HOST:-}" ] || [ "$host" = "$UAT_BACKEND_HOST" ] || die "backend_url host is not the pinned UAT_BACKEND_HOST"
  echo "https://$host"
}
# egress: prints "<key> <masked>". key is a 16-hex run-salted hash for comparing two runners; the raw address is never printed or stored (the repository is public).
# Anything unexpected (no answer, not an address) gives "unknown unknown", which classify() treats as inconclusive.
egress() {
  local ip mask key
  ip="$(curl -sS --proto '=https' --tlsv1.2 --max-time 10 --max-filesize 100 "$EGRESS_URL" 2> /dev/null | tr -d '\r\n ')" || ip=""
  if [[ "$ip" =~ ^([0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3})\.[0-9]{1,3}$ ]]; then mask="${BASH_REMATCH[1]}.x"
  elif [[ "$ip" =~ ^([0-9a-fA-F]{1,4}:[0-9a-fA-F]{0,4}:[0-9a-fA-F:]*)$ ]]; then mask="$(printf '%s' "$ip" | cut -d: -f1-3):x"
  else echo "unknown unknown"; return 0; fi
  key="$(printf '%s:%s' "${GITHUB_RUN_ID:-local}" "$ip" | { sha256sum 2> /dev/null || shasum -a 256; } | cut -c1-16)"
  echo "$key $mask"
}
# draw <base>: PROBE_CALLS refresh calls (no cookie, so the per-IP limit at check step 1 runs and no session is touched). Prints "ok limit min t_first t_last".
draw() {
  local i rem lim cur min="" ok=1 t0 t1
  BASE="$1"; lim=""; t0="$(date +%s)"
  for i in $(seq 1 "$PROBE_CALLS"); do
    req POST /v1/auth/refresh -H "Origin: $FE" -H 'X-Casino-Client: web' -H 'Content-Length: 0'
    rem="$(hval RateLimit-Remaining)"; cur="$(hval RateLimit-Limit)"
    if [ "$CODE" = 429 ] || ! [[ "$rem" =~ ^[0-9]+$ && "$cur" =~ ^[0-9]+$ ]]; then ok=0; continue; fi
    lim="$cur"; if [ -z "$min" ] || (( rem < min )); then min="$rem"; fi
  done
  t1="$(date +%s)"; echo "$ok ${lim:-x} ${min:-x} $t0 $t1"
}
setup() { WORK="$(mktemp -d "${TMPDIR:-/tmp}/uat-probes.XXXXXX")"; trap 'rm -rf "$WORK"' EXIT; N=0; FAILS=0; BYPASS=0; : > "$WORK/rows"; }
# urls: validate both inputs, set FE (frontend origin, also the Origin header) and BE (backend origin).
urls() { FE="$(validate_base_url "$FRONTEND_URL")"; BE="$(validate_backend_url "$BACKEND_URL")"; }
# plan: validate the inputs and publish the common start time (both runners wait for it so their calls land in one window).
plan() { urls; echo "start_at=$(( $(date +%s) + 90 ))" >> "${GITHUB_OUTPUT:-/dev/null}"; echo "Targets accepted: frontend $FE, backend $BE"; }
# sample <A|B>: this runner's egress, then the direct (P1) and frontend (P3) draws. Output "result" is one comma-separated line for compare.
sample() {
  local s="${START_AT:-0}" e d f
  [[ "$s" =~ ^[0-9]+$ ]] || die "START_AT is not an epoch"
  (( s - $(date +%s) <= 300 )) || die "START_AT is more than 300 s away"
  urls; setup
  e="$(egress)"; while (( $(date +%s) < s )); do sleep "${SMOKE_SLEEP:-1}"; done
  d="$(draw "$BE")"; f="$(draw "$FE")"
  echo "Runner $1: egress ${e#* } (masked; hashed for comparison only), calls made: $((PROBE_CALLS * 2))"
  echo "result=${e%% *},${e#* },${d// /,},${f// /,}" >> "${GITHUB_OUTPUT:-/dev/null}"
}
# classify <key_a> <key_b> <ok_a> <lim_a> <min_a> <t0_a> <t1_a> <ok_b> <lim_b> <min_b> <t0_b> <t1_b>: SHARED | SEPARATE | INCONCLUSIVE <reason>.
# Only distinct egress IPs, successful calls and one window can prove anything: same egress IP, a failed or 429 call, mismatched limits, a window longer than
# MAX_SPAN_S or an unexpected total draw (other traffic) are INCONCLUSIVE, never a pass.
classify() {
  local ka="$1" kb="$2" f lo hi comb n="$PROBE_CALLS"
  [[ "$ka" =~ ^[0-9a-f]{16}$ && "$kb" =~ ^[0-9a-f]{16}$ ]] || { echo "INCONCLUSIVE the egress IP of a runner could not be read"; return; }
  [ "$ka" != "$kb" ] || { echo "INCONCLUSIVE both runners have one egress IP, so this run cannot tell two networks apart (not a pass); re-run for new runners"; return; }
  [ "$3" = 1 ] && [ "${8}" = 1 ] || { echo "INCONCLUSIVE a call failed, was rate limited (429) or had no numeric RateLimit header"; return; }
  for f in "$4" "$5" "$6" "$7" "${9}" "${10}" "${11}" "${12}"; do [[ "$f" =~ ^[0-9]+$ ]] || { echo "INCONCLUSIVE a result field is missing or malformed"; return; }; done
  [ "$4" = "${9}" ] || { echo "INCONCLUSIVE the two runners saw different RateLimit-Limit values"; return; }
  lo=$(( $6 < ${11} ? $6 : ${11} )); hi=$(( $7 > ${12} ? $7 : ${12} ))
  (( hi - lo <= MAX_SPAN_S )) || { echo "INCONCLUSIVE the calls spanned $((hi - lo)) s (over $MAX_SPAN_S s), so a window reset could look like separate buckets"; return; }
  comb=$(( $4 - ($5 < ${10} ? $5 : ${10}) ))
  if (( comb == 2 * n )); then echo "SHARED the two runners drew $comb from one bucket"
  elif (( comb == n )); then echo "SEPARATE each runner saw only its own $n draws"
  else echo "INCONCLUSIVE $comb draws seen where $n (separate) or $((2 * n)) (shared) were expected: other traffic or a window reset"; fi
}
prow() { printf '| %s | %s | %s |\n' "$1" "$2" "$(san "$3")"; }
# compare: A_RESULT and B_RESULT from the sample jobs. P1 fails only on SHARED; P3 is informational and never fails; everything else is a ::warning.
compare() {
  local ka ma doa dla dma d0a d1a foa fla fma f0a f1a kb mb dob dlb dmb d0b d1b fob flb fmb f0b f1b v r out rc=0
  IFS=, read -r ka ma doa dla dma d0a d1a foa fla fma f0a f1a <<< "${A_RESULT:-}"; IFS=, read -r kb mb dob dlb dmb d0b d1b fob flb fmb f0b f1b <<< "${B_RESULT:-}"
  printf '| Result | Probe | Detail |\n| --- | --- | --- |\n'
  v="$(classify "${ka:-}" "${kb:-}" "${doa:-}" "${dla:-}" "${dma:-}" "${d0a:-}" "${d1a:-}" "${dob:-}" "${dlb:-}" "${dmb:-}" "${d0b:-}" "${d1b:-}")"; r="${v%% *}"; out="${v#* }"
  case "$r" in
    SEPARATE) prow PASS "P1 backend direct, two networks" "$out" ;;
    SHARED) prow FAIL "P1 backend direct, two networks" "$out"; echo "::error title=P1 shared bucket::two egress IPs drew from one bucket on the direct URL; the premise of ADR-008 B is false, STOP and report to the owner"; rc=1 ;;
    *) prow INCONCLUSIVE "P1 backend direct, two networks" "$out"; echo "::warning title=P1 inconclusive::$out. This is not a pass." ;;
  esac
  v="$(classify "${ka:-}" "${kb:-}" "${foa:-}" "${fla:-}" "${fma:-}" "${f0a:-}" "${f1a:-}" "${fob:-}" "${flb:-}" "${fmb:-}" "${f0b:-}" "${f1b:-}")"; r="${v%% *}"; out="${v#* }"
  case "$r" in
    SHARED) prow INFO "P3 frontend path, two networks" "$out (one shared bucket, as modelled)" ;;
    SEPARATE) prow INFO "P3 frontend path, two networks" "$out"; echo "::warning title=P3 open item 1::separate buckets on the frontend path; ADR-008 s11 item 1 needs an owner decision" ;;
    *) prow INCONCLUSIVE "P3 frontend path, two networks" "$out"; echo "::warning title=P3 inconclusive::$out" ;;
  esac
  printf '\nRunner egress (masked): A %s, B %s\nRollback is never automatic (ADR-008 s6); only the owner approves it.\n' "${ma:-unknown}" "${mb:-unknown}"
  echo "Limits: GitHub-hosted runners sit in shared cloud ranges; a pass needs two distinct egress IPs. INCONCLUSIVE is not a pass: re-run, or use the owner's two networks."
  return "$rc"
}
# p2: forged X-Forwarded-For on the backend direct URL must not mint a bucket: RateLimit-Remaining must fall on every call. Fails only on a proven bypass.
p2() {
  local i prev="" cur lim
  urls; setup; BASE="$BE"
  for i in 0 1 2 3 4; do
    if [ "$i" = 0 ]; then req POST /v1/auth/refresh -H "Origin: $FE" -H 'X-Casino-Client: web' -H 'Content-Length: 0'
    else req POST /v1/auth/refresh -H "Origin: $FE" -H 'X-Casino-Client: web' -H 'Content-Length: 0' -H "X-Forwarded-For: 203.0.113.$((i * 10))"; fi
    cur="$(hval RateLimit-Remaining)"; lim="$(hval RateLimit-Limit)"
    if ! [[ "$cur" =~ ^[0-9]+$ ]]; then expect "P2 call $i" 1 "$(hc), no numeric RateLimit-Remaining"; continue; fi
    if [ "$i" = 0 ] && [ "$lim" != "$EXPECT_REFRESH_LIMIT" ]; then expect "P2 skipped" 1 "baseline RateLimit-Limit '${lim:-absent}' is not $EXPECT_REFRESH_LIMIT (60 per minute limit not deployed)"; break; fi
    if [ -z "$prev" ]; then expect "P2 baseline" 0 "remaining $cur"
    elif (( cur < prev )); then expect "P2 forged value $i, same bucket" 0 "remaining $prev to $cur"
    else BYPASS=1; expect "P2 forged value $i, same bucket" 1 "remaining $prev to $cur (new bucket, or window reset)"; fi
    prev="$cur"
  done
  printf '| Result | Check | Detail |\n| --- | --- | --- |\n'; cat "$WORK/rows"
  if [ "$BYPASS" != 0 ]; then
    echo "::error title=P2 limiter bypass::a forged X-Forwarded-For did not draw down the same bucket on the backend direct URL; High (ADR-008 s4.5): UAT must not open. Re-run once first (a window reset looks the same)"; return 1
  elif [ "$FAILS" != 0 ]; then echo "::warning title=P2 inconclusive::a call failed or the 60 per minute limit is not deployed; this is not evidence of a bypass and not a pass"
  else echo "DONE: P2 passed (documentation-range addresses only, 5 calls)"; fi
}
# run <plan|sample A|sample B|compare|p2>: guard first (main, kill switch, expiry); output streams to the log and the step summary.
run() {
  guard
  case "${1:-}" in plan | compare | p2) ;; sample) [[ "${2:-}" =~ ^[AB]$ ]] || die "run sample: expected A or B" ;; *) die "run: unknown probe '${1:-}'" ;; esac
  ( "$@" ) | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
}
if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  case "${1:-}" in run) "$@" ;; *) die "usage: uat-probes.sh run <plan|sample A|sample B|compare|p2>" ;; esac
fi
