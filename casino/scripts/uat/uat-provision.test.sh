#!/usr/bin/env bash
# Offline tests for uat-provision.sh (ai-task-board#240). No network, no account, no real key: curl is a stub on PATH that serves canned
# Render and Neon answers from files and records every request. Render and Neon field names in the fixtures are Proxy (written from
# memory of the public API, no web tool): the first dry run against the real APIs is what proves them.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"; LIB="$ROOT/casino/scripts/uat/uat-provision.sh"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/uat-provision-test.XXXXXX")"; trap 'rm -rf "$tmp"' EXIT
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*" >&2; exit 1; }
BD="sha256:$(printf 'b%.0s' $(seq 64))"; FD="sha256:$(printf 'f%.0s' $(seq 64))"
# Key-shaped literals are assembled at run time so no contiguous key header or token prefix is stored in the repository.
B='-----BEGIN'; RP='rnd'; NP='napi'
RK="${RP}_RENDERKEYSENTINEL0123456789"; NK="${NP}_NEONKEYSENTINEL0123456789"; DBPASS="NEONPASSSECRET9z"
HOST="ep-cool-darkness-a1b2c3.eu-central-1.aws.neon.tech"; PID="cool-night-123456"
S="$tmp/s"
OID="org-sparkling-glade-35494604"; PQ="/projects?org_id=$OID&search=casino-uat&limit=100"; OQ=/users/me/organizations

# ---- static: the controls that must be visible in the code ----
NC="$(grep -vE '^[[:space:]]*#' "$LIB")"
grep -qF 'RENDER_BASE="https://api.render.com/v1"' <<< "$NC" && grep -qF 'NEON_BASE="https://console.neon.tech/api/v2"' <<< "$NC" || fail "base urls must be hardcoded constants"
[ "$(grep -c 'curl ' <<< "$NC")" = 2 ] && [ "$(grep -c -- '--proto =https' <<< "$NC")" = 2 ] || fail "every curl must set --proto =https"
! grep -qE 'curl[^|]* (-L|--location|-v|--verbose|-X DELETE)' <<< "$NC" || fail "no -L, -v or DELETE on curl"
! grep -qE '^\s*set -[a-z]*x|set -x| -x ' <<< "$NC" || fail "no xtrace"
! grep -qE 'DELETE|PATCH|/jobs|/members|/api_keys|/billing|reset_password|suspend|scale' <<< "$NC" || fail "forbidden operation named in the script"
! grep -qE 'GITHUB_OUTPUT|GITHUB_ENV' <<< "$NC" || fail "the script must never write GITHUB_OUTPUT or GITHUB_ENV"
! grep -qE 'curl .*(RENDER_API_KEY|NEON_API_KEY|\$key)' <<< "$NC" || fail "key must not be on a curl command line"
[ "$(grep -c 'printf .header = "Authorization' <<< "$NC")" = 2 ] || fail "key goes only through the stdin config"
! grep -qE 'jq [^|]*--arg (priv|pub|pep|dbp|key|pass|v) ' <<< "$NC" || fail "secret values must use --rawfile, not --arg"
! grep -qiE 'force_[s]ecrets' <<< "$NC" || fail "the input is named force_rotate"
! awk '/^backend_env\(\)/,/^}/' <<< "$NC" | grep -qE 'rawfile|PASSWORD|PEM|PEPPER' || fail "the create body builder must not touch a secret (S14)"
pass "static: hardcoded bases, --proto =https, key on stdin, no DELETE/-L/-v/xtrace, no GITHUB_OUTPUT or GITHUB_ENV, secrets by --rawfile"

# ---- curl stub (a fake Render/Neon): fixtures are files "<METHOD> <path>" sanitised; "<key>__<n>" serves the nth call of that key ----
mkdir -p "$tmp/bin"
cat > "$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
S="$(dirname "$0")/../s"; mkdir -p "$S/bodies" "$S/cnt"; echo "curl $*" >> "$S/argv"; cat >> "$S/stdin"
first="$1"; m=GET; o=""; b=""; url=""
while [ $# -gt 0 ]; do case "$1" in -X) m="$2"; shift ;; -o) o="$2"; shift ;; --data-binary) b="${2#@}"; shift ;; https://*) url="$1" ;; esac; shift; done
[ "$first" = -q ] || { echo "curl without -q first" >> "$S/bad"; }
path="${url#https://api.render.com/v1}"; path="${path#https://console.neon.tech/api/v2}"
k="$(printf '%s' "$m $path" | tr -c 'A-Za-z0-9' _)"; echo "$m $path" >> "$S/reqs"
n=$(( $(cat "$S/cnt/$k" 2> /dev/null || echo 0) + 1 )); echo "$n" > "$S/cnt/$k"
[ -n "$b" ] && cp "$b" "$S/bodies/$(wc -l < "$S/reqs" | tr -d ' ')-$k"
[ ! -e "$S/r/${k}__sleep" ] || sleep "$(cat "$S/r/${k}__sleep")"
f="$S/r/${k}__$n"; [ -e "$f" ] || f="$S/r/$k"; [ -e "$f" ] || { echo '{"msg":"BODYSENTINEL no fixture"}' > "$o"; printf 404; exit 0; }
[ "$(head -1 "$f")" != fail ] || { echo "curl: (6) $(cat "$S/stdin")" >&2; printf 000; exit 6; } # like curl -w: the status is printed even on failure
tail -n +2 "$f" > "$o"; head -1 "$f" | tr -d '\n'
STUB
chmod +x "$tmp/bin/curl"
fx() { local k; k="$(printf '%s' "$1 $2" | tr -c 'A-Za-z0-9' _)"; mkdir -p "$S/r"; printf '%s\n%s\n' "$3" "$4" > "$S/r/$k"; }
BSVC='{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-backend.onrender.com"}}}'
FSVC='{"service":{"id":"srv-fk1","name":"casino-uat-frontend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-frontend.onrender.com"}}}'
BCR="${BSVC%\}},\"deployId\":\"dep-b0\"}"; FCR="${FSVC%\}},\"deployId\":\"dep-f0\"}" # Render's create reply names its own first deploy
reset() {
  rm -rf "$S" "$tmp/rt" "$tmp/gh"*; mkdir -p "$S/r" "$tmp/rt"; : > "$S/reqs"; : > "$S/stdin"; : > "$S/argv"
  fx GET "/owners?limit=20" 200 '[{"owner":{"id":"tea-abc123","name":"t","type":"team"}}]'
  fx GET "/services?name=casino-uat-backend&limit=20" 200 '[]'; fx GET "/services?name=casino-uat-frontend&limit=20" 200 '[]'
  fx GET "$OQ" 200 "{\"organizations\":[{\"id\":\"$OID\",\"name\":\"o\"}]}"
  fx GET "$PQ" 200 '{"projects":[]}'
  fx POST /projects 201 "{\"project\":{\"id\":\"$PID\",\"name\":\"casino-uat\"},\"roles\":[{\"name\":\"neondb_owner\",\"password\":\"$DBPASS\"}]}"
  fx GET "/projects/$PID/endpoints" 200 "{\"endpoints\":[{\"id\":\"ep-1\",\"host\":\"$HOST\"}]}"
  fx GET "/projects/$PID/connection_uri?database_name=neondb&role_name=neondb_owner&pooled=false" 200 "{\"uri\":\"postgresql://neondb_owner:$DBPASS@$HOST/neondb?sslmode=require\"}"
  fx POST /services 201 "$BSVC"; mkdir -p "$S/r"; printf '201\n%s\n' "$BCR" > "$S/r/POST__services__1"; printf '201\n%s\n' "$FCR" > "$S/r/POST__services__2"
  fx GET /services/srv-bk1/deploys/dep-b0 200 '{"status":"build_failed"}'; fx GET /services/srv-fk1/deploys/dep-f0 200 '{"status":"live"}'
  fx GET "/services/srv-bk1/deploys?limit=1" 200 '[]'; fx GET "/services/srv-fk1/deploys?limit=1" 200 '[]'
  fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"live"}'; fx GET /services/srv-fk1/deploys/dep-f1 200 '{"status":"live"}'
  for k in DB_PASSWORD JWT_PRIVATE_KEY_PEM JWT_PUBLIC_KEY_PEM IDENTITY_HASH_PEPPER DB_URL DB_USER; do fx PUT "/services/srv-bk1/env-vars/$k" 200 '{}'; done
  fx POST /services/srv-bk1/deploys 201 '{"id":"dep-b1","status":"created"}'; fx POST /services/srv-fk1/deploys 201 '{"id":"dep-f1","status":"created"}'
}
present() { # existing services and project
  fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"cursor":"c","service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-backend.onrender.com"}}}]'
  fx GET "/services?name=casino-uat-frontend&limit=20" 200 '[{"cursor":"c","service":{"id":"srv-fk1","name":"casino-uat-frontend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-frontend.onrender.com"}}}]'
  fx GET "$PQ" 200 "{\"projects\":[{\"id\":\"$PID\",\"name\":\"casino-uat\"},{\"id\":\"other-1234\",\"name\":\"casino-uat-old\"}]}"
}
run() { # prints combined output to $tmp/o, returns the exit status
  : > "$tmp/gho"; : > "$tmp/ghe"; : > "$tmp/ghs"
  PATH="$tmp/bin:$PATH" GITHUB_REF="${REF-refs/heads/main}" UAT_ENABLED="${EN-true}" UAT_EXPIRES_ON=2099-01-01 DRY_RUN="${DRY-true}" FORCE_ROTATE="${FORCE-false}" \
    BACKEND_DIGEST="${BD_IN-$BD}" FRONTEND_DIGEST="${FD_IN-$FD}" REGISTRY_OWNER=gnovoab RENDER_API_KEY="${RK_IN-$RK}" NEON_API_KEY="${NK_IN-$NK}" RUNNER_TEMP="$tmp/rt" \
    NAP_SECONDS=0 WAIT_POLLS=3 GITHUB_STEP_SUMMARY="$tmp/ghs" GITHUB_OUTPUT="$tmp/gho" GITHUB_ENV="$tmp/ghe" RUNNER_DEBUG="${RDBG-}" ACTIONS_STEP_DEBUG="${ASD-}" \
    bash -c '. "$1"; provision' _ "$LIB" > "$tmp/o" 2>&1
}
expect_fail() { local n="$1" m="$2"; shift 2; if "$@"; then fail "$n unexpectedly passed"; fi; grep -qF -- "$m" "$tmp/o" || { cat "$tmp/o" >&2; fail "$n failed for another reason (wanted: $m)"; }
  ! grep -v "^::add-mask::" "$tmp/o" | grep -qE "BODYSENTINEL|$RK|$NK|$DBPASS" || fail "$n leaked a body or secret"; pass "$n"; }
