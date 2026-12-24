#!/usr/bin/env bash
# Offline tests V1-V8 for casino/scripts/uat/uat-dispatch.sh (ai-task-board#276). No network, no real key, no GitHub token.
# The helper is copied into a throw-away config directory with a throw-away RSA key, and ONLY its two tool-path lines (CURL=, OPENSSL=) are
# replaced by recording wrappers (a diff check proves nothing else differs). Run: bash casino/scripts/uat/uat-dispatch.test.sh
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
SRC="$ROOT/casino/scripts/uat/uat-dispatch.sh"
T="$(mktemp -d "${TMPDIR:-/tmp}/uat-dispatch-test.XXXXXX")"; trap 'chmod -R u+rwx "$T" 2>/dev/null || true; rm -rf "$T"' EXIT
FAILS=0
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; FAILS=$((FAILS + 1)); }
ok() { if [ "$1" = 0 ]; then pass "$2"; else fail "$2"; fi; }

REAL_OPENSSL=/usr/bin/openssl
CFG="$T/cfg"; BIN="$CFG/bin"; FAKE="$T/fake"; REC="$T/rec"; TMPD="$T/tmpdir"
mkdir -p "$BIN" "$FAKE" "$REC" "$TMPD"; chmod 700 "$CFG" "$BIN"
"$REAL_OPENSSL" genrsa -out "$CFG/app.pem" 2048 >/dev/null 2>&1
chmod 400 "$CFG/app.pem"
"$REAL_OPENSSL" rsa -in "$CFG/app.pem" -pubout -out "$T/pub.pem" >/dev/null 2>&1
printf 'APP_ID=4242\nINSTALLATION_ID=777\n' > "$CFG/ids"; chmod 600 "$CFG/ids"
# A distinctive slice of the key body: it must appear in no argv, env, output or record.
KEYCHUNK="$(sed -n '3p' "$CFG/app.pem" | tr -d '\r\n')"; [ "${#KEYCHUNK}" -ge 40 ] || { echo "test setup: key chunk too short" >&2; exit 1; }

# Recording wrappers. They never print a secret; they write argv and env to $FAKE_REC so the test can search them.
cat > "$FAKE/openssl" <<'EOF'
#!/bin/bash
# pid-named: the sign and base64 steps of one pipeline run concurrently
{ printf 'ARGV\n'; printf '%s\n' "$@"; printf 'ENV\n'; env; } > "$FAKE_REC/openssl.$$"
exec /usr/bin/openssl "$@"
EOF
cat > "$FAKE/curl" <<'EOF'
#!/bin/bash
n="$(ls "$FAKE_REC" | grep '^curl\.[0-9]*$' | wc -l | tr -d ' ')"
n=$((n + 1))
{ printf 'ARGV\n'; printf '%s\n' "$@"; printf 'ENV\n'; env; } > "$FAKE_REC/curl.$n"
cat > "$FAKE_REC/curl.$n.stdin"
ls -A "$TMPDIR" > "$FAKE_REC/curl.$n.tmpdir"
url=""; for a in "$@"; do case "$a" in https://*) url="$a" ;; esac; done
case "$url" in
  */access_tokens)
    case "${FAKE_MODE:-ok}" in
      tok403) printf '{"message":"LEAKMARK ghs_LEAKLEAKLEAKLEAKLEAKLEAK BEGIN RSA"}\n403'; exit 0 ;;
      tok401) printf '{"message":"LEAKMARK"}\n401'; exit 0 ;;
      tok404) printf '{"message":"LEAKMARK"}\n404'; exit 0 ;;
      wide)   perms='"actions":"write","contents":"write"'; sel=selected; repos='"full_name":"gnovoab/online-casino"' ;;
      noactions) perms='"metadata":"read"'; sel=selected; repos='"full_name":"gnovoab/online-casino"' ;;
      allrepos) perms='"actions":"write"'; sel=all; repos='"full_name":"gnovoab/online-casino"' ;;
      tworepos) perms='"actions":"write"'; sel=selected; repos='"full_name":"gnovoab/online-casino"},{"full_name":"gnovoab/other"' ;;
      otherrepo) perms='"actions":"write"'; sel=selected; repos='"full_name":"gnovoab/other"' ;;
      *)      perms='"actions":"write","metadata":"read"'; sel=selected; repos='"full_name":"gnovoab/online-casino"' ;;
    esac
    printf '{ "token": "ghs_FAKEFAKEFAKEFAKEFAKEFAKEFAKE0123", "expires_at": "2099-01-01T00:00:00Z", "permissions": { %s }, "repository_selection": "%s", "repositories": [ { %s } ] }\n201' "$perms" "$sel" "$repos" ;;
  */dispatches)
    case "${FAKE_MODE:-ok}" in
      d403) printf '{"message":"LEAKMARK Resource not accessible by integration"}\n403' ;;
      d404) printf '{"message":"LEAKMARK Not Found"}\n404' ;;
      d422) printf '{"message":"LEAKMARK Workflow does not have workflow_dispatch trigger"}\n422' ;;
      d500) printf 'LEAKMARK\n500' ;;
      *)    printf '\n204' ;;
    esac ;;
  *) printf '\n000' ;;
