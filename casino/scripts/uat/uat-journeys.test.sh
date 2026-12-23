#!/usr/bin/env bash
# Offline tests for uat-journeys: a stub curl and a stub sleep serve fixtures, no network, no credential, no real wait.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
JOUR="$ROOT/casino/scripts/uat/uat-journeys.sh"; WF="$ROOT/.github/workflows/uat-journeys.yml"; SMK_WF="$ROOT/.github/workflows/uat-smoke.yml"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-journeys-test.XXXXXX")"; trap 'rm -rf "${tmp:?}"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
FIX="$tmp/fix"; mkdir -p "$FIX" "$tmp/bin"; export FIX
# Stub curl: fixture <METHOD>_<path with / as _>.{code,hdr,body}; <name>.<k>.{code,hdr,body} overrides call number k. Logs argv, the stdin config and the body file.
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
m=""; hf=""; of=""; url=""; args="$*"; K=0
while [ $# -gt 0 ]; do case "$1" in -X) m="$2"; shift 2 ;; -D) hf="$2"; shift 2 ;; -o) of="$2"; shift 2 ;; -K) K=1; shift 2 ;; -w | --max-time | --max-filesize | --proto | -b | -c) shift 2 ;; https://*) url="$1"; shift ;; *) shift ;; esac; done
echo "$args" >> "$FIX/calls.log"
if [ "$K" = 1 ]; then conf="$(cat)"; printf '%s\n' "$conf" >> "$FIX/conf.log"; bf="$(printf '%s\n' "$conf" | sed -n 's/^data-binary = "@\(.*\)"$/\1/p')"; [ -z "$bf" ] || { cat "$bf"; echo; } >> "$FIX/bodies.log"; fi
p="${url#https://*/}"; [ "$p" != "$url" ] || p=""; p="${p%%\?*}"; n="${m}_$(printf '%s' "$p" | tr '/' '_')"
[ -f "$FIX/$n.code" ] || ls "$FIX/$n".*.code > /dev/null 2>&1 || { echo "no fixture $n" >&2; printf '000'; exit 7; }
k=$(( $(cat "$FIX/$n.cnt" 2> /dev/null || echo 0) + 1 )); echo "$k" > "$FIX/$n.cnt"
pick() { if [ -f "$FIX/$n.$k.$1" ]; then echo "$FIX/$n.$k.$1"; else echo "$FIX/$n.$1"; fi; }
code="$(cat "$(pick code)")"; cat "$(pick hdr)" > "$hf" 2> /dev/null || : > "$hf"; cat "$(pick body)" > "$of" 2> /dev/null || : > "$of"; printf '%s' "$code"
STUB
printf '#!/usr/bin/env bash\necho "$*" >> "$FIX/sleeps.log"; echo "SLEEP $*" >> "$FIX/calls.log"\n' > "$tmp/bin/sleep"; chmod +x "$tmp/bin/curl" "$tmp/bin/sleep"
BASEU="https://casino-uat-frontend.onrender.com"
SHA="$(printf 'a%.0s' $(seq 1 40))"; BD="sha256:$(printf 'b%.0s' $(seq 1 64))"; FD="sha256:$(printf 'c%.0s' $(seq 1 64))"
TOKA="TOKEN-A-SECRET.jwt"; TOKB="TOKEN-B-SECRET.jwt"; COOKIE="rt_COOKIE_SECRET_VALUE"
# fx <name> <code> [hdr extra] [body]; fk <name> <k> <code> [hdr extra] [body]: call number k only.
fx() { printf '%s' "$2" > "$FIX/$1.code"; printf 'HTTP/2 %s\r\n%s' "$2" "${3-}" > "$FIX/$1.hdr"; printf '%s' "${4-}" > "$FIX/$1.body"; }
fk() { fx "$1.$2" "$3" "${4-}" "${5-}"; }
RL=$'ratelimit-remaining: 3\r\n'; CK="set-cookie: __Secure-casino_rt=$COOKIE; Path=/v1/auth; Secure; HttpOnly; SameSite=Strict"$'\r\n'
HTML=$'content-type: text/html\r\n'; JSONH=$'content-type: application/json\r\n'
tx() { printf '{"transactionId":"%s","balanceAfter":"1.00"}' "$1"; }
bal() { printf '{"walletId":"w","balance":%s,"currency":"PLAY"}' "$1"; }
good() {
  rm -rf "${FIX:?}"/*; fx GET_healthz 200 "" ok; fx GET_ 200 "$HTML" '<html>spa</html>'; fx GET_v1_lobby_games 200 "$JSONH" '[]'
  fk POST_v1_auth_register 1 201 "$RL" '{}'; fk POST_v1_auth_register 2 422 "$RL" '{}'; fk POST_v1_auth_register 3 409 "$RL" '{}'; fk POST_v1_auth_register 4 409 "$RL" '{}'
  fk POST_v1_auth_register 5 400 "$RL" '{}'; fk POST_v1_auth_register 6 403 "$RL" '{}'; fk POST_v1_auth_register 7 201 "$RL" '{}'
  fk POST_v1_auth_login 1 200 "$CK$RL" "{\"accessToken\":\"$TOKA\"}"; fk POST_v1_auth_login 2 401 "$RL" '{}'
  fk POST_v1_auth_login 3 200 "$RL" "{\"accessToken\":\"$TOKB\"}"; fk POST_v1_auth_login 4 403 "$RL" '{}'
  fk POST_v1_auth_refresh 1 200 "$CK" "{\"accessToken\":\"$TOKA\"}"; fk POST_v1_auth_refresh 2 401 "" '{}'; fx POST_v1_auth_logout 204 ""
  fk GET_v1_wallets_me 1 200 "" "$(bal 0.00)"; fk GET_v1_wallets_me 2 200 "" "$(bal 10001.00)"; fk GET_v1_wallets_me 3 200 "" "$(bal 0.00)"; fk GET_v1_wallets_me 4 403 "" '{}'
  fk POST_v1_wallets_me_deposits 1 200 "" "$(tx t1)"; fk POST_v1_wallets_me_deposits 2 200 "" "$(tx t2)"; fk POST_v1_wallets_me_deposits 3 200 "" "$(tx t1)"
  fk POST_v1_wallets_me_deposits 4 409 "" '{}'; fk POST_v1_wallets_me_deposits 5 400 "" '{}'; fk POST_v1_wallets_me_deposits 6 400 "" '{}'
  fk POST_v1_wallets_me_withdrawals 1 200 "" "$(tx w1)"; fk POST_v1_wallets_me_withdrawals 2 200 "" "$(tx w2)"; fk POST_v1_wallets_me_withdrawals 3 422 "" '{}'
  fx GET_v1_wallets_me_transactions 200 "" '{"items":[{"type":"DEPOSIT","amount":1.00},{"type":"DEPOSIT","amount":10000.00},{"type":"WITHDRAWAL","amount":1.00},{"type":"WITHDRAWAL","amount":10000.00}]}'
  fx POST_v1_players_me_self-exclusions 201 "" '{}'
  fx GET_v1_v3_api-docs 401 ""; fx GET_v1_swagger-ui_index.html 403 ""; fx GET_v1_actuator_health 404 ""
  fx GET_v3_api-docs 200 "$HTML" '<html>spa</html>'; fx GET_swagger-ui_index.html 200 "$HTML" '<html>spa</html>'; fx GET_actuator_health 200 "$HTML" '<html>spa</html>'
  : > "$FIX/calls.log"; rm -rf "${tmp:?}/ev"; : > "$tmp/sum"
}
# t <name> <exit> <mode> <fragment>...: run `run <mode>` in a fixed environment (GITHUB_ACTIONS cleared unless GHA is set, so a runner cannot change the result); stdout in $tmp/sum via the tee, stdout then stderr in $tmp/o, stderr alone in $tmp/e.
t() {
  local n="$1" want="$2" mode="$3" rc=0 f; shift 3
  env PATH="$tmp/bin:$PATH" FIX="$FIX" GITHUB_ACTIONS="${GHA-}" GITHUB_REF="${REF-refs/heads/main}" UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON="${EX-2099-01-01}" BASE_URL="${BU-$BASEU}" UAT_FRONTEND_HOST="" \
    GITHUB_SHA="${SHAV-$SHA}" GITHUB_RUN_ID="${RUNID-4242}" GITHUB_RUN_ATTEMPT="${ATT-1}" BACKEND_DIGEST="${BDV-$BD}" FRONTEND_DIGEST="${FDV-$FD}" DIGEST_PROVENANCE="${PROVV-uat-deploy-record of run 99}" \
    EVIDENCE_DIR="$tmp/ev" GITHUB_STEP_SUMMARY="$tmp/sum" RETRY_S=10 WAKE_FRONTEND_S=20 WAKE_BACKEND_S=30 REG_MAX="${REGMAX-10}" bash "$JOUR" run "$mode" > "$tmp/o" 2> "$tmp/e" || rc=$?; cat "$tmp/e" >> "$tmp/o"
  [ "$rc" = "$want" ] || { cat "$tmp/o" >&2; fail "$n exit $rc, wanted $want"; }
  for f in "$@"; do grep -qF -- "$f" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n lacks: $f"; }; done
  echo "PASS: $n"
}
nocalls() { [ ! -s "$FIX/calls.log" ] || fail "$1: a request was made"; }
# guard, allow-list and input refusals: nothing is sent.
good; REF=refs/heads/other t "ref guard" 1 journeys "must run from refs/heads/main"; nocalls "ref guard"
good; EN=false t "kill switch" 1 journeys "UAT_ENABLED is not 'true'"; nocalls "kill switch"
good; EX=2020-01-01 t "expired window fails closed" 1 journeys "UAT window expired"; nocalls "expired"
good; EX= t "expiry unset fails closed" 1 plan "UAT_EXPIRES_ON missing"; nocalls "expiry unset"
good; BU=https://evil.example t "foreign host refused" 1 journeys "allow-list"; nocalls "foreign host"
good; BU=http://casino-uat-frontend.onrender.com t "http refused" 1 journeys "https://<host>"; nocalls "http"
good; BU=https://casino-uat-backend.onrender.com t "backend host refused (frontend only)" 1 journeys "allow-list"; nocalls "backend host"
good; BDV= t "backend digest required" 1 journeys "image digest missing or malformed"; nocalls "no digest"
good; FDV=sha256:abc t "malformed frontend digest refused" 1 journeys "malformed"; nocalls "bad digest"
good; PROVV= t "digest provenance required" 1 journeys "DIGEST_PROVENANCE is required"; nocalls "no provenance"
good; SHAV=abc t "main sha validated" 1 journeys "40 lowercase hex"; nocalls "bad sha"
good; RUNID=x t "run id must be numeric" 1 journeys "GITHUB_RUN_ID"; nocalls "bad run id"
good; t "unknown mode refused" 1 other "unknown mode"; nocalls "unknown mode"
rc=0; bash "$JOUR" journeys > "$tmp/o" 2>&1 || rc=$?; [ "$rc" = 1 ] && grep -q usage "$tmp/o" || fail "dispatcher allows more than run <plan|journeys>"; echo "PASS: dispatcher allow-list"
# record_digests: only a real, triggered deploy record yields digests.
REC="$tmp/rec.json"; mkrec() { jq -n --arg st "$1" --argjson dry "$2" --arg b "ghcr.io/o/casino-backend@$BD" --arg f "ghcr.io/o/casino-frontend@$FD" '{kind:"uat-deploy-record",status:$st,dry_run:$dry,release:{images:{backend:$b,frontend:$f}}}' > "$REC"; }
mkrec triggered false; [ "$(bash "$JOUR" record_digests "$REC")" = "$(printf 'backend_digest=%s\nfrontend_digest=%s' "$BD" "$FD")" ] || fail "record digests not extracted"; echo "PASS: digests from a triggered record"
mkrec verified true; ! bash "$JOUR" record_digests "$REC" > /dev/null 2>&1 || fail "dry-run record accepted"; mkrec partial false; ! bash "$JOUR" record_digests "$REC" > /dev/null 2>&1 || fail "partial record accepted"
echo '{}' > "$REC"; ! bash "$JOUR" record_digests "$REC" > /dev/null 2>&1 || fail "empty record accepted"; echo "PASS: dry-run, partial and empty records refused"
# dry run (plan): zero requests of any kind, so no account-creating request.
good; t "dry run sends nothing" 0 plan "DONE: plan only (dry run), no request was sent" "Registrations: 7 requests, 2 accounts kept" "abort on any 429"
nocalls "dry run"; [ ! -e "$tmp/ev" ] || fail "dry run wrote evidence"
# green run.
good; t "all journeys green" 0 journeys "DONE: all journeys passed" "Nothing needed from you." "Not covered:" "| J2 | register-valid |" "| J5 | balance-10001.00 |" "| J6 | history-sum-equals-balance |" "| J10 | hardening /v1/v3/api-docs |"
! grep -q "| FAIL |" "$tmp/o" || fail "green run has a FAIL row"
MD="$tmp/ev/uat-journeys-4242x1.md"; JS="$tmp/ev/uat-journeys-4242x1.json"; [ -s "$MD" ] && [ -s "$JS" ] || fail "evidence files missing"
for f in "- run id: 4242x1" "- main sha: $SHA" "- frontend url: $BASEU" "- backend image digest: $BD" "- frontend image digest: $FD" "- digest provenance: uat-deploy-record of run 99" "- digest binding: Proxy" "- started UTC: 20"; do grep -qF -- "$f" "$MD" || fail "evidence header lacks: $f"; done
jq -e --arg bd "$BD" --arg fd "$FD" --arg sha "$SHA" '.backend_image_digest == $bd and .frontend_image_digest == $fd and .main_sha == $sha and .digest_binding == "Proxy" and .status == "PASS" and (.steps | length > 30) and all(.steps[]; has("journey") and has("call") and has("status") and has("ratelimit_remaining") and has("utc"))' "$JS" > /dev/null || fail "json evidence shape"
grep -qE '\| 20[0-9]{2}-[0-9]{2}-[0-9]{2}T[0-9:]{8}Z \|$' "$MD" || fail "rows carry no UTC time"; grep -q "| 3 |" "$MD" || fail "RateLimit-Remaining not recorded"
for j in J1 J2 J3 J4 J5 J6 J7 J10; do grep -q "^| $j |" "$MD" || fail "journey $j has no row"; done
# pacing (M1): 7 registrations and 4 logins, at most 3 per bucket per window, exactly three 65 s sleeps between windows (register 4 and 7, login 4).
[ "$(grep -c '^65$' "$FIX/sleeps.log")" = 3 ] && [ "$(wc -l < "$FIX/sleeps.log" | tr -d ' ')" = 3 ] || fail "expected exactly three 65 s pace sleeps"; grep -q "pace: register bucket used 3 of 5 per minute" "$tmp/o" || fail "pace not announced"
grep -q "pace: login bucket used 3 of 5 per minute" "$tmp/o" || fail "login pace not announced"
[ "$(grep -c 'POST .*auth/register' "$FIX/calls.log")" = 7 ] && [ "$(grep -c 'POST .*auth/login' "$FIX/calls.log")" = 4 ] || fail "request counts"
# in call order, never more than 3 consecutive-window calls to one bucket without a sleep in between (hard check on the interleaved log).
awk '/^SLEEP/ { r = 0; l = 0 } /POST .*auth\/register/ { r++ } /POST .*auth\/login/ { l++ } r > 3 || l > 3 { bad = 1 } END { exit bad }' "$FIX/calls.log" || fail "more than 3 calls to one bucket in a window"
# no secret, cookie, token or body anywhere in argv, output, summary or evidence; curl flags stay on the allow-list.
PWS="$(jq -r '.password // .currentPassword // empty' "$FIX/bodies.log" | sort -u)"; [ "$(printf '%s\n' "$PWS" | wc -l | tr -d ' ')" -ge 3 ] || fail "test found no generated passwords"
for s in $PWS "$TOKA" "$TOKB" "$COOKIE" "Bearer" "accessToken" "currentPassword" "firstName"; do
  for f in "$tmp/o" "$tmp/sum" "$MD" "$JS" "$FIX/calls.log"; do ! grep -qF -- "$s" "$f" || fail "secret-like value '${s:0:8}...' found in $(basename "$f")"; done
done
for tok in $(cat "$FIX/calls.log"); do case "$tok" in -sS | --proto | --tlsv1.2 | --max-time | --max-filesize | -X | -D | -o | -w | -K | - | -b | -c) ;; -*) fail "curl flag outside the allow-list: $tok" ;; esac; done
! grep -qE -- "--data| -d | -u |-H " "$FIX/calls.log" || fail "a body or header travelled in argv"; grep -q -- "-K -" "$FIX/calls.log" || fail "headers not read from stdin"
grep -q -- "--proto =https" "$FIX/calls.log" && ! grep -q -- " -L\| --location" "$FIX/calls.log" || fail "not https-only or follows redirects"
grep -q "^header = \"Origin: $BASEU\"" "$FIX/conf.log" && grep -q '^header = "X-Casino-Client: web"' "$FIX/conf.log" && grep -q '^header = "Content-Type: application/json"' "$FIX/conf.log" || fail "required headers missing"
grep -q '^header = "Idempotency-Key: pqa-4242x1-d1"' "$FIX/conf.log" || fail "Idempotency-Key not sent on deposits"; [ "$(grep -c '^header = "Idempotency-Key' "$FIX/conf.log")" = 9 ] || fail "idempotency key count"
# unique, synthetic accounts: example.invalid only, distinct per run, a gamstop-excluded prefix only on the refused one.
EM="$(jq -r '.email // empty' "$FIX/bodies.log")"; [ "$(printf '%s\n' "$EM" | wc -l | tr -d ' ')" = 7 ] || fail "expected 7 register bodies"
! printf '%s\n' "$EM" | grep -qv '@example\.invalid$' || fail "a non-example.invalid email was registered"
[ "$(printf '%s\n' "$EM" | grep -c '^gamstop-excluded')" = 1 ] || fail "gamstop prefix count"
[ "$(printf '%s\n' "$EM" | grep -v '^gamstop-excluded' | grep -vc '^pqa4242x1')" = 0 ] || fail "emails are not run-scoped"
U1="$(jq -r '.username // empty' "$FIX/bodies.log" | sort)"; [ "$(printf '%s\n' "$U1" | sort -u | wc -l | tr -d ' ')" = 6 ] || fail "expected 6 distinct usernames (only the duplicate-username case repeats one)"
! printf '%s\n' "$U1" | grep -vE '^[A-Za-z0-9_]{3,32}$' | grep -q . || fail "username outside [A-Za-z0-9_]{3,32}"
good; ATT=2 t "second attempt" 0 journeys "DONE"; U2="$(jq -r '.username // empty' "$FIX/bodies.log" | sort)"; [ -z "$(comm -12 <(printf '%s\n' "$U1") <(printf '%s\n' "$U2"))" ] || fail "usernames repeat across attempts"; echo "PASS: unique accounts per run"
# registration cap.
good; REGMAX=3 t "registration cap" 1 journeys "registration cap 3 reached"; [ "$(grep -c 'POST .*auth/register' "$FIX/calls.log")" = 3 ] || fail "cap did not stop registrations"
# 429 aborts at once, no retry, partial evidence kept.
good; fk POST_v1_auth_register 2 429 "$RL"; t "429 on register aborts" 1 journeys "429 received on POST /v1/auth/register" "aborting without retry"
[ "$(grep -c 'POST .*auth/register' "$FIX/calls.log")" = 2 ] && ! grep -q 'POST .*auth/login' "$FIX/calls.log" || fail "run continued after a 429"; [ ! -s "$FIX/sleeps.log" ] || fail "retry sleep after a 429"
grep -q "ABORTED on 429" "$MD" && grep -q "| 429 |" "$MD" || fail "partial evidence missing after 429"
good; fk POST_v1_auth_login 2 429 "$RL"; t "429 on login aborts" 1 journeys "429 received on POST /v1/auth/login"; [ "$(grep -c 'POST .*auth/login' "$FIX/calls.log")" = 2 ] || fail "login retried after 429"
# failures are reported, not hidden.
good; fk POST_v1_wallets_me_withdrawals 3 200 "" "$(tx w3)"; t "over-withdraw not refused" 1 journeys "WAITING ON YOU" "| J6 | over-withdraw-refused |"; grep -q "| FAIL |" "$tmp/o" || fail "no FAIL row"
good; fk POST_v1_wallets_me_deposits 3 200 "" "$(tx other)"; t "replay credited twice" 1 journeys "| J5 | replay-same-transaction |"; grep -q "replay-same-transaction.*| FAIL |" "$MD" || fail "replay failure not recorded"
good; fk POST_v1_auth_login 1 200 "set-cookie: __Secure-casino_rt=x; Path=/" "{\"accessToken\":\"$TOKA\"}"; t "cookie without Secure and HttpOnly" 1 journeys "| J3 | cookie-flags |"
good; fk GET_v1_wallets_me 2 200 "" "$(bal 9999.00)"; t "balance mismatch" 1 journeys "| J5 | balance-10001.00 |"
good; fx GET_v3_api-docs 200 "$JSONH" '{"openapi":"3.1.0"}'; t "api docs exposed via frontend" 1 journeys "| J10 | frontend /v3/api-docs |"
good; fk POST_v1_auth_login 1 500 ""; t "login failure skips dependants" 1 journeys "prerequisite TOK_A missing"; grep -q "| SKIP |" "$MD" || fail "no SKIP row"
# L1: self-exclusion only on the account created in this run: if register-throwaway fails, no login and no self-exclusion request is made for it.
good; fk POST_v1_auth_register 7 409 "$RL" '{}'; t "throwaway not created: no self-exclusion" 1 journeys "| J7 | login-throwaway |"
[ ! -e "$FIX/POST_v1_players_me_self-exclusions.cnt" ] || fail "self-exclusion sent although the throwaway account was not created in this run"; ! grep -q 'self-exclusions' "$FIX/calls.log" || fail "self-exclusion request logged"
good; t "throwaway created: self-exclusion sent once" 0 journeys "| J7 | self-exclude |"; [ "$(grep -c 'self-exclusions' "$FIX/calls.log")" = 1 ] || fail "self-exclusion not exactly once"
[ "$(grep -c 'self-exclusions' "$JOUR")" -ge 1 ] && [ "$(grep -c 'call J7 self-exclude' "$JOUR")" = 1 ] || fail "more than one self-exclusion call site"
sed -n '/^j7()/,/^}/p' "$JOUR" | grep -q 'THROWAWAY_OK' || fail "j7 does not require THROWAWAY_OK"
# L2: no tracing, no verbose curl, masked passwords, no bodies in step logs (the green run already proved no password, token or body is in output).
! grep -nE '(^|[ ;])set +-[a-zA-Z]*x|xtrace|--verbose|--trace|--dump-header +-|curl[^|]* -v( |$)' "$JOUR" "$WF" | grep -vE '^[^:]*:[0-9]+:[[:space:]]*#' || fail "tracing or verbose curl present"
grep -q 'add-mask::\$PW_A' "$JOUR" && grep -q 'add-mask::\$PW_B' "$JOUR" || fail "generated passwords are not masked"
! grep -qE 'ACTIONS_STEP_DEBUG|ACTIONS_RUNNER_DEBUG' "$WF" || fail "debug logging enabled"
# B1: on a GitHub runner (GITHUB_ACTIONS=true) the two masks are emitted on STDERR only; they never reach stdout, so never the tee into GITHUB_STEP_SUMMARY, and no password is in the summary.
good; GHA=true t "runner mode: masks emitted" 0 journeys "::add-mask::" "DONE: all journeys passed"
PWS="$(jq -r '.password // .currentPassword // empty' "$FIX/bodies.log" | sort -u)"; [ "$(printf '%s\n' "$PWS" | wc -l | tr -d ' ')" -ge 3 ] || fail "runner mode: no generated passwords found"
[ "$(for s in $PWS; do grep -cxF "::add-mask::$s" "$tmp/e"; done | paste -sd+ - | bc)" -ge 2 ] || fail "runner mode: the two account passwords are not masked on stderr"
for s in $PWS; do ! grep -qF -- "$s" "$tmp/sum" || fail "runner mode: password in the step summary"; done
for s in $TOKA $TOKB; do grep -qxF "::add-mask::$s" "$tmp/e" || fail "runner mode: an access token is not masked on stderr"; ! grep -qF -- "$s" "$tmp/sum" || fail "runner mode: token in the step summary"; done
! grep -q 'add-mask' "$tmp/sum" || fail "runner mode: a mask command reached the step summary"; echo "PASS: runner mode masks on stderr, none in the summary"
good; t "plain mode emits no mask" 0 journeys "DONE"; ! grep -q 'add-mask' "$tmp/o" || fail "mask emitted outside a runner"
# S3: an access token with a space, newline or quote is never placed in the curl config (no header injection); the run fails visibly.
good; fk POST_v1_auth_login 1 200 "$CK$RL" '{"accessToken":"bad token\nX-Evil: 1"}'; t "unsafe access token refused" 1 journeys "| J3 | access-token |"; ! grep -q 'Bearer bad' "$FIX/conf.log" || fail "an unsafe token reached the curl config"; ! grep -q 'X-Evil' "$FIX/conf.log" || fail "header injection reached the curl config"
# F2: rows are appended straight into the evidence directory, so a run killed by a timeout (no EXIT trap) keeps them.
good; t "rows file in evidence dir" 0 journeys "DONE"; [ -s "$tmp/ev/uat-journeys-4242x1.rows.tsv" ] || fail "rows are not kept in the evidence directory"; ! sed -n '/^journey_run()/,/^}/p' "$JOUR" | grep -q 'WORK/rows' || fail "rows still go to the temp dir"
# S4: the downloaded artifact must be exactly one regular, non-symlink record.json of at most 64 KB that parses.
RD="$tmp/rd"; rm -rf "$RD"; mkdir -p "$RD"; mkrec triggered false; cp "$REC" "$RD/record.json"; bash "$JOUR" rec_check "$RD" > /dev/null 2>&1 || fail "a good record dir was refused"
echo extra > "$RD/other"; ! bash "$JOUR" rec_check "$RD" > /dev/null 2>&1 || fail "two files accepted"; rm "$RD/other"
rm "$RD/record.json"; ln -s "$REC" "$RD/record.json"; ! bash "$JOUR" rec_check "$RD" > /dev/null 2>&1 || fail "a symlink was accepted"; rm "$RD/record.json"
head -c 70000 /dev/zero | tr '\0' ' ' > "$RD/record.json"; ! bash "$JOUR" rec_check "$RD" > /dev/null 2>&1 || fail "an oversize record was accepted"
echo 'not json' > "$RD/record.json"; ! bash "$JOUR" rec_check "$RD" > /dev/null 2>&1 || fail "non-JSON accepted"; rm "$RD/record.json"; ! bash "$JOUR" rec_check "$RD" > /dev/null 2>&1 || fail "an empty dir was accepted"
mkdir "$RD/sub"; ! bash "$JOUR" rec_check "$RD" > /dev/null 2>&1 || fail "a directory was accepted"; echo "PASS: artifact hardening (S4)"
# F5: no password is ever handed to jq with --arg (argv); it travels through the environment.
! grep -nE -- '--arg [a-z]+ "\$(PW_[AB]|4|\(newpw\))"' "$JOUR" || fail "a password is passed to jq with --arg"
# static checks on the workflow (ADR-008 s7.1, s10; same rules as uat-smoke).
for ev in workflow_dispatch workflow_run; do grep -qE "^  $ev:" "$WF" || fail "trigger $ev missing"; done
! grep -qE '^ +schedule:|^ *- cron:' "$WF" || fail "a schedule trigger is present (ADR-008 s7.2: no scheduled workflow; weekly is an open owner decision)"
! grep -qE 'pull_request|push:|workflow_call' "$WF" || fail "an unexpected trigger"; ! grep -qE '^ *environment *:' "$WF" || fail "an environment key is present"
! grep -qE 'secrets\.' "$WF" || fail "workflow references a secret"; ! grep -rq "CASINO_GUARD_TEST" "$ROOT/.github" || fail "CASINO_GUARD_TEST under .github"
awk '/^      dry_run:/ { f = 1; next } /^      [a-z_]+:/ { f = 0 } f && /default: true$/ { ok = 1 } END { exit !ok }' "$WF" || fail "dry_run does not default to true"
awk '/^permissions:/ { f = 1; next } /^[a-z]/ { f = 0 } f' "$WF" | grep -q 'contents: read' && ! grep -qE 'contents: write|id-token|packages' "$WF" || fail "permissions are not contents: read (plus actions: read)"
grep -qE '^  group: uat-journeys$' "$WF" && grep -q 'cancel-in-progress: false' "$WF" || fail "journeys need their own non-cancelling concurrency group (must not block or cancel a rollback)"
grep -qE '^  group: uat-smoke$' "$SMK_WF" || fail "uat-smoke concurrency group changed (out of scope of this PR)"
awk '{ match($0, /^ */); ind = RLENGTH } /^ *(- )?run:/ { r = 1; ri = ind; if ($0 ~ /\$\{\{/) bad = 1; next } r && ind > ri { if ($0 ~ /\$\{\{/) bad = 1; next } { r = 0 } END { exit bad }' "$WF" || fail 'expression inside a run: line'
! grep -E 'uses:' "$WF" | grep -vE '@[0-9a-f]{40}( |$)' || fail "an action is not pinned by full sha"
grep -qxF '          guard' "$WF" && grep -q 'uat-journeys.sh run "\$MODE"' "$WF" && grep -q 'uat-journeys.test.sh' "$WF" && grep -q 'validate_base_url' "$WF" || fail "guard, validation, offline tests and the run step are required"
grep -q "workflow_run.conclusion == 'success'" "$WF" && grep -q "head_branch == 'main'" "$WF" || fail "workflow_run must require a successful UAT Deploy on main"
grep -q "head_repository.full_name == github.repository" "$WF" || fail "workflow_run must require the same repository"
# L3: the triggering run's code is never checked out or run; the only thing taken from it is the data-only uat-deploy-record artifact, with actions: read the sole extra permission.
[ "$(grep -c 'actions/checkout@' "$WF")" = 1 ] && grep -q 'ref: "${{ github.sha }}"' "$WF" || fail "checkout must be a single checkout of github.sha"
! grep -qE 'workflow_run\.(head_sha|head_branch|head_commit|pull_requests)' <(grep -v "^ *if:" "$WF" | grep -v '^ *#') || fail "triggering run's ref or sha is used outside the if guard"
[ "$(grep -c 'gh run download' "$WF")" = 1 ] && grep -q -- '--name uat-deploy-record' "$WF" || fail "exactly one artifact download, by name uat-deploy-record, is allowed"
! grep -q 'download-artifact' "$WF" || fail "download-artifact action present"
[ "$(grep -cE '^ +actions: read$' "$WF")" = 1 ] || fail "actions: read must appear exactly once (the artifact download)"
! grep -E '^ +[a-z-]+: (read|write)$' "$WF" | grep -vE 'contents: read|actions: read' | grep -q . || fail "a permission beyond contents and actions read"
grep -q 'timeout-minutes:' "$WF" || fail "no timeout"
# F1, S1, S4 in the workflow: the run id is numeric before gh; an API error or an unreadable listed artifact fails; the digests and provenance are validated before GITHUB_OUTPUT.
grep -q 'DEPLOY_RUN_ID:-}" =~ \^\[0-9\]{1,15}\$' "$WF" && grep -q 'artifact list API error' "$WF" && grep -q 'listed but could not be downloaded' "$WF" && grep -q 'uat-journeys.sh rec_check rec' "$WF" || fail "workflow lacks the run id check, the API-error failure or the artifact hardening"
awk '/validate_digest "\$BACKEND_DIGEST"/ { v = NR } /echo "mode=\$MODE"/ { o = NR } END { exit !(v && o && v < o) }' "$WF" || fail "digests are not validated before GITHUB_OUTPUT"
grep -q 'digest provenance must be one non-empty line' "$WF" || fail "provenance newline check missing"
echo "PASS: workflow static checks"
# Run limit: 6 or more real runs in 24 hours refuse; dry runs, skipped runs, this run and old runs are not counted; an API error or an odd answer refuses (stub gh).
printf '#!/usr/bin/env bash\necho "$*" >> "$FIX/gh.log"; [ ! -f "$FIX/gh.fail" ] || exit 1; cat "$FIX/gh.json"\n' > "$tmp/bin/gh"; chmod +x "$tmp/bin/gh"
NOWT="$(date -u +%FT%TZ)"; OLDT="$(date -u -d '@1' +%FT%TZ 2> /dev/null || date -u -r 1 +%FT%TZ)"
runs() { # runs <dry|real|skipped|old|self> ...: a gh answer with one run per argument
  local i=100 a it j=""; for a in "$@"; do i=$((i + 1)); it="{\"id\":$i,\"created_at\":\"$NOWT\",\"conclusion\":\"success\",\"display_title\":\"UAT Journeys (real)\"}"
    case "$a" in dry) it="${it/real)/dry)}" ;; skipped) it="${it/\"success\"/\"skipped\"}" ;; old) it="${it/$NOWT/$OLDT}" ;; self) it="${it/\"id\":$i/\"id\":4242}" ;; esac; j="$j$it,"; done
  printf '{"total_count":%s,"workflow_runs":[%s]}' "$#" "${j%,}" > "$FIX/gh.json"
}
lim() { PATH="$tmp/bin:$PATH" REPO=o/r GITHUB_RUN_ID=4242 GITHUB_RUN_ATTEMPT="${LATT-1}" bash "$JOUR" run_limit 2>&1; }
limt() { local want="$1" name="$2" out rc=0; shift 2; out="$(lim)" || rc=$?; [ "$rc" = "$want" ] || fail "run limit '$name': exit $rc, wanted $want: $out"; [ "$want" = 0 ] || [[ "$out" == *"run limit"* ]] || fail "run limit '$name': no one-line message"; }
rm -f "$FIX/gh.fail"; runs; limt 0 "0 runs"
runs real real; limt 0 "2 real runs"
runs real real real real real; limt 0 "5 real runs"
runs real real real real real real; limt 1 "6 real runs"
runs real real real real real real real; limt 1 "7 real runs"
runs real real real real real dry dry dry; limt 0 "dry runs are not counted"
runs real real real real real skipped old self; limt 0 "skipped, old and this run are not counted"
runs real real real real real real self; limt 1 "6 others plus this run"
runs real real; LATT=1 limt 0 "attempt 1"
for a in 2 3 0 "" abc 1x " 1" -1; do LATT="$a" limt 1 "attempt '$a'"; done
runs real real; out="$(PATH="$tmp/bin:$PATH" REPO=o/r GITHUB_RUN_ID=4242 env -u GITHUB_RUN_ATTEMPT bash "$JOUR" run_limit 2>&1)" && fail "missing attempt passes"; [[ "$out" == *"start a new dispatch"* ]] || fail "attempt refusal has no one-line message"
grep -q 'branch=main' "$FIX/gh.log" && grep -q 'created=%3E%3D' "$FIX/gh.log" && grep -q 'workflows/uat-journeys.yml/runs' "$FIX/gh.log" || fail "run limit does not ask for this workflow on main in the last 24 hours"
runs; touch "$FIX/gh.fail"; limt 1 "API error"; rm -f "$FIX/gh.fail"
echo 'not json' > "$FIX/gh.json"; limt 1 "unreadable answer"
printf '{"total_count":101,"workflow_runs":[]}' > "$FIX/gh.json"; limt 1 "truncated answer (more than one page)"
runs real real real real real real; PATH="$tmp/bin:$PATH" REPO=o/r GITHUB_RUN_ID=4242 GITHUB_RUN_ATTEMPT=1 RUNS_MAX_24H=99 bash "$JOUR" run_limit > /dev/null 2>&1 && fail "the limit can be raised from the environment"
grep -q "run_limit # at most 6 real runs in 24 hours" "$WF" && grep -q "run-name: UAT Journeys (\${{ github.event_name == 'workflow_dispatch' && inputs.dry_run == true && 'dry' || 'real' }})" "$WF" || fail "workflow lacks the run limit call or the mode in run-name"
grep -q 'case "\$INPUT_DRY_RUN" in true) MODE=plan' "$WF" || fail "dry_run decision is not the strict true/false case"
awk '/run_limit/ { v = NR } /echo "mode=\$MODE"/ { o = NR } END { exit !(v && o && v < o) }' "$WF" || fail "run limit is not checked before the outputs"
grep -q 'per_page=100&name=uat-deploy-record' "$WF" && grep -q 'timeout-minutes: 30' "$WF" || fail "artifact list filter or Journeys step timeout missing"
grep -q 'uat-dispatch.test.sh' "$ROOT/.github/workflows/casino-ci.yml" || fail "casino-ci does not run uat-dispatch.test.sh"
echo "PASS: run limit"