only_get() { ! grep -vE '^GET ' "$S/reqs" | grep -q .; }
noleak() { # nothing sensitive outside ::add-mask:: lines in output, summary, GITHUB_OUTPUT/ENV; the key never in argv
  local n="$1"; grep -v '^::add-mask::' "$tmp/o" > "$tmp/o.clean" || true
  ! grep -qE "$RK|$NK|$DBPASS|$B|BODYSENTINEL" "$tmp/o.clean" "$tmp/ghs" || fail "$n: sensitive text outside add-mask lines"
  [ ! -s "$tmp/gho" ] && [ ! -s "$tmp/ghe" ] || fail "$n: GITHUB_OUTPUT or GITHUB_ENV written"
  ! grep -qE "$RK|$NK|$DBPASS" "$S/argv" || fail "$n: a secret reached curl argv"
  [ ! -e "$S/bad" ] || fail "$n: curl called without -q first"
  [ -z "$(ls -A "$tmp/rt")" ] || fail "$n: work files left in RUNNER_TEMP"
}

# ---- dry run: GET only, plan text ----
reset; run || { cat "$tmp/o" >&2; fail "dry run (all absent) failed"; }
only_get || fail "dry run sent a non-GET request"
grep -q '^POST\|^PUT' "$S/reqs" && fail "dry run wrote"; noleak "dry run"
grep -qF -- "- Neon project casino-uat (aws-eu-central-1, Postgres 16): absent, would create" "$tmp/o" || { cat "$tmp/o"; fail "dry plan: neon line"; }
grep -qF -- "- Render casino-uat-backend (free, frankfurt): absent, would create from ghcr.io/gnovoab/casino-backend@$BD with non-secret env only, then write generated secrets one key per call and deploy by digest" "$tmp/o" || fail "dry plan: backend line"
grep -qF -- "- Render casino-uat-frontend (free, frankfurt): absent, would create from ghcr.io/gnovoab/casino-frontend@$FD" "$tmp/o" || fail "dry plan: frontend line"
grep -qF -- "- dry run: GET calls only, nothing created, no secret generated" "$tmp/o" || fail "dry plan: footer"
grep -qF '### UAT provision (dry_run=true)' "$tmp/ghs" || fail "summary heading"
[ "$(wc -l < "$S/reqs" | tr -d ' ')" = 5 ] || fail "dry run (all absent) should make 5 GET calls"
pass "dry run: GET only (organisations, projects, owners, two service lookups), plan printed, nothing sensitive, work files removed"
reset; present; run || { cat "$tmp/o" >&2; fail "dry run (present) failed"; }; only_get || fail "dry run wrote"; noleak "dry run present"
grep -qF -- "- Neon project casino-uat: present, kept" "$tmp/o" && grep -qF -- "casino-uat-backend: present, left untouched" "$tmp/o" || fail "present plan"
pass "dry run on an existing setup: exact-name match only (casino-uat-old ignored), everything left untouched"
# dry run status read of EXISTING services: the newest deploy only, GET only, nothing written, odd replies never echoed
BL="/services/srv-bk1/deploys?limit=1"; FL="/services/srv-fk1/deploys?limit=1"
reset; present; fx GET "$BL" 200 "[{\"deploy\":{\"id\":\"dep-b9\",\"status\":\"live\",\"trigger\":\"api\",\"image\":{\"ref\":\"ghcr.io/gnovoab/casino-backend@$BD\",\"sha\":\"$BD\"}},\"cursor\":\"c\"}]"
fx GET "$FL" 200 "[{\"deploy\":{\"id\":\"dep-f9\",\"status\":\"build_failed\",\"trigger\":\"api\",\"image\":{\"ref\":\"ghcr.io/gnovoab/casino-frontend@sha256:$(printf 'a%.0s' $(seq 64))\"}}}]"
run || { cat "$tmp/o" >&2; fail "dry run with deploy state failed"; }; only_get || fail "deploy state read must be GET only"; noleak "dry deploy state"
grep -qF -- "- Render casino-uat-backend: newest deploy dep-b9 is live (trigger api); image carries the dispatched digest" "$tmp/o" && grep -qF -- "- Render casino-uat-frontend: newest deploy dep-f9 is build_failed (trigger api); image does NOT carry the dispatched digest" "$tmp/o" || { cat "$tmp/o"; fail "deploy state lines"; }
grep -qxF "GET $BL" "$S/reqs" && grep -qxF "GET $FL" "$S/reqs" && ! grep -qE '^GET /services/srv-[a-z0-9]+/deploys/dep-' "$S/reqs" || fail "only the two list calls, no deploy-by-id read"
reset; present; run || fail "empty list dry run failed"; grep -qF -- "- Render casino-uat-backend: no deploy listed (or the reply is unreadable): state unknown" "$tmp/o" || fail "empty list is unknown, not live"
reset; present; fx GET "$BL" 200 'not json'; run || fail "unreadable list must not stop a dry run"; grep -qF -- "no deploy listed (or the reply is unreadable)" "$tmp/o" && ! grep -q BODYSENTINEL "$tmp/o" || fail "unreadable list"
reset; present; fx GET "$BL" 404 '{"message":"BODYSENTINEL"}'; run || fail "404 must not stop a dry run"; grep -qF -- "- Render casino-uat-backend: newest deploy not readable (HTTP 404)" "$tmp/o" && ! grep -q BODYSENTINEL "$tmp/o" || fail "404 text"
reset; present; fx GET "$BL" 200 '[{"deploy":{"id":"dep-b9","status":"::stop-commands::x"}}]'; run || fail "odd status must not stop a dry run"; ! grep -qF -- 'stop-commands' "$tmp/o" && grep -qF -- "unexpected shape; read the Render dashboard" "$tmp/o" || fail "odd status echoed"
reset; present; fx GET "$BL" 200 '[{"deploy":{"id":"dep-b9","status":"live"}}]'; run || fail "no image field failed"; grep -qF -- "dep-b9 is live (trigger not returned); image reference not returned (Proxy)" "$tmp/o" || fail "image not returned text"
reset; run || fail "absent dry run failed"; ! grep -q "deploys" "$S/reqs" || fail "absent services: no deploy read"
reset; present; DRY=false run || fail "real run on present setup failed"; ! grep -q "newest deploy" "$tmp/o" || fail "the status read is dry run only"
pass "dry run deploy state: newest deploy of an existing service read by the two already allowlisted list calls; live, failed, unknown and digest match reported; unreadable replies never stop or leak; real runs unchanged"