esac
EOF
chmod 755 "$FAKE/openssl" "$FAKE/curl"

# The helper under test: a copy whose CURL= and OPENSSL= lines point at the wrappers, installed read-only like production (0500).
H="$BIN/uat-dispatch.sh"
sed -e "s|^CURL=.*|CURL=$FAKE/curl|" -e "s|^OPENSSL=.*|OPENSSL=$FAKE/openssl|" "$SRC" > "$H"; chmod 500 "$H"
changed="$(diff "$SRC" "$H" | grep -c '^>' || true)"
[ "$changed" = 2 ] && pass "V0 test copy differs from the real helper in exactly the two tool-path lines" || fail "V0 test copy differs in $changed lines, expected 2"

URL='https://casino-uat-frontend.onrender.com'
OUT="$T/out"; ERR="$T/err"; CODE=0
run() { rm -f "$REC"/*; : > "$OUT"; : > "$ERR"; CODE=0
  env FAKE_REC="$REC" TMPDIR="$TMPD" FAKE_MODE="${MODE:-ok}" "$H" "$@" > "$OUT" 2> "$ERR" || CODE=$?; }
ncalls() { ls "$REC" | grep -c "^$1\.[0-9]*\$" || true; }
leak_scan() { # <label>: nothing secret-looking in stdout, stderr, argv records or env records
  local f="$1" bad=0
  for pat in 'ghs_' 'eyJ' 'BEGIN' 'LEAKMARK' 'Bearer' "$KEYCHUNK"; do
    if grep -qF -- "$pat" "$OUT" "$ERR" 2>/dev/null; then bad=1; echo "  leak of $pat in output" >&2; fi
  done
  for r in "$REC"/curl.[0-9] "$REC"/openssl.[0-9]*; do [ -f "$r" ] || continue
    for pat in 'ghs_' 'eyJ' 'BEGIN' "$KEYCHUNK"; do
      if grep -qF -- "$pat" "$r"; then bad=1; echo "  leak of $pat in $(basename "$r") (argv or env)" >&2; fi
    done
  done
  ok "$bad" "$f"
}

# ---- V1 positive ----------------------------------------------------------------------------------------------------------------------
MODE=ok run uat-smoke.yml main "base_url=$URL" dry_run=true
{ [ "$CODE" = 0 ] && [ "$(cat "$OUT")" = $'HTTP 204\nhttps://github.com/gnovoab/online-casino/actions/workflows/uat-smoke.yml' ] && [ ! -s "$ERR" ]; } && pass "V1 allowed workflow, main, valid inputs: exit 0, stdout is the status and the runs URL only" || fail "V1 positive (exit $CODE, out: $(cat "$OUT"), err: $(cat "$ERR"))"
[ "$(ncalls curl)" = 2 ] && pass "V1 exactly two API calls" || fail "V1 call count $(ncalls curl)"
grep -qxF 'https://api.github.com/app/installations/777/access_tokens' "$REC/curl.1" && grep -qxF 'https://api.github.com/repos/gnovoab/online-casino/actions/workflows/uat-smoke.yml/dispatches' "$REC/curl.2" && pass "V1 endpoints are the token exchange then the dispatch of uat-smoke.yml" || fail "V1 endpoints"
grep -qxF '{"ref":"main","inputs":{"base_url":"https://casino-uat-frontend.onrender.com","dry_run":"true"}}' "$REC/curl.2" && pass "V1 dispatch body: ref main, validated inputs" || fail "V1 dispatch body"
# JWT: RS256 signature verifies with the public key, iss is the App ID, lifetime (iat to exp) is at most 10 minutes.
jwt="$(sed -n 's/^Authorization: Bearer //p' "$REC/curl.1.stdin")"
d64() { local s="${1//-/+}"; s="${s//_//}"; while [ $(( ${#s} % 4 )) != 0 ]; do s="$s="; done; printf '%s' "$s" | "$REAL_OPENSSL" base64 -d -A; }
jh="${jwt%%.*}"; rest="${jwt#*.}"; jp="${rest%%.*}"; js="${rest#*.}"
d64 "$js" > "$T/sig.bin"
printf '%s' "$jh.$jp" | "$REAL_OPENSSL" dgst -sha256 -verify "$T/pub.pem" -signature "$T/sig.bin" >/dev/null 2>&1 && pass "V1 JWT signature verifies (RS256)" || fail "V1 JWT signature"
payload="$(d64 "$jp")"; iat="$(printf '%s' "$payload" | sed -n 's/.*"iat":\([0-9]*\).*/\1/p')"; exp="$(printf '%s' "$payload" | sed -n 's/.*"exp":\([0-9]*\).*/\1/p')"
{ [ -n "$iat" ] && [ -n "$exp" ] && [ $((exp - iat)) -le 600 ] && [ $((exp - iat)) -gt 0 ] && printf '%s' "$payload" | grep -q '"iss":4242'; } && pass "V1 JWT iss=App ID, lifetime $((exp - iat)) s (max 600)" || fail "V1 JWT claims: $payload"
printf '%s' "$(d64 "$jh")" | grep -qx '{"alg":"RS256","typ":"JWT"}' && pass "V1 JWT header RS256" || fail "V1 JWT header"
grep -qxF 'Authorization: Bearer ghs_FAKEFAKEFAKEFAKEFAKEFAKEFAKE0123' "$REC/curl.2.stdin" && pass "V1 dispatch carries the installation token on stdin" || fail "V1 token on stdin"
MODE=ok run uat-smoke.yml main "base_url=$URL" dry_run=false run_ip_probe=true
grep -qxF '{"ref":"main","inputs":{"base_url":"https://casino-uat-frontend.onrender.com","dry_run":"false","run_ip_probe":"true"}}' "$REC/curl.2" && [ "$CODE" = 0 ] && pass "V1 optional run_ip_probe passes through" || fail "V1 run_ip_probe"
MODE=ok run uat-smoke.yml main "base_url=https://casino-uat-frontend-ab12.onrender.com" dry_run=true
[ "$CODE" = 0 ] && pass "V1 suffixed frontend host accepted" || fail "V1 suffixed host"

refused() { # <label> <args...>: exit 2, nothing called
  local label="$1"; shift; run "$@"
  if [ "$CODE" = 2 ] && [ "$(ncalls curl)" = 0 ] && [ "$(ncalls openssl)" = 0 ] && [ ! -s "$OUT" ] && [ "$(wc -l < "$ERR" | tr -d ' ')" = 1 ]; then pass "$label"; else fail "$label (exit $CODE, curl $(ncalls curl), openssl $(ncalls openssl), err: $(cat "$ERR"))"; fi
}
GOOD=("base_url=$URL" dry_run=true)
# ---- J: uat-journeys.yml (second allow-listed workflow) ---------------------------------------------------------------------------------
D1="sha256:$(printf 'a%.0s' $(seq 64))"; D2="sha256:$(printf '0123456789abcdef%.0s' 1 2 3 4)"; PV='uat-deploy-record of run 123'
JG=("base_url=$URL" dry_run=true "backend_digest=$D1" "frontend_digest=$D2" "digest_provenance=$PV")
MODE=ok run uat-journeys.yml main "${JG[@]}"
{ [ "$CODE" = 0 ] && [ "$(cat "$OUT")" = $'HTTP 204\nhttps://github.com/gnovoab/online-casino/actions/workflows/uat-journeys.yml' ] && [ ! -s "$ERR" ]; } && pass "J1 journeys accepted: status and runs URL only" || fail "J1 (exit $CODE, out: $(cat "$OUT"), err: $(cat "$ERR"))"
grep -qxF 'https://api.github.com/repos/gnovoab/online-casino/actions/workflows/uat-journeys.yml/dispatches' "$REC/curl.2" && pass "J1 dispatch endpoint is uat-journeys.yml" || fail "J1 endpoint"
grep -qxF "{\"ref\":\"main\",\"inputs\":{\"base_url\":\"$URL\",\"dry_run\":\"true\",\"backend_digest\":\"$D1\",\"frontend_digest\":\"$D2\",\"digest_provenance\":\"$PV\"}}" "$REC/curl.2" && pass "J1 dispatch body carries the five validated inputs" || fail "J1 body"
leak_scan "J1 no secret in output, argv or env"
refused "J2 journeys without dry_run refused" uat-journeys.yml main "base_url=$URL" "backend_digest=$D1" "frontend_digest=$D2" "digest_provenance=$PV"
refused "J2 journeys without backend_digest refused" uat-journeys.yml main "base_url=$URL" dry_run=true "frontend_digest=$D2" "digest_provenance=$PV"
refused "J2 journeys without frontend_digest refused" uat-journeys.yml main "base_url=$URL" dry_run=true "backend_digest=$D1" "digest_provenance=$PV"
refused "J2 journeys without provenance refused" uat-journeys.yml main "base_url=$URL" dry_run=true "backend_digest=$D1" "frontend_digest=$D2"
refused "J2 journeys without base_url refused" uat-journeys.yml main dry_run=true "backend_digest=$D1" "frontend_digest=$D2" "digest_provenance=$PV"
refused "J3 journeys ref feature/x refused" uat-journeys.yml feature/x "${JG[@]}"
refused "J3 journeys ref refs/heads/main refused" uat-journeys.yml refs/heads/main "${JG[@]}"
refused "J4 journeys force_rotate refused" uat-journeys.yml main "${JG[@]}" force_rotate=false
refused "J4 journeys run_ip_probe refused (smoke only)" uat-journeys.yml main "${JG[@]}" run_ip_probe=true
refused "J4 smoke with a digest input refused (journeys only)" uat-smoke.yml main "${GOOD[@]}" "backend_digest=$D1"
refused "J4 journeys duplicate digest refused" uat-journeys.yml main "${JG[@]}" "backend_digest=$D1"
refused "J4 journeys dry_run=maybe refused" uat-journeys.yml main "base_url=$URL" dry_run=maybe "backend_digest=$D1" "frontend_digest=$D2" "digest_provenance=$PV"
refused "J4 journeys bad base_url refused" uat-journeys.yml main "base_url=https://evil.onrender.com" dry_run=true "backend_digest=$D1" "frontend_digest=$D2" "digest_provenance=$PV"
for d in 'sha256:abc' "sha256:${D1#sha256:}0" "sha256:$(printf 'A%.0s' $(seq 64))" "sha1:${D1#sha256:}" "${D1#sha256:}" "$D1 " "$D1\"}" ''; do
  refused "J5 backend_digest '${d:0:20}...' refused" uat-journeys.yml main "base_url=$URL" dry_run=true "backend_digest=$d" "frontend_digest=$D2" "digest_provenance=$PV"
  refused "J5 frontend_digest '${d:0:20}...' refused" uat-journeys.yml main "base_url=$URL" dry_run=true "backend_digest=$D1" "frontend_digest=$d" "digest_provenance=$PV"
done
for pv in 'say "hi"' 'back\slash' $'two\nlines' 'tab	x' "$(printf 'x%.0s' $(seq 201))" '' '{"a":1}' 'cafÃ©'; do
  refused "J6 provenance '${pv:0:12}' refused" uat-journeys.yml main "base_url=$URL" dry_run=true "backend_digest=$D1" "frontend_digest=$D2" "digest_provenance=$pv"
done
for m in tok403 wide d403 d422; do MODE=$m run uat-journeys.yml main "${JG[@]}"; leak_scan "J7 journeys mode $m: no secret or body echoed"; done

# ---- V2 wrong workflow: refused before any key use or network call ---------------------------------------------------------------------
for wf in uat-journeys.yml.bak uat-journeys.yaml uat-journeys casino-ci.yml uat-deploy.yml uat-rollback.yml uat-release.yml uat-provision.yml uat-setup-check.yml football-ci.yml ../x.yml uat-smoke.yml/../x.yml .github/workflows/uat-smoke.yml UAT-SMOKE.YML 'uat-smoke.yml ' ''; do
  refused "V2 workflow '$wf' refused" "$wf" main "${GOOD[@]}"
done
refused "V2 no arguments refused"
refused "V2 one argument refused" uat-smoke.yml

# ---- V3 wrong ref ----------------------------------------------------------------------------------------------------------------------
for r in feature/x v1.0.0 0123456789abcdef0123456789abcdef01234567 refs/heads/main MAIN 'main ' master HEAD ''; do
  refused "V3 ref '$r' refused" uat-smoke.yml "$r" "${GOOD[@]}"
done

# ---- V4 force_rotate, unknown inputs and invalid values --------------------------------------------------------------------------------
refused "V4 force_rotate=true refused" uat-smoke.yml main "${GOOD[@]}" force_rotate=true
refused "V4 force_rotate=false refused too" uat-smoke.yml main "${GOOD[@]}" force_rotate=false
refused "V4 unknown input refused" uat-smoke.yml main "${GOOD[@]}" backend_digest=sha256:0
refused "V4 input without = refused" uat-smoke.yml main "${GOOD[@]}" dry_run
refused "V4 dry_run=maybe refused" uat-smoke.yml main "base_url=$URL" dry_run=maybe
refused "V4 dry_run=TRUE refused" uat-smoke.yml main "base_url=$URL" dry_run=TRUE
refused "V4 missing dry_run refused (never rely on the default)" uat-smoke.yml main "base_url=$URL"
refused "V4 missing base_url refused" uat-smoke.yml main dry_run=true
refused "V4 duplicate dry_run refused" uat-smoke.yml main "${GOOD[@]}" dry_run=false
refused "V4 duplicate base_url refused" uat-smoke.yml main "${GOOD[@]}" "base_url=$URL"
refused "V4 run_ip_probe=yes refused" uat-smoke.yml main "${GOOD[@]}" run_ip_probe=yes
for u in 'http://casino-uat-frontend.onrender.com' 'https://evil.onrender.com' 'https://casino-uat-frontend.onrender.com.evil.com' 'https://user@casino-uat-frontend.onrender.com' \
         'https://casino-uat-frontend.onrender.com:8443' 'https://casino-uat-frontend.onrender.com/path' 'https://casino-uat-frontend.onrender.com/' 'https://casino-uat-frontend.onrender.com?x=1' \
         'https://casino-uat-frontend.onrender.com"}' $'https://casino-uat-frontend.onrender.com\n' 'https://casino-uat-frontend-.onrender.com' 'https://casino-uat-frontend-toolongsuffix.onrender.com' ''; do
  refused "V4 base_url '${u//$'\n'/\\n}' refused" uat-smoke.yml main "base_url=$u" dry_run=true
done

# ---- V5 no secret in any output, success or failure ------------------------------------------------------------------------------------
for m in ok tok403 tok401 tok404 wide noactions allrepos tworepos otherrepo d403 d404 d422 d500; do
  MODE=$m run uat-smoke.yml main "${GOOD[@]}"; leak_scan "V5 mode $m: no token, JWT, key text or response body in stdout, stderr, argv or env"
done

# ---- V6 key and token hygiene ----------------------------------------------------------------------------------------------------------
MODE=ok run uat-smoke.yml main "${GOOD[@]}"
for n in 1 2; do grep -qxF -- '-H' "$REC/curl.$n" && grep -qxF -- '@-' "$REC/curl.$n" && ok 0 "V6 curl call $n takes the Authorization header from stdin (-H @-)" || fail "V6 curl call $n header source"; done
for n in 1 2; do [ ! -s "$REC/curl.$n.tmpdir" ] && ok 0 "V6 no file exists in TMPDIR during curl call $n (no header file to leave behind, also on SIGINT/SIGTERM)" || fail "V6 TMPDIR not empty during call $n: $(cat "$REC/curl.$n.tmpdir")"; done
[ -z "$(ls -A "$TMPD")" ] && pass "V6 TMPDIR empty after the run" || fail "V6 TMPDIR not empty after the run"
leak_scan "V6 key bytes, JWT and token absent from every argv and env record"
grep -qxF "$(cd "$CFG" && pwd -P)/app.pem" "$REC"/openssl.[0-9]* && pass "V6 the key is passed to openssl as a path only" || fail "V6 key path argument"
if grep -v '^[[:space:]]*#' "$SRC" | grep -qE '^set -[a-z]*x|xtrace|\beval\b|\bjq\b|\bsource |^\. '; then fail "V6 forbidden construct in the helper"; else pass "V6 no set -x, eval, jq or sourcing in the helper"; fi
grep -q 'excludedCommands\|dangerouslyDisableSandbox' "$SRC" && fail "V6 helper mentions sandbox bypass" || pass "V6 helper has no sandbox switches"
# Fail-closed local checks (no network call, no signing).
tamper() { # <label> <command to break something> <command to restore>
  eval "$2"; MODE=ok run uat-smoke.yml main "${GOOD[@]}"
  if [ "$CODE" = 1 ] && [ "$(ncalls curl)" = 0 ] && [ "$(ncalls openssl)" = 0 ]; then pass "$1"; else fail "$1 (exit $CODE, curl $(ncalls curl), openssl $(ncalls openssl))"; fi
  eval "$3"
}
tamper "V6 key mode 644 refused" 'chmod 644 "$CFG/app.pem"' 'chmod 400 "$CFG/app.pem"'
tamper "V6 key mode 640 refused" 'chmod 640 "$CFG/app.pem"' 'chmod 400 "$CFG/app.pem"'
tamper "V6 key directory mode 755 refused" 'chmod 755 "$CFG"' 'chmod 700 "$CFG"'
tamper "V6 key symlink refused" 'mv "$CFG/app.pem" "$T/real.pem"; ln -s "$T/real.pem" "$CFG/app.pem"' 'rm "$CFG/app.pem"; mv "$T/real.pem" "$CFG/app.pem"'
tamper "V6 missing key refused" 'mv "$CFG/app.pem" "$T/real.pem"' 'mv "$T/real.pem" "$CFG/app.pem"'
tamper "V6 helper writable by owner refused" 'chmod 700 "$H"' 'chmod 500 "$H"'
tamper "V6 ids with a non-numeric id refused" 'printf "APP_ID=4242;x\nINSTALLATION_ID=777\n" > "$CFG/ids"' 'printf "APP_ID=4242\nINSTALLATION_ID=777\n" > "$CFG/ids"'
tamper "V6 ids with an unexpected line refused" 'printf "APP_ID=4242\nINSTALLATION_ID=777\nKEY=x\n" > "$CFG/ids"' 'printf "APP_ID=4242\nINSTALLATION_ID=777\n" > "$CFG/ids"'
tamper "V6 ids group-writable refused" 'chmod 660 "$CFG/ids"' 'chmod 600 "$CFG/ids"'
MODE=ok run uat-smoke.yml main "${GOOD[@]}"; [ "$CODE" = 0 ] && pass "V6 restored fixture passes again" || fail "V6 fixture restore (exit $CODE: $(cat "$ERR"))"

# ---- V7 the token is requested narrowed and the response must confirm it --------------------------------------------------------------
MODE=ok run uat-smoke.yml main "${GOOD[@]}"
grep -qxF '{"repositories":["online-casino"],"permissions":{"actions":"write"}}' "$REC/curl.1" && pass "V7 token request body is limited to online-casino and actions:write" || fail "V7 token request body"
for m in wide noactions allrepos tworepos otherrepo; do
  MODE=$m run uat-smoke.yml main "${GOOD[@]}"
  if [ "$CODE" = 1 ] && [ "$(ncalls curl)" = 1 ]; then pass "V7 response '$m' rejected, no dispatch made"; else fail "V7 response '$m' (exit $CODE, curl calls $(ncalls curl))"; fi
done

# ---- V8 API errors: one line, fixed text, no response body ----------------------------------------------------------------------------
for spec in "d403:403" "d404:404" "d422:422" "d500:500" "tok401:401" "tok403:403" "tok404:404"; do
  m="${spec%%:*}"; c="${spec##*:}"; MODE=$m run uat-smoke.yml main "${GOOD[@]}"
  if [ "$CODE" = 1 ] && [ ! -s "$OUT" ] && [ "$(wc -l < "$ERR" | tr -d ' ')" = 1 ] && grep -q "HTTP $c" "$ERR" && ! grep -q LEAKMARK "$ERR"; then pass "V8 $m: exit 1, one stderr line with HTTP $c, no body echo"; else fail "V8 $m (exit $CODE, stdout '$(cat "$OUT")', stderr '$(cat "$ERR")')"; fi
done
MODE=tok403 run uat-smoke.yml main "${GOOD[@]}"; [ "$(ncalls curl)" = 1 ] && pass "V8 a failed token exchange stops before any dispatch" || fail "V8 dispatch after failed exchange"

echo
if [ "$FAILS" -gt 0 ]; then echo "uat-dispatch tests: $FAILS FAILED" >&2; exit 1; fi
echo "uat-dispatch tests: all passed"