# ---- real run, all absent ----
keyof() { printf '%s' "$1" | tr -c 'A-Za-z0-9' _; }
putbody() { ls "$S"/bodies/*-PUT__services_srv_bk1_env_vars_"$1"; }
putval() { jq -r .value "$(putbody "$1")"; }
masks_ok() { # every line and the JSON-escaped form of each PEM and the pepper were masked, and none appear outside add-mask lines
  local k l esc
  for k in JWT_PRIVATE_KEY_PEM JWT_PUBLIC_KEY_PEM IDENTITY_HASH_PEPPER; do
    putval "$k" | while IFS= read -r l; do
      [ -z "$l" ] || grep -qxF "::add-mask::$l" "$tmp/o" || fail "$1: $k line not masked"; ! grep -vE '^::add-mask::' "$tmp/o" | grep -qF -- "$l" || fail "$1: $k line printed"; done
    esc="$(jq -c .value "$(putbody "$k")")"; esc="${esc#\"}"; esc="${esc%\"}"
    grep -qxF "::add-mask::$esc" "$tmp/o" || fail "$1: JSON-escaped form of $k not masked"
    ! grep -vE '^::add-mask::' "$tmp/o" | grep -qF -- "$esc" || fail "$1: JSON-escaped $k printed"
  done
  grep -qxF "::add-mask::$DBPASS" "$tmp/o" || fail "$1: db password not masked"
}
EXPECT_DBURL="jdbc:postgresql://$HOST/neondb?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory"
reset; DRY=false run || { cat "$tmp/o" >&2; fail "real run failed"; }; noleak "real run"
paste -sd' ' "$S/reqs" | tr -s ' ' > "$tmp/seq"
want="GET $OQ GET $PQ GET /owners?limit=20 GET /services?name=casino-uat-backend&limit=20 GET /services?name=casino-uat-frontend&limit=20 POST /projects GET /projects/$PID/endpoints GET /projects/$PID/connection_uri?database_name=neondb&role_name=neondb_owner&pooled=false POST /services PUT /services/srv-bk1/env-vars/DB_PASSWORD PUT /services/srv-bk1/env-vars/JWT_PRIVATE_KEY_PEM PUT /services/srv-bk1/env-vars/JWT_PUBLIC_KEY_PEM PUT /services/srv-bk1/env-vars/IDENTITY_HASH_PEPPER GET /services/srv-bk1/deploys/dep-b0 POST /services/srv-bk1/deploys POST /services GET /services/srv-fk1/deploys/dep-f0 POST /services/srv-fk1/deploys GET /services/srv-bk1/deploys/dep-b1 GET /services/srv-fk1/deploys/dep-f1"
[ "$(cat "$tmp/seq")" = "$want" ] || { cat "$tmp/seq"; fail "call sequence differs"; }
! grep -E '^(DELETE|PATCH)' "$S/reqs" | grep -q . || fail "no DELETE or PATCH"
b1="$S/bodies/$(grep -n '^POST /services$' "$S/reqs" | sed -n 1p | cut -d: -f1)-POST__services"; b2="$S/bodies/$(grep -n '^POST /services$' "$S/reqs" | sed -n 2p | cut -d: -f1)-POST__services"
jq -e --arg ref "ghcr.io/gnovoab/casino-backend@$BD" '.type == "web_service" and .name == "casino-uat-backend" and .ownerId == "tea-abc123" and .autoDeploy == "no" and .image.imagePath == $ref
  and .serviceDetails.plan == "free" and .serviceDetails.region == "frankfurt" and .serviceDetails.numInstances == 1' "$b1" > /dev/null || fail "backend create body"
# S14: the create body carries NO secret value
jq -e '[.envVars[].key] | sort == (["CASINO_ALLOWED_ORIGIN","CASINO_UAT_JWT_AUDIENCE","CASINO_UAT_JWT_ISSUER","DB_URL","DB_USER","PORT","SPRING_PROFILES_ACTIVE"] | sort)' "$b1" > /dev/null || fail "backend create env keys are not exactly the non-secret set"
! jq -e '.envVars[] | select(.key == "DB_PASSWORD" or .key == "JWT_PRIVATE_KEY_PEM" or .key == "JWT_PUBLIC_KEY_PEM" or .key == "IDENTITY_HASH_PEPPER")' "$b1" > /dev/null || fail "S14: a secret key is in the create body"
! grep -qF "$DBPASS" "$b1" "$b2" && ! grep -qF -- "$B" "$b1" "$b2" || fail "S14: a secret value is in a create body"
jq -e --arg u "$EXPECT_DBURL" '(.envVars[] | select(.key == "DB_URL").value) == $u and (.envVars[] | select(.key == "DB_USER").value) == "neondb_owner" and (.envVars[] | select(.key == "SPRING_PROFILES_ACTIVE").value) == "uat"
  and (.envVars[] | select(.key == "CASINO_ALLOWED_ORIGIN").value) == "https://casino-uat-frontend.onrender.com"' "$b1" > /dev/null || fail "backend env values (DB_URL has no credentials)"
[ "$(putval DB_PASSWORD)" = "$DBPASS" ] && [ "$(putval JWT_PRIVATE_KEY_PEM)" != "" ] || fail "secret PUT bodies"
putval JWT_PRIVATE_KEY_PEM | head -1 | grep -qx -- "$B PRIVATE KEY-----" || fail "private key is not PKCS8 PEM"
putval JWT_PUBLIC_KEY_PEM | head -1 | grep -qx -- "$B PUBLIC KEY-----" || fail "public key is not a PEM public key"
putval IDENTITY_HASH_PEPPER | grep -qE '^[A-Za-z0-9+/=]{64}$' || fail "pepper is not 64 base64 chars (48 bytes)"
jq -e --arg ref "ghcr.io/gnovoab/casino-frontend@$FD" '.name == "casino-uat-frontend" and .image.imagePath == $ref and .serviceDetails.plan == "free" and .serviceDetails.region == "frankfurt"
  and ([.envVars[].key] | sort) == ["BACKEND_HOST","CASINO_ALLOWED_ORIGIN","CASINO_ENVIRONMENT","PORT"]
  and (.envVars[] | select(.key == "BACKEND_HOST").value) == "casino-uat-backend.onrender.com"' "$b2" > /dev/null || fail "frontend create body"
jq -e --arg r "ghcr.io/gnovoab/casino-backend@$BD" '.imageUrl == $r' "$(ls "$S"/bodies/*POST__services_srv_bk1_deploys)" > /dev/null || fail "backend deploy body must carry the digest ref"
jq -e --arg r "ghcr.io/gnovoab/casino-frontend@$FD" '.imageUrl == $r' "$(ls "$S"/bodies/*POST__services_srv_fk1_deploys)" > /dev/null || fail "frontend deploy body must carry the digest ref"
masks_ok "real run"
grep -qxF "::add-mask::$RK" "$tmp/o" && grep -qxF "::add-mask::$NK" "$tmp/o" || fail "both keys must be masked"
grep -qF "result: frontend https://casino-uat-frontend.onrender.com" "$tmp/o" || fail "result line"
! grep -q '000000' "$tmp/o" || fail "double status"
grep -qF "Bearer $RK" "$S/stdin" || fail "render key must arrive on curl stdin"
pass "real run: create bodies with NO secret (S14), then four single-key PUTs, then one deploy by digest per service; masks per line and JSON-escaped; no leak; work files removed"

jq -e --arg o "$OID" '.project.org_id == $o and .project.name == "casino-uat"' "$S/bodies/"*"-POST__projects" > /dev/null || fail "Neon create body must carry the pinned org_id"
[ "$(grep -c '^GET /projects?' "$S/reqs")" = "$(grep -c "^GET /projects?org_id=$OID&" "$S/reqs")" ] || fail "every project list call must carry the org_id"
pass "Neon: organisation discovered by API, org_id on the list call and in the create body"

# ---- S15 partial failure: create succeeds, a PUT fails, the re-run writes nothing ----
reset; fx PUT /services/srv-bk1/env-vars/JWT_PRIVATE_KEY_PEM 500 '{"msg":"BODYSENTINEL"}'; DRY=false expect_fail "S15 PUT failure after create stops" "answered HTTP 500" run
grep -qF "a re-run will not write them; recovery needs force_rotate=true and a recorded owner decision" "$tmp/o" || fail "S15: recovery message missing"
! grep -q 'deploys' "$S/reqs" || fail "S15: no deploy after a failed secret write"
[ "$(grep -c '^PUT' "$S/reqs")" = 2 ] || fail "S15: stops at the first failed PUT"
reset; present; fx GET "/services?name=casino-uat-frontend&limit=20" 200 '[]'; printf '201\n%s\n' "$FCR" > "$S/r/POST__services__1"
DRY=false run || { cat "$tmp/o" >&2; fail "S15 re-run failed"; }; noleak "S15 re-run"
! grep -q '^PUT' "$S/reqs" && ! grep -q 'srv-bk1/deploys$' "$S/reqs" || fail "S15: a re-run must not write secrets or redeploy the backend"
! grep -q 'connection_uri' "$S/reqs" || fail "S15: a re-run must not fetch credentials"
pass "S15: create then PUT failure names force_rotate as the recovery; the re-run sends no PUT"

# ---- idempotent and force ----
reset; present; DRY=false run || { cat "$tmp/o" >&2; fail "idempotent run failed"; }; noleak "idempotent"; only_get || fail "existing setup must not be written without force"
! grep -q 'connection_uri\|ADD-MASK\|add-mask::-----' "$tmp/o" || fail "no secret may be generated or fetched when nothing is created"
pass "existing project and services: no write, no secret generated or fetched"
reset; present; DRY=true FORCE=true run || { cat "$tmp/o" >&2; fail "dry run with force_rotate failed"; }; only_get || fail "dry run with force_rotate wrote"; noleak "dry force"
grep -qF "would re-read DB credentials, regenerate the JWT key pair and pepper" "$tmp/o" && ! grep -q 'connection_uri' "$S/reqs" || fail "dry run with force_rotate: plan only"
pass "dry run plus force_rotate: GET only, plan says re-read DB credentials (no Neon reset)"
reset; present; fx GET "$PQ" 200 '{"projects":[]}'
run || fail "neon-absent dry run failed"; cp "$tmp/o" "$tmp/o.dry"; reset; present; fx GET "$PQ" 200 '{"projects":[]}'; DRY=false run || fail "neon-absent real run failed"
grep -qF -- "- Neon absent but backend present: needs force_rotate=true (owner decision)" "$tmp/o.dry" "$tmp/o" && only_get || fail "neon absent with a backend: dry and real must agree and write nothing"
pass "backend present, Neon absent: dry and real runs print the same plan line and create nothing"
reset; present; DRY=false FORCE=true run || { cat "$tmp/o" >&2; fail "force run failed"; }; noleak "force"
[ "$(grep -c '^POST' "$S/reqs")" = 1 ] && grep -q '^POST /services/srv-bk1/deploys$' "$S/reqs" && ! grep -q '^POST /services$' "$S/reqs" || fail "force redeploys by digest once, creates nothing"
grep '^PUT' "$S/reqs" | sed 's,.*/,,' | paste -sd' ' - > "$tmp/keys"
[ "$(cat "$tmp/keys")" = "DB_URL DB_USER DB_PASSWORD JWT_PRIVATE_KEY_PEM JWT_PUBLIC_KEY_PEM IDENTITY_HASH_PEPPER" ] || { cat "$tmp/keys"; fail "force: exactly the six keys, private key before public key"; }
! grep -qE '^PUT /services/srv-bk1/env-vars$' "$S/reqs" || fail "no replace-all PUT"
[ "$(putval DB_URL)" = "$EXPECT_DBURL" ] && [ "$(putval DB_USER)" = neondb_owner ] && [ "$(putval DB_PASSWORD)" = "$DBPASS" ] || fail "force: DB values"
jq -e --arg r "ghcr.io/gnovoab/casino-backend@$BD" '.imageUrl == $r' "$(ls "$S"/bodies/*POST__services_srv_bk1_deploys)" > /dev/null || fail "force deploy body must carry the digest ref"
! grep -q 'srv-fk1' "$S/reqs" || fail "force touches the backend only"
masks_ok "force"
pass "force_rotate: exactly six single-key PUTs on the backend, one deploy by digest, frontend untouched, PEMs masked per line and JSON-escaped"
reset; present; fx PUT /services/srv-bk1/env-vars/JWT_PUBLIC_KEY_PEM 500 '{"msg":"BODYSENTINEL"}'; DRY=false FORCE=true expect_fail "force partial failure stops" "answered HTTP 500" run
grep -qF "rotation incomplete: re-run with force_rotate=true" "$tmp/o" && ! grep -q 'deploys' "$S/reqs" || fail "force partial failure: message and no deploy"

# ---- refusals ----
reset; BD_IN=latest expect_fail "tag refused" "digest" run
reset; FD_IN="$BD" expect_fail "identical digests refused" "identical" run
reset; DRY=maybe expect_fail "dry_run must be a boolean" "dry_run must be true or false" run
reset; FORCE=yes expect_fail "force_rotate must be a boolean" "force_rotate must be true or false" run
reset; REF=refs/heads/x expect_fail "other ref refused" "refs/heads/main" run
reset; EN=false expect_fail "kill switch refused" "UAT_ENABLED" run
reset; EN=false RDBG=1 expect_fail "the guard runs before the debug check" "UAT_ENABLED" run
reset; RDBG=1 expect_fail "runner debug refused" "debug logging" run
reset; ASD=true expect_fail "step debug refused" "debug logging" run
reset; RK_IN="" expect_fail "missing render key refused" "RENDER_API_KEY" run
reset; NK_IN="short" expect_fail "malformed neon key refused" "NEON_API_KEY" run
[ ! -s "$S/reqs" ] || fail "refusals must send no request"
reset; fx GET "/owners?limit=20" 200 '[{"owner":{"id":"tea-a1"}},{"owner":{"id":"usr-b2"}}]'; expect_fail "two owners refused" "exactly one workspace owner" run
reset; fx GET "/services?name=casino-uat-frontend&limit=20" 200 '[{"service":{"id":"srv-fk1","name":"casino-uat-frontend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-frontend.onrender.com"}}}]'
expect_fail "frontend without backend refused" "without a backend" run
reset; present; fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"starter","url":"https://casino-uat-backend.onrender.com"}}}]'
expect_fail "paid plan refused" "not a free web service" run
reset; present; fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"url":"https://casino-uat-backend.onrender.com"}}}]'
expect_fail "plan absent is refused (no default to free)" "not a free web service" run
reset; present; fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-other","serviceDetails":{"plan":"free","url":"https://casino-uat-backend.onrender.com"}}}]'
expect_fail "service of another owner refused" "pinned owner" run
reset; fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","serviceDetails":{"plan":"free","url":"https://casino-uat-backend.onrender.com"}}}]'
expect_fail "service without ownerId refused" "pinned owner" run
reset; present; fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-backend-x1y2.onrender.com"}}}]'
expect_fail "url differing from the predicted one refused" "differs from the predicted" run
reset; fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"service":{"id":"srv-1","name":"casino-uat-backend","type":"web_service"}},{"service":{"id":"srv-2","name":"casino-uat-backend","type":"web_service"}}]'
expect_fail "duplicate names refused" "more than one Render service" run
reset; fx GET "/owners?limit=20" 401 '{"detail":"BODYSENTINEL unauthorized"}'; expect_fail "non-2xx stops without printing the body" "answered HTTP 401" run
reset; fx GET "/owners?limit=20" fail ''; expect_fail "transport failure stops without printing curl stderr" "answered HTTP 000" run
! grep -q '000000' "$tmp/o" || fail "transport failure printed a double status"
reset; fx GET "/projects/$PID/connection_uri?database_name=neondb&role_name=neondb_owner&pooled=false" 200 "{\"uri\":\"postgresql://neondb_owner:$DBPASS@ep-cool-darkness-a1b2c3-pooler.eu-central-1.aws.neon.tech/neondb\"}"
fx GET "/projects/$PID/endpoints" 200 '{"endpoints":[{"host":"ep-cool-darkness-a1b2c3-pooler.eu-central-1.aws.neon.tech"}]}'; DRY=false expect_fail "pooled host refused" "not a direct" run
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"build_failed"}'; DRY=false expect_fail "failed deploy stops" "ended as build_failed" run
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"live","image":{"ref":"ghcr.io/gnovoab/casino-backend@sha256:0000"}}'; DRY=false expect_fail "live deploy of another image refused" "does not carry" run
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 "{\"status\":\"live\",\"image\":{\"ref\":\"ghcr.io/gnovoab/casino-backend@$BD\"}}"; DRY=false run || { cat "$tmp/o" >&2; fail "live deploy with the right image failed"; }
grep -qF "image reference carries the digest" "$tmp/o" || fail "digest comparison not reported"
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"build_in_progress"}'; DRY=false expect_fail "deploy that never goes live stops" "not live after the wait" run
reset; fx GET "/projects/$PID/connection_uri?database_name=neondb&role_name=neondb_owner&pooled=false" 404 '{"message":"BODYSENTINEL"}'; DRY=false expect_fail "connection uri never ready stops" "connection_uri answered HTTP 404" run
# ---- Neon organisation discovery (Proxy: field names from memory of the public API) ----
O2=org-second-22222222; O3=org-third-33333333; HOLD="{\"projects\":[{\"id\":\"$PID\",\"name\":\"casino-uat\"}]}"
orgs() { local j="" o; for o in "$@"; do j="$j{\"id\":\"$o\"},"; done; fx GET "$OQ" 200 "{\"organizations\":[${j%,}]}"; }
pq() { printf '/projects?org_id=%s&search=casino-uat&limit=100' "$1"; }
reset; orgs "$OID" "$O2" "$O3"; fx GET "$(pq $OID)" 200 '{"projects":[]}'; fx GET "$(pq $O2)" 200 "$HOLD"; fx GET "$(pq $O3)" 200 '{"projects":[{"id":"x-1234","name":"casino-uat-old"}]}'
run || { cat "$tmp/o" >&2; fail "several organisations, one holds the project: failed"; }; only_get || fail "several orgs wrote"
grep -qF -- "- Neon project casino-uat: present, kept" "$tmp/o" && grep -qF "GET /projects?org_id=$O2&search=casino-uat&limit=100" "$S/reqs" || fail "the holder org is pinned and used"
[ "$(grep -c "^GET /projects?org_id=$O2&" "$S/reqs")" = 2 ] || fail "after discovery the pinned org is the only one used for the project list"
pass "several organisations: the one that holds casino-uat by exact name is chosen"
reset; orgs "$OID" "$O2"; fx GET "$(pq $OID)" 200 '{"projects":[]}'; fx GET "$(pq $O2)" 200 '{"projects":[]}'; expect_fail "several organisations, none holds it, stops" "none holds casino-uat: owner decision" run
only_get && [ "$(grep -c "^GET /projects?" "$S/reqs")" = 2 ] || fail "several none: only the two lookups, no create, no pin"
reset; orgs "$OID" "$O2"; fx GET "$(pq $OID)" 200 "$HOLD"; fx GET "$(pq $O2)" 200 "$HOLD"; expect_fail "several organisations hold it, stops" "more than one Neon organisation holds" run
reset; orgs; expect_fail "zero organisations stops" "no organisation: owner decision" run
[ "$(wc -l < "$S/reqs" | tr -d ' ')" = 1 ] || fail "zero orgs: nothing else is called"
reset; fx GET "$OQ" 200 '{"organizations":[{"id":"ORG/../x"}]}'; expect_fail "odd organisation id shape refused" "unexpected shape" run
reset; DRY=false run || { cat "$tmp/o" >&2; fail "real run failed"; }; ! grep -E '^(POST|PUT)' "$S/reqs" | grep -q 'organizations' || fail "no write to organisations"
reset; fx GET "$PQ" 400 '{"code":"","message":"MSGOK org_id is required","extra":"BODYSENTINEL"}'; expect_fail "neon 400 shows the message field only" "neon error message: MSGOK org_id is required" run
reset; fx GET "$PQ" 402 '{"message":"MSGOK payment required"}'; expect_fail "neon 402 stops with HTTP 402" "answered HTTP 402" run; grep -qF "MSGOK payment required" "$tmp/o" || fail "402 message missing"
reset; fx GET "/owners?limit=20" 401 "{\"message\":\"MSGOK $(printf 'ab %.0s' $(seq 100))\"}"; expect_fail "render message capped" "render error message: MSGOK ab" run
[ "$(grep 'render error message' "$tmp/o" | sed 's/^  render error message: //' | tr -d '\n' | wc -c | tr -d ' ')" = 200 ] || fail "the message must be capped at exactly 200 characters"
reset; fx GET "/owners?limit=20" 401 "{\"message\":\"echo $NK here\"}"; expect_fail "message containing a key is withheld" "answered HTTP 401" run; ! grep -q 'error message' "$tmp/o" || fail "key-bearing message printed"
reset; fx GET "/owners?limit=20" 401 '{"message":["BODYSENTINEL"]}'; expect_fail "non-string message ignored" "answered HTTP 401" run; ! grep -q 'error message' "$tmp/o" || fail "non-string message printed"
reset; fx PUT /services/srv-bk1/env-vars/JWT_PRIVATE_KEY_PEM 500 '{"message":"MSGOK"}'; DRY=false expect_fail "no message for a non-GET" "answered HTTP 500" run; ! grep -q 'error message' "$tmp/o" || fail "message printed for a PUT"
reset; fx GET "/projects/$PID/connection_uri?database_name=neondb&role_name=neondb_owner&pooled=false" 404 "{\"message\":\"MSGOK $DBPASS\"}"; DRY=false expect_fail "no message for connection_uri" "connection_uri answered HTTP 404" run; ! grep -q 'error message' "$tmp/o" || fail "message printed for connection_uri"
reset; fx GET /services/srv-bk1/deploys/dep-b1 404 "{\"message\":\"MSGOK\"}"; DRY=false expect_fail "failed deploy poll shows its message on stderr" "answered HTTP 404" run; grep -qF "render error message: MSGOK" "$tmp/o" || fail "deploy poll message missing"
pass "Neon organisation cases (one, several with holder, several none, several holding, zero); safe error message: shown capped at 200, never body, never secrets, never non-GET or connection_uri"
pass "refusals leak nothing (no key, password or response body in any failure)"

# ---- hardening (Security M1/L1, Principal items of #135/#136) ----
shown() { grep -v '^::add-mask::' "$tmp/o" | grep -qE '##\[|::'; } # a workflow command form outside the legitimate mask lines
reset; fx GET "/owners?limit=20" 401 '{"message":"MSGOK ##[stop-commands]x ::add-mask::y"}'; expect_fail "vendor workflow-command text is neutralised" "render error message: MSGOK stop-commandsx add-masky" run
! shown || fail "a ## or :: command form reached the log"
reset; fx GET "/owners?limit=20" 401 "{\"message\":\"echo ${NK:0:8} here\"}"; expect_fail "message with the first 8 characters of a key is withheld" "answered HTTP 401" run; ! grep -q 'error message' "$tmp/o" || fail "key prefix printed"
reset; fx GET "/owners?limit=20" 401 '{"message":"trace abcdefghij0123456789 end"}'; expect_fail "message with a 16+ character token is withheld" "answered HTTP 401" run; ! grep -q 'error message' "$tmp/o" || fail "long token printed"
reset; fx GET "/owners?limit=20" 401 '{"message":"short tokens only, ok"}'; expect_fail "short plain message is shown" "render error message: short tokens only, ok" run
mkdir -p "$tmp/sd"; printf 'GENSECRET-line-77\n' > "$tmp/sd/pepper"; printf '{"message":"bad GENSECRET-line-77 here"}' > "$tmp/msg.json"
[ -z "$(bash -c '. "$1"; S="$2"; safe_detail render "$3" /owners' _ "$LIB" "$tmp/sd" "$tmp/msg.json" 2>&1)" ] || fail "message containing a generated secret must be withheld"
printf '{"message":"bad but clean"}' > "$tmp/msg.json"
bash -c '. "$1"; S="$2"; safe_detail render "$3" /owners' _ "$LIB" "$tmp/sd" "$tmp/msg.json" 2>&1 | grep -qF 'render error message: bad but clean' || fail "the same function must print a clean message"
pass "error text: only the safe character set, no ## or :: form, key prefix, 16+ character token and generated secret withheld"
reset; fx GET "$OQ" 200 'not json at all'; expect_fail "non-JSON organisations reply stops" "Neon organisations reply has an unexpected shape" run
reset; fx GET "$OQ" 200 '{"organizations":{"id":"org-aaa-111"}}'; expect_fail "object instead of array stops" "organisations reply has an unexpected shape" run
reset; fx GET "$OQ" 200 '{"organizations":[{"id":""},{"name":"no id"}]}'; expect_fail "empty and missing organisation ids are filtered, none left" "no organisation: owner decision" run
reset; fx GET "$OQ" 200 "{\"organizations\":[{\"id\":\"\"},{\"id\":\"$OID\"}]}"; run || fail "an empty id next to a good one must not break the run"; only_get || fail "empty id case wrote"
reset; fx GET "$OQ" 200 '{"organizations":[{"id":"*"}]}'; expect_fail "glob character in an organisation id refused" "unexpected shape" run
reset; fx GET "$PQ" 200 'not json'; DRY=false expect_fail "non-JSON project list never means absent" "project list reply has an unexpected shape" run
! grep -q '^POST' "$S/reqs" || fail "a project list that cannot be read must not lead to a create"
reset; fx GET "$PQ" 200 '{"projects":null}'; DRY=false expect_fail "projects null never means absent" "project list reply has an unexpected shape" run; ! grep -q '^POST' "$S/reqs" || fail "create after projects null"
reset; orgs "$OID" "$O2"; fx GET "$(pq $OID)" 200 'oops'; fx GET "$(pq $O2)" 200 '{"projects":[]}'; expect_fail "jq failure on one organisation is not 'holds the project'" "project list reply has an unexpected shape" run
pass "unexpected JSON shapes (organisations and project list) stop the run; an unreadable list is never absent and never holds the project; empty ids filtered; glob id refused"
# the create body org check, in api itself (a body for another organisation, or with no pinned organisation, is refused before curl)
printf '{"project":{"name":"casino-uat","org_id":"org-other-999"}}' > "$tmp/cb.json"
reset; PATH="$tmp/bin:$PATH" DRY_RUN=false RENDER_API_KEY=$RK NEON_API_KEY=$NK bash -c '. "$1"; ORG_ID=org-aaa-111; api neon POST /projects /dev/null "$2"' _ "$LIB" "$tmp/cb.json" > "$tmp/o" 2>&1 && fail "a create for another organisation passed"
grep -qF "create refused: org_id is not the pinned Neon organisation" "$tmp/o" && [ ! -s "$S/reqs" ] || fail "create body org check must refuse before curl"
reset; PATH="$tmp/bin:$PATH" DRY_RUN=false RENDER_API_KEY=$RK NEON_API_KEY=$NK bash -c '. "$1"; ORG_ID=""; api neon POST /projects /dev/null "$2"' _ "$LIB" "$tmp/cb.json" > "$tmp/o" 2>&1 && fail "a create with no pinned organisation passed"
grep -qF "create refused" "$tmp/o" && [ ! -s "$S/reqs" ] || fail "empty pinned org must refuse the create"
pass "create body: org_id must equal the pinned organisation, refused before curl otherwise (also when none is pinned)"
# a stale answer file never survives a failed call
reset; fx GET "/owners?limit=20" 200 '{"message":"STALE"}'; PATH="$tmp/bin:$PATH" DRY_RUN=true RENDER_API_KEY=$RK NEON_API_KEY=$NK bash -c '. "$1"; api render GET "/owners?limit=20" "$2"' _ "$LIB" "$tmp/stale.json" > /dev/null
[ -s "$tmp/stale.json" ] || fail "the stub should have written the first answer"
fx GET "/owners?limit=20" fail ''; PATH="$tmp/bin:$PATH" DRY_RUN=true RENDER_API_KEY=$RK NEON_API_KEY=$NK bash -c '. "$1"; api render GET "/owners?limit=20" "$2"' _ "$LIB" "$tmp/stale.json" > /dev/null
[ ! -e "$tmp/stale.json" ] || fail "api must remove the response file before each curl"
pass "api removes the response file before each curl"
# real run order, the owner's other project present in the list: only casino-uat is ever created, nothing else is read or written
reset; fx GET "$PQ" 200 '{"projects":[{"id":"lively-lake-73860831","name":"lively-lake-73860831"}]}'; DRY=false run || { cat "$tmp/o" >&2; fail "real run with another project present failed"; }; noleak "real run beside another project"
paste -sd' ' "$S/reqs" | tr -s ' ' > "$tmp/seq"; [ "$(cat "$tmp/seq")" = "$want" ] || { cat "$tmp/seq"; fail "call sequence with another project present differs"; }
[ "$(grep -c '^POST /projects$' "$S/reqs")" = 1 ] && ! grep -q 'lively' "$S/reqs" "$S/bodies/"* || fail "another project must never be addressed or written"
jq -e --arg o "$OID" '.project.name == "casino-uat" and .project.org_id == $o' "$S/bodies/"*"-POST__projects" > /dev/null || fail "the create is casino-uat under the pinned organisation"
! grep -E '^(PUT|PATCH|DELETE)' "$S/reqs" | grep -q '/projects' || fail "no write to any project"
pass "real run beside an unrelated project: Neon create of casino-uat under the pinned organisation only, the other project is never addressed"
# S15 text applies to a failure of the backend create POST itself; the deploy stage text to deploy failures after the secrets
reset; printf '500\n{}\n' > "$S/r/POST__services__1"; DRY=false expect_fail "backend create failure carries the S15 recovery text" "answered HTTP 500" run
grep -qF "a re-run will not write them; recovery needs force_rotate=true and a recorded owner decision" "$tmp/o" || fail "S15 text missing after a failed backend create"
reset; fx POST /services/srv-bk1/deploys 500 '{}'; DRY=false expect_fail "backend deploy POST failure" "answered HTTP 500" run
grep -qF "backend secrets written, deploy by digest not confirmed: a re-run does not redeploy the backend (it creates only a missing frontend); redeploy through uat-deploy once the hooks are on uat" "$tmp/o" || fail "deploy stage text missing after a failed deploy POST"
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"build_failed"}'; DRY=false expect_fail "failed backend deploy" "ended as build_failed" run
grep -qF "deploy by digest not confirmed" "$tmp/o" || fail "deploy stage text missing after a failed wait"
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"build_in_progress"}'; DRY=false expect_fail "backend never live" "not live after the wait" run; grep -qF "deploy by digest not confirmed" "$tmp/o" || fail "deploy stage text missing after a timeout"
reset; DRY=false run || fail "the clean real run failed"; ! grep -q 'uat-provision: ' "$tmp/o" || fail "no recovery text on success"
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"::stop-commands::x"}'; DRY=false expect_fail "deploy status shape is validated before it is printed" "status has an unexpected shape" run
! shown || fail "a status was echoed with a command form"
pass "recovery texts: S15 on any failure after a backend create, deploy-not-confirmed from the secrets to the backend wait; deploy status validated"

# ---- deploy id robustness (real run 51212740151: deploy POST 202 with no id) ----
BL="/services/srv-bk1/deploys?limit=1"; FL="/services/srv-fk1/deploys?limit=1"
reset; fx POST /services/srv-bk1/deploys 202 ''; fx GET "$BL" 200 '[{"deploy":{"id":"dep-b0"},"cursor":"c"}]'; printf '200\n[{"deploy":{"id":"dep-b0"}}]\n' > "$S/r/GET__services_srv_bk1_deploys_limit_1__1"
printf '200\n[{"deploy":{"id":"dep-b9","status":"created"},"cursor":"c"}]\n' > "$S/r/GET__services_srv_bk1_deploys_limit_1__2"; fx GET /services/srv-bk1/deploys/dep-b9 200 '{"status":"live"}'
DRY=false run || { cat "$tmp/o" >&2; fail "202 with no id then list finds it: failed"; }; noleak "202 no id"
grep -qxF "GET $BL" "$S/reqs" && grep -qxF "GET /services/srv-bk1/deploys/dep-b9" "$S/reqs" && ! grep -qxF "GET /services/srv-bk1/deploys/dep-b1" "$S/reqs" || fail "the listed deploy id must be the one polled"
[ "$(grep -c "^GET $BL" "$S/reqs")" = 2 ] || fail "the first listing (the create-time deploy itself) must be skipped, then the next one used"
pass "deploy POST 202 without an id: the newest listed deploy newer than the create-time one is found and polled; no die"
reset; fx POST /services/srv-bk1/deploys 202 '{"note":"no id"}'; fx GET "$BL" 200 '[{"id":"dep-b7"}]'; fx GET /services/srv-bk1/deploys/dep-b7 200 '{"status":"live"}'
fx GET "/services/srv-bk1/deploys?limit=1" 200 '[{"id":"dep-b7"}]'; printf '200\n[]\n' > "$S/r/GET__services_srv_bk1_deploys_limit_1__1"
DRY=false run || { cat "$tmp/o" >&2; fail "list with a flat id shape failed"; }; grep -qxF "GET /services/srv-bk1/deploys/dep-b7" "$S/reqs" || fail "flat id shape not used"
pass "deploy list: the flat id shape works too; an empty first listing is retried"
reset; fx POST /services/srv-bk1/deploys 202 ''; fx GET "$BL" 200 '[]'; DRY=false expect_fail "202 with no id and an empty list stops" "no usable deploy id and no newer deploy is listed" run
grep -qF "deploy by digest not confirmed" "$tmp/o" && [ "$(grep -c "^GET $BL" "$S/reqs")" = 6 ] && ! grep -q 'srv-fk1' "$S/reqs" || fail "empty list: deploy STAGE text, six bounded retries, no frontend"
reset; fx POST /services/srv-bk1/deploys 202 ''; fx GET "$BL" 200 '{"oops":1}'; DRY=false expect_fail "an unreadable deploy list is a stop" "deploy list has an unexpected shape" run
reset; fx POST /services/srv-bk1/deploys 202 ''; fx GET "$BL" 200 '[{"id":"::stop-commands::x"}]'; DRY=false expect_fail "a deploy id of odd shape is a stop" "unexpected deploy id shape" run; ! shown || fail "odd id echoed"
pass "no usable deploy id after bounded retries stops with the deploy-stage text; unreadable list and odd ids stop"
# first deploy: Render's own create-time deploy ends failed, the run continues; a first deploy that never ends does not stop it either
reset; DRY=false run || { cat "$tmp/o" >&2; fail "first deploy failed: run should continue"; }; grep -qF "first deploy dep-b0 ended as build_failed: continuing" "$tmp/o" || fail "first deploy end state not reported"
grep -n '' "$S/reqs" | grep -E 'deploys/dep-b0|POST /services/srv-bk1/deploys' | cut -d: -f1 | paste -sd' ' - | awk '{ exit !($1 < $2) }' || fail "the first deploy must be settled before the deploy by digest"
reset; fx GET /services/srv-bk1/deploys/dep-b0 200 '{"status":"build_in_progress"}'; DRY=false run || { cat "$tmp/o" >&2; fail "first deploy never ends: run should continue"; }
grep -qF "first deploy dep-b0 still build_in_progress after the wait: continuing" "$tmp/o" && grep -q '^POST /services/srv-bk1/deploys$' "$S/reqs" || fail "a never-ending first deploy must not stop the run"
reset; printf '201\n%s\n' "$BSVC" > "$S/r/POST__services__1"; fx GET "$BL" 200 '[{"deploy":{"id":"dep-b0"}}]'; DRY=false run || { cat "$tmp/o" >&2; fail "first deploy from the list failed"; }
grep -qxF "GET /services/srv-bk1/deploys/dep-b0" "$S/reqs" || fail "without deployId in the create reply the newest listed deploy is the first deploy"
pass "first deploy: waited to an end state (failed, never ending, or found by list) before the deploy by digest, never a stop"
# S1: a create reply without deployId and a list that is still empty right after the create: three listings, then continue (never a stop)
reset; printf '201\n%s\n' "$BSVC" > "$S/r/POST__services__1"; printf '200\n[]\n' > "$S/r/GET__services_srv_bk1_deploys_limit_1__1"; printf '200\n[]\n' > "$S/r/GET__services_srv_bk1_deploys_limit_1__2"
printf '200\n[{"deploy":{"id":"dep-b0"}}]\n' > "$S/r/GET__services_srv_bk1_deploys_limit_1__3"
DRY=false run || { cat "$tmp/o" >&2; fail "late first listing failed"; }; grep -qxF "GET /services/srv-bk1/deploys/dep-b0" "$S/reqs" || fail "a first listing that appears on the third try must be the first deploy"
reset; printf '201\n%s\n' "$BSVC" > "$S/r/POST__services__1"; DRY=false run || { cat "$tmp/o" >&2; fail "empty listings must not stop the run"; }
grep -qF "no create-time deploy found after three listings: nothing to wait for" "$tmp/o" && [ "$(grep -c "^GET /services/srv-bk1/deploys?limit=1" "$S/reqs")" = 3 ] || fail "three listings, then continue"
# S3: a list reply of the wrong shape while looking for the first deploy is a stop with the deploy-stage text (as the docs say), never a silent continue
reset; printf '201\n%s\n' "$BSVC" > "$S/r/POST__services__1"; fx GET "/services/srv-bk1/deploys?limit=1" 200 '{"oops":1}'; DRY=false expect_fail "an unreadable list while settling the first deploy is a stop" "deploy list has an unexpected shape" run
grep -qF "deploy by digest not confirmed" "$tmp/o" && ! grep -q '^POST /services/srv-bk1/deploys$' "$S/reqs" || fail "first-deploy list failure: stage text and no deploy by digest"
# S4: a status reply that is not JSON has its own message
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 'not json'; DRY=false expect_fail "an unreadable status reply is named" "the status reply could not be read" run
# real run summary: what was found at the start is labelled, and what was done follows (no stale 'would create' alone)
reset; DRY=false run || fail "summary run failed"
grep -qF "Done in this run (the lines above describe what was found at the start):" "$tmp/o" && grep -qF -- "- Render casino-uat-frontend: created, deploy dep-f1 by digest confirmed live" "$tmp/o" && grep -qF -- "- Render casino-uat-backend: created, secrets written, deploy dep-b1 by digest confirmed live" "$tmp/o" || fail "real run summary must state what was done"
grep -qF -- "- Render casino-uat-frontend: created" "$tmp/ghs" || fail "step summary must carry the done lines"
reset; present; DRY=false run || fail "present summary run failed"; grep -qF -- "- Render casino-uat-frontend: present, left untouched" "$tmp/o" && ! grep -q "created" <(sed -n '/^Done in this run/,$p' "$tmp/o") || fail "nothing created: the done lines must say so"
# leading zero in DEADLINE_SECONDS is decimal, not an octal error
reset; DEADLINE_SECONDS=0900 run || { cat "$tmp/o" >&2; fail "leading-zero deadline failed"; }
pass "S1 three listings, S3 list failure is a stop, S4 unreadable status named, done lines in the real run summary, leading-zero deadline"
# frontend re-run path: backend and Neon present, frontend absent (the state after run 51212740151)
reset; present; fx GET "/services?name=casino-uat-frontend&limit=20" 200 '[]'; printf '201\n%s\n' "$FCR" > "$S/r/POST__services__1"; fx POST /services/srv-fk1/deploys 202 ''
printf '200\n[{"deploy":{"id":"dep-f0"}}]\n' > "$S/r/GET__services_srv_fk1_deploys_limit_1__1"; printf '200\n[{"deploy":{"id":"dep-f5"}}]\n' > "$S/r/GET__services_srv_fk1_deploys_limit_1__2"; fx GET /services/srv-fk1/deploys/dep-f5 200 '{"status":"live"}'
DRY=false run || { cat "$tmp/o" >&2; fail "frontend re-run failed"; }; noleak "frontend re-run"
paste -sd' ' "$S/reqs" | tr -s ' ' > "$tmp/seq"
[ "$(cat "$tmp/seq")" = "GET $OQ GET $PQ GET /owners?limit=20 GET /services?name=casino-uat-backend&limit=20 GET /services?name=casino-uat-frontend&limit=20 POST /services GET /services/srv-fk1/deploys/dep-f0 POST /services/srv-fk1/deploys GET $FL GET $FL GET /services/srv-fk1/deploys/dep-f5" ] || { cat "$tmp/seq"; fail "frontend re-run sequence"; }
! grep -q 'srv-bk1' "$S/reqs" && ! grep -q '^PUT\|^POST /projects\|connection_uri\|endpoints' "$S/reqs" || fail "frontend re-run: no PUT, no neon write or read, backend untouched and not waited"
[ "$(grep -c '^POST /services$' "$S/reqs")" = 1 ] || fail "frontend re-run creates exactly one service"
pass "frontend re-run (backend present): creates only the frontend, no PUT, no Neon create or credential call, no backend deploy or wait; a 202 with no id is resolved by the list"
reset; present; fx GET "/services?name=casino-uat-frontend&limit=20" 200 '[]'; printf '201\n%s\n' "$FCR" > "$S/r/POST__services__1"; fx POST /services/srv-fk1/deploys 202 ''; DRY=false expect_fail "frontend deploy without any listed id stops" "frontend: the deploy returned no usable deploy id" run
grep -qF "frontend step not confirmed: a re-run creates only a missing frontend" "$tmp/o" && ! grep -qF "recovery needs force_rotate" "$tmp/o" || fail "frontend stop must carry its own recovery text, not the S15 text"
reset; fx GET /services/srv-bk1/deploys/dep-b1 200 '{"status":"build_failed"}'; DRY=false expect_fail "backend wait failure after the frontend step keeps the backend text" "ended as build_failed" run
grep -qF "backend secrets written, deploy by digest not confirmed" "$tmp/o" || fail "backend wait text"
pass "frontend stop texts: own recovery text (no S15 text); a backend wait failure keeps the backend text"
# safe error message on the three POSTs only
reset; fx POST /projects 400 '{"message":"MSGOK org_id is invalid","x":"BODYSENTINEL"}'; DRY=false expect_fail "neon create POST error shows the safe message" "neon error message: MSGOK org_id is invalid" run
reset; printf '422\n{"message":"MSGOK name is taken"}\n' > "$S/r/POST__services__1"; DRY=false expect_fail "render create POST error shows the safe message" "render error message: MSGOK name is taken" run
reset; fx POST /services/srv-bk1/deploys 400 '{"message":"MSGOK bad image"}'; DRY=false expect_fail "render deploy POST error shows the safe message" "render error message: MSGOK bad image" run
reset; fx POST /projects 400 "{\"message\":\"echo $NK here\"}"; DRY=false expect_fail "a POST message with a key is withheld" "answered HTTP 400" run; ! grep -q 'error message' "$tmp/o" || fail "key in a POST message printed"
pass "safe error message: neon POST /projects, render POST /services and deploys only (never PUT), same filter"
# URL mismatch: its own STAGE text, not the S15 text
reset; printf '201\n%s\n' '{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-backend-x1y2.onrender.com"}}}' > "$S/r/POST__services__1"
DRY=false expect_fail "url mismatch after the backend create" "differs from the predicted" run
grep -qF "the run stopped at the url check, nothing was deleted" "$tmp/o" && ! grep -qF "recovery needs force_rotate" "$tmp/o" || fail "url mismatch must print its own STAGE text, not S15"
reset; present; fx GET "/services?name=casino-uat-backend&limit=20" 200 '[{"service":{"id":"srv-bk1","name":"casino-uat-backend","type":"web_service","ownerId":"tea-abc123","serviceDetails":{"plan":"free","url":"https://casino-uat-backend-x1y2.onrender.com"}}}]'
expect_fail "url mismatch before any write" "differs from the predicted" run; grep -qF "the run stopped at the url check" "$tmp/o" || fail "url STAGE text on the pre-flight check"
pass "url mismatch: its own recovery text first; the S15 text is not printed"
# neon create must carry a body
reset; PATH="$tmp/bin:$PATH" DRY_RUN=false RENDER_API_KEY=$RK NEON_API_KEY=$NK bash -c '. "$1"; ORG_ID=org-aaa-111; api neon POST /projects /dev/null' _ "$LIB" > "$tmp/o" 2>&1 && fail "an empty create body passed"
grep -qF "create refused: empty body" "$tmp/o" && [ ! -s "$S/reqs" ] || fail "an empty neon create body must be refused before curl"
pass "neon POST /projects with no body is refused before curl"
# overall deadline: a slow API stops the run with the stage text instead of a runner kill
reset; echo 9 > "$S/r/PUT__services_srv_bk1_env_vars_DB_PASSWORD__sleep"; DEADLINE_SECONDS=8 DRY=false expect_fail "overall deadline stops the run" "overall deadline reached" run
grep -qF "a re-run will not write them; recovery needs force_rotate=true" "$tmp/o" && ! grep -q 'deploys' "$S/reqs" || fail "deadline: stage text printed and no later call sent"
reset; DEADLINE_SECONDS=abc expect_fail "deadline must be a number" "DEADLINE_SECONDS must be a number" run
pass "overall deadline (SECONDS): stops before the next call with the STAGE text; input validated"

# ---- the allowlist itself (ids pinned to this run: backend srv-a1, frontend srv-f2, Neon project abc-123-45) ----
al() { PATH="$tmp/bin:$PATH" bash -c '. "$1"; shift; B_ID=srv-a1; F_ID=srv-f2; NEON_ID=abc-123-45; ORG_CAND=" org-aaa-111 "; allowed "$@"' _ "$LIB" "$@"; }
for c in "render GET /services?name=casino-uat-backend&limit=20" "render GET /services?name=casino-uat-frontend&limit=20" "render GET /owners?limit=20" "render POST /services" "render POST /services/srv-a1/deploys" "render POST /services/srv-f2/deploys" \
  "render GET /services/srv-a1/deploys/dep-b2" "render GET /services/srv-f2/deploys/dep-b2" "render GET /services/srv-a1/deploys?limit=1" "render GET /services/srv-f2/deploys?limit=1" "render PUT /services/srv-a1/env-vars/DB_URL" "neon GET /users/me/organizations" "neon GET /projects?org_id=org-aaa-111&search=casino-uat&limit=100" "neon POST /projects" "neon GET /projects/abc-123-45/endpoints" \
  "neon GET /projects/abc-123-45/connection_uri?database_name=neondb&role_name=neondb_owner&pooled=false"; do al $c || fail "allowlist wrongly refuses: $c"; done
for c in "render DELETE /services/srv-a1" "render PUT /services/srv-a1/env-vars" "render PUT /services/srv-a1/env-vars/PATH" "render PUT /services/srv-a1/env-vars/AWS_SECRET_KEY" "render PUT /services/srv-a1/env-vars/render_x" "render PUT /services/srv-f2/env-vars/DB_URL" \
  "render PUT /services/srv-zz9/env-vars/DB_URL" "render POST /services/srv-zz9/deploys" "render GET /services/srv-zz9/deploys/dep-b2" "render GET /services?name=other-service&limit=20" "render GET /services?name=casino-uat-backend-old&limit=20" \
  "render GET /services/srv-a1/env-vars" "render GET /services/srv-a1/env-vars/DB_URL" "render POST /services/srv-a1/suspend" "render POST /services/srv-a1/scale" "render POST /services/srv-a1/jobs" "render PATCH /services/srv-a1" "render GET /owners/tea-a1/members" \
  "render GET /billing" "render GET /services/srv-a1/deploys" "render GET /services/srv-zz9/deploys?limit=1" "render GET /services/srv-a1/deploys?limit=2" "render GET /services/srv-a1/deploys?limit=1&cursor=x" "render GET /services/srv-a1/deploys?limit=1/x" "neon GET /projects?search=casino-uat&limit=100" "neon GET /projects?org_id=org-zzz-999&search=casino-uat&limit=100" "neon GET /projects?org_id=org-aaa-111" "neon GET /users/me" "neon GET /users/me/organizations?x=1" "neon GET /organizations/org-aaa-111/api_keys" "neon POST /users/me/organizations" "neon DELETE /projects/abc-123-45" "neon GET /projects" "neon GET /projects/abc-123-45" "neon GET /projects/other-9999/endpoints" "neon GET /projects/abc-123-45/api_keys" \
  "neon GET /projects/abc-123-45/connection_uri?pooled=true" "neon GET /projects/other-9999/connection_uri?database_name=neondb&role_name=neondb_owner&pooled=false" "neon GET /api_keys" "neon POST /projects/abc-123-45/branches" "neon PATCH /projects/abc-123-45" \
  "neon POST /projects/abc-123-45/branches/br-1/roles/neondb_owner/reset_password" "render GET /../owners"; do
  ! al $c || fail "allowlist wrongly allows: $c"; done
! PATH="$tmp/bin:$PATH" bash -c '. "$1"; NEON_ID=""; allowed neon GET /projects//endpoints; allowed neon GET /projects/x-1234/endpoints' _ "$LIB" || fail "an unresolved Neon id must allow no project path"
! PATH="$tmp/bin:$PATH" bash -c '. "$1"; allowed render POST /services/srv-a1/deploys' _ "$LIB" || fail "with no resolved service every service path is refused"
pass "allowlist: only the listed calls on the ids resolved in this run; no DELETE/PATCH, no replace-all or read-back of env vars, no key outside ENV_KEYS, no suspend/scale/jobs/billing/members/keys, no pooled URI"
reset; DRY=true; ! PATH="$tmp/bin:$PATH" DRY_RUN=true RENDER_API_KEY=$RK NEON_API_KEY=$NK bash -c '. "$1"; api neon POST /projects /dev/null' _ "$LIB" > "$tmp/o" 2>&1 || true
grep -q 'dry run sends GET only' "$tmp/o" && [ ! -s "$S/reqs" ] || fail "api must refuse a write in dry run before curl"
pass "api refuses writes in dry run before curl is reached"
echo "ALL PASS"
