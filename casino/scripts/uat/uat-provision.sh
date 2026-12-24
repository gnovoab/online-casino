#!/usr/bin/env bash
# uat-provision helpers (ai-task-board#240, ADR-008 s2/s7) for .github/workflows/uat-provision.yml, tested offline by uat-provision.test.sh.
# Creates the hosted UAT by API: one Neon project, two Render web services (free, Frankfurt, image BY DIGEST). Holds the only account keys
# (environment `uat-provision`, never `uat`). Bash 3.2 compatible. Reuses guard, die, image_name (uat-release.sh) and validate_inputs (uat-deploy.sh).
# Controls (Security Reviewer, mandatory): hardcoded base URLs; curl --proto =https, no -L, no -v; keys only on curl stdin, never argv;
# responses go to files under the work dir and are never printed (only HTTP status and named non-secret fields); an allowlist of
# method+path (no DELETE, no replace-all env PUT, no env-var read-back, no jobs, no billing/members/keys) whose service and project ids are
# pinned to the ones this run resolved; the Render create body carries NO secret value (S14): secrets go afterwards one key per PUT, then one
# deploy by digest; generated secrets are masked line by line AND JSON-escaped at creation, go by file to Render, and never reach
# GITHUB_OUTPUT, GITHUB_ENV, summary, artifacts or logs; one read-only deploy list call (limit 1, resolved ids only) finds a deploy id a 202 did not name;
# an overall deadline (about 40 minutes, SECONDS) stops slow APIs with the recovery text; dry run (default) sends GET only. A re-run never writes secrets of an existing
# backend (S15); recovery is force_rotate=true plus a recorded owner decision.
. "$(dirname "${BASH_SOURCE[0]}")/uat-deploy.sh"
RENDER_BASE="https://api.render.com/v1"; NEON_BASE="https://console.neon.tech/api/v2"
BACKEND_NAME="casino-uat-backend"; FRONTEND_NAME="casino-uat-frontend"; RENDER_REGION="frankfurt"
NEON_PROJECT="casino-uat"; NEON_REGION="aws-eu-central-1"; NEON_PG=16; NEON_DB="neondb"; NEON_ROLE="neondb_owner"
UAT_ISSUER="casino-uat"; UAT_AUDIENCE="casino-uat-api"
# The only env var keys this tool may set on Render (create body and single-key PUT).
ENV_KEYS=" PORT SPRING_PROFILES_ACTIVE DB_URL DB_USER DB_PASSWORD JWT_PRIVATE_KEY_PEM JWT_PUBLIC_KEY_PEM IDENTITY_HASH_PEPPER CASINO_UAT_JWT_ISSUER CASINO_UAT_JWT_AUDIENCE CASINO_ALLOWED_ORIGIN BACKEND_HOST CASINO_ENVIRONMENT "
CREATE_PUT_KEYS="DB_PASSWORD JWT_PRIVATE_KEY_PEM JWT_PUBLIC_KEY_PEM IDENTITY_HASH_PEPPER"; FORCE_PUT_KEYS="DB_URL DB_USER $CREATE_PUT_KEYS"
PCOUNT=""; STAGE=""; B_ID=""; F_ID=""; NEON_ID=""; OWNER_ID=""; ORG_ID=""; ORG_CAND=""; FIRST=""; NEWEST=""; ST=""; POLLS=""; DEADLINE_AT=""
nap() { sleep "${NAP_SECONDS:-5}"; }
# pinned <srv-id>: the id is one of the two services this run resolved (or just created).
pinned() { [ -n "${1:-}" ] && { [ "$1" = "${B_ID:-}" ] || [ "$1" = "${F_ID:-}" ]; }; }
# allowed <render|neon> <method> <path>: the complete list of calls this tool can make. Anything else is refused before curl runs.
# Service ids, the Neon project id and the env-var target are pinned to the ids resolved in this run (B_ID, F_ID, NEON_ID).
allowed() {
  local re p="$3"
  case "$1 $2" in
    "render GET")
      re='^/(services\?name=(casino-uat-backend|casino-uat-frontend)&limit=20|owners\?limit=20)$'; [[ "$p" =~ $re ]] && return 0
      re='^/services/(srv-[a-z0-9]+)/deploys(/dep-[a-z0-9]+|\?limit=1)$'; [[ "$p" =~ $re ]] && pinned "${BASH_REMATCH[1]}"; return ;;
    "render POST")
      [ "$p" = /services ] && return 0
      re='^/services/(srv-[a-z0-9]+)/deploys$'; [[ "$p" =~ $re ]] && pinned "${BASH_REMATCH[1]}"; return ;;
    "render PUT") re='^/services/(srv-[a-z0-9]+)/env-vars/([A-Z_]+)$'; [[ "$p" =~ $re ]] && [ "${BASH_REMATCH[1]}" = "${B_ID:-}" ] && [[ "$ENV_KEYS" == *" ${BASH_REMATCH[2]} "* ]]; return ;;
    "neon GET")
      [ "$p" = /users/me/organizations ] && return 0
      re='^/projects\?org_id=([a-z0-9-]+)&search=casino-uat&limit=100$'; [[ "$p" =~ $re ]] && { [[ "${ORG_CAND:-}" == *" ${BASH_REMATCH[1]} "* ]]; return; }
      re='^/projects/([a-z0-9-]+)/(endpoints|connection_uri\?database_name=neondb&role_name=neondb_owner&pooled=false)$'
      [[ "$p" =~ $re ]] && [ -n "${NEON_ID:-}" ] && [ "${BASH_REMATCH[1]}" = "$NEON_ID" ]; return ;;
    "neon POST") [ "$p" = /projects ] ;;
    *) return 1 ;;
  esac
}
# api <render|neon> <GET|POST|PUT> <path> <outfile> [bodyfile]: prints the HTTP status only. The key goes to curl on stdin, never argv;
# curl stderr and the body are withheld (the body is only in <outfile>).
api() { # the -w output is the only status source: it is 000 on a transport failure
  local svc="$1" m="$2" p="$3" out="$4" body="${5:-}" base key code
  allowed "$svc" "$m" "$p" || die "call refused by the allowlist: $svc $m ${p%%\?*}"
  [ -z "$DEADLINE_AT" ] || [ "$SECONDS" -lt "$DEADLINE_AT" ] || die "overall deadline reached (about 40 minutes): stopped before completion, no further call sent"
  [ "$DRY_RUN" = false ] || [ "$m" = GET ] || die "dry run sends GET only: refused $svc $m"
  [ "$svc $m $p" != "neon POST /projects" ] || { [ -n "$body" ] || die "create refused: empty body"
    jq -e --arg o "${ORG_ID:-}" '$o != "" and .project.org_id == $o' "$body" > /dev/null || die "create refused: org_id is not the pinned Neon organisation"; }
  [ "$svc $m $p" != "render POST /services" ] || jq -e --arg o "${OWNER_ID:-}" '.ownerId == $o and .image.ownerId == $o' "$body" > /dev/null || die "create refused: ownerId is not the pinned Render owner"
  case "$svc" in render) base="$RENDER_BASE"; key="$RENDER_API_KEY" ;; *) base="$NEON_BASE"; key="$NEON_API_KEY" ;; esac
  [ "$out" = /dev/null ] || rm -f "$out" # a transport failure must never leave a stale answer for the next jq read
  if [ -n "$body" ]; then
    code="$(printf 'header = "Authorization: Bearer %s"\nheader = "Accept: application/json"\nheader = "Content-Type: application/json"\n' "$key" \
      | curl -q -sS -K - --proto =https --tlsv1.2 --max-time 60 -X "$m" --data-binary @"$body" -o "$out" -w '%{http_code}' "$base$p" 2> /dev/null || true)"
  else
    code="$(printf 'header = "Authorization: Bearer %s"\nheader = "Accept: application/json"\n' "$key" \
      | curl -q -sS -K - --proto =https --tlsv1.2 --max-time 60 -X "$m" -o "$out" -w '%{http_code}' "$base$p" 2> /dev/null || true)"
  fi
  [[ "$code" =~ ^[0-9]{3}$ ]] || code=000; echo "$code"
}
# call <svc> <method> <path> <outfile> [bodyfile]: api that must answer 2xx; logs "svc METHOD path-without-query -> status".
call() {
  local code; code="$(api "$@")"; echo "  $1 $2 ${3%%\?*} -> $code"
  [[ "$code" =~ ^2[0-9][0-9]$ ]] || { [ "$2" = PUT ] || safe_detail "$1" "$4" "$3"; die "$1 $2 ${3%%\?*} answered HTTP $code (detail withheld)"; }
}
# safe_detail <svc> <outfile> <path>: after a FAILED GET or one of the three POSTs the allowlist has (neon /projects, render /services, render deploys; error replies carry no secret), prints the provider's error "message" field (nothing else of the body) to stderr:
# only [A-Za-z0-9 .,;_()/=+-] kept (no colon, hash or bracket, so no workflow command can form), capped at 200 characters, and withheld when it contains
# either account key, the first 8 characters of either key, any generated secret line or any token of 16 or more [A-Za-z0-9_.-]. Never for
# connection_uri (it carries the password), never for a PUT (call checks), never the raw body.
safe_detail() {
  local m c s f l; [[ "$3" != *connection_uri* ]] || return 0
  m="$(jq -r '.message? | strings' "$2" 2> /dev/null | head -c 4000)" || return 0; c="$(printf '%s' "$m" | LC_ALL=C tr -cd '[:alnum:] .,;_()/=+-')"; [ -n "$c" ] || return 0
  for s in "${RENDER_API_KEY:-}" "${NEON_API_KEY:-}"; do [ -z "$s" ] || { [[ "$m$c" != *"$s"* && "$m$c" != *"${s:0:8}"* ]] || return 0; }; done
  ! printf '%s' "$c" | grep -qE '[A-Za-z0-9_.-]{16,}' || return 0
  for f in "${S:-/nonexistent}"/*; do [ -f "$f" ] || continue
    while IFS= read -r l || [ -n "$l" ]; do [ "${#l}" -lt 8 ] || [[ "$m$c" != *"$l"* ]] || return 0; done < "$f"; done
  echo "  $1 error message: $(printf '%s' "$c" | cut -c1-200)" >&2
}
refuse_debug() {
  [ "${RUNNER_DEBUG:-}" != 1 ] && [ "${ACTIONS_STEP_DEBUG:-}" != true ] && [[ $- != *x* ]] || die "debug logging or xtrace is on: refused (it could expose a secret); turn ACTIONS_STEP_DEBUG and RUNNER_DEBUG off"
}
mask_json() { local j; j="$(jq -Rs 'rtrimstr("\n")' "$1")"; j="${j#\"}"; j="${j%\"}"; [ -z "$j" ] || printf '::add-mask::%s\n' "$j"; } # the form inside a JSON request body
mask_lines() { local l; while IFS= read -r l || [ -n "$l" ]; do [ -z "$l" ] || printf '::add-mask::%s\n' "$l"; done < "$1"; }
bool() { [[ "${2:-}" =~ ^(true|false)$ ]] || die "$1 must be true or false"; }
note() { echo "- $*" >> "$W/plan.md"; }
# proj_count <file>: sets PCOUNT to the number of projects named NEON_PROJECT in a Neon project list; stops on any other reply shape (a jq failure is never "holds it" or "absent").
proj_count() {
  jq -e '.projects | type == "array"' "$1" > /dev/null 2>&1 || die "Neon project list reply has an unexpected shape: nothing was created"
  PCOUNT="$(jq -r --arg n "$NEON_PROJECT" '[.projects[] | select(.name? == $n)] | length' "$1")" || die "Neon project list could not be read"
}
# neon_org: the Neon account is organisation based (GET /projects needs org_id; verified by dry run 51204919195). Sets ORG_ID by API: the one organisation, or when
# several the one that already holds the project by name; zero, several with none, or several holding it: stop for the owner (no guessing). Then pinned for the run.
neon_org() {
  local o first="" list="" hits=0 hit="" n=0
  call neon GET /users/me/organizations "$W/no.json"
  jq -e '.organizations | type == "array"' "$W/no.json" > /dev/null 2>&1 || die "Neon organisations reply has an unexpected shape"
  while IFS= read -r o; do
    [ -n "$o" ] || continue
    [[ "$o" =~ ^[a-z0-9-]{4,64}$ ]] || die "Neon organisation id has an unexpected shape"
    [ -n "$first" ] || first="$o"; list="$list$o"$'\n'; ORG_CAND="$ORG_CAND $o "; n=$((n + 1))
  done < <(jq -r '.organizations[] | (.id? // empty) | strings' "$W/no.json")
  [ "$n" -gt 0 ] || die "the Neon key sees no organisation: owner decision needed, nothing was created"
  if [ "$n" = 1 ]; then ORG_ID="$first"
  else
    while IFS= read -r o <&3; do
      [ -n "$o" ] || continue
      call neon GET "/projects?org_id=$o&search=$NEON_PROJECT&limit=100" "$W/np.json"
      proj_count "$W/np.json"; [ "$PCOUNT" = 0 ] || { hits=$((hits + 1)); hit="$o"; }
    done 3<<< "$list"
    [ "$hits" -ge 1 ] || die "the Neon key sees $n organisations and none holds $NEON_PROJECT: owner decision needed (no guess, nothing created)"
    [ "$hits" = 1 ] || die "more than one Neon organisation holds $NEON_PROJECT: owner decision needed"
    ORG_ID="$hit"
  fi
  ORG_CAND=" $ORG_ID "
}
# neon_find: sets NEON_ID (empty if absent) in the pinned organisation; exactly one exact-name match or none. Only a project named exactly NEON_PROJECT is ever
# read further or written; any other project of the account (for example the owner's generated-name one) is never touched.
neon_find() {
  local cnt
  call neon GET "/projects?org_id=$ORG_ID&search=$NEON_PROJECT&limit=100" "$W/np.json"
  proj_count "$W/np.json"; cnt="$PCOUNT"; [ "$cnt" -le 1 ] || die "more than one Neon project named $NEON_PROJECT"
  NEON_ID="$(jq -r --arg n "$NEON_PROJECT" '[.projects[] | select(.name? == $n) | .id? // empty | strings] | (.[0] // "")' "$W/np.json")"
  if [ "$cnt" = 1 ]; then [[ "$NEON_ID" =~ ^[a-z0-9-]{4,64}$ ]] || die "Neon project id has an unexpected shape"; fi
}
# render_find <backend|frontend>: sets <PFX>_ID and <PFX>_URL by exact-name lookup; refuses a service that is not an explicitly free web service of the pinned owner.
render_find() {
  local name pfx f; [ "$1" = backend ] && { name="$BACKEND_NAME"; pfx=B; } || { name="$FRONTEND_NAME"; pfx=F; }
  f="$W/rs-$1.json"; call render GET "/services?name=$name&limit=20" "$f"
  local r; r="$(jq -r --arg n "$name" --arg o "$OWNER_ID" '[.[]?.service | select(.name == $n)] | if length > 1 then "MANY" elif length == 0 then "" else
    (.[0] | if .type != "web_service" or .serviceDetails.plan != "free" or .ownerId != $o then "BAD" else "\(.id) \(.serviceDetails.url // "")" end) end' "$f")"
  [ "$r" != MANY ] || die "more than one Render service named $name"
  [ "$r" != BAD ] || die "Render service $name is not a free web service of the pinned owner (plan and ownerId must be explicit): refused"
  [ -z "$r" ] || [[ "$r" =~ ^srv-[a-z0-9]+\ https://[a-z0-9-]+\.onrender\.com$ ]] || die "$name: unexpected service id or url shape"
  printf -v "${pfx}_ID" '%s' "${r%% *}"; printf -v "${pfx}_URL" '%s' "${r#* }"
}
# gen_secrets: JWT key pair, pepper, masked line by line right after creation; values live only in files under $S (deleted at exit).
gen_secrets() {
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$S/jwt-private.pem" 2> /dev/null || die "cannot generate the JWT key pair"
  openssl rsa -pubout -in "$S/jwt-private.pem" -out "$S/jwt-public.pem" 2> /dev/null || die "cannot derive the JWT public key"
  openssl rand -base64 48 | tr -d '\n' > "$S/pepper" || die "cannot generate the pepper"
  mask_lines "$S/jwt-private.pem"; mask_lines "$S/jwt-public.pem"; mask_lines "$S/pepper"
  mask_json "$S/jwt-private.pem"; mask_json "$S/jwt-public.pem"; mask_json "$S/pepper"
}
# neon_connection: direct (not pooled) connection, parsed into DB_URL (jdbc, no userinfo; sslmode=verify-full as UatStartupValidator requires, with the
# allowed sslfactory DefaultJavaSSLFactory so the JDK truststore is used: the default LibPQFactory would need a root.crt the image lacks. Proxy until first run),
# DB_USER, and the password file. The URI is masked the moment it is read and never printed.
neon_connection() {
  local i code uri re host; code=000
  call neon GET "/projects/$NEON_ID/endpoints" "$W/ne.json"
  [ "$(jq '.endpoints | length' "$W/ne.json")" = 1 ] || die "Neon project must have exactly one endpoint"
  host="$(jq -r '.endpoints[0].host // empty' "$W/ne.json")"
  for i in 1 2 3 4 5 6 7 8; do
    code="$(api neon GET "/projects/$NEON_ID/connection_uri?database_name=$NEON_DB&role_name=$NEON_ROLE&pooled=false" "$W/nc.json")"
    [[ "$code" =~ ^2[0-9][0-9]$ ]] && break; nap
  done
  echo "  neon GET /projects/<id>/connection_uri -> $code"; [[ "$code" =~ ^2[0-9][0-9]$ ]] || die "Neon connection_uri answered HTTP $code (detail withheld)"
  uri="$(jq -r '.uri // empty' "$W/nc.json")"; rm -f "$W/nc.json"
  [ -z "$uri" ] || printf '::add-mask::%s\n' "$uri"
  re='^postgres(ql)?://([A-Za-z0-9_]+):([^@/:?#[:space:]]+)@([a-z0-9.-]+)(:[0-9]+)?/([A-Za-z0-9_]+)(\?.*)?$'
  [[ "$uri" =~ $re ]] || die "Neon connection uri has an unexpected shape (detail withheld)"
  printf '::add-mask::%s\n' "${BASH_REMATCH[3]}"; printf '%s' "${BASH_REMATCH[3]}" > "$S/dbpass"; mask_json "$S/dbpass"
  DB_USER="${BASH_REMATCH[2]}"; host="${BASH_REMATCH[4]}"
  [ "${BASH_REMATCH[6]}" = "$NEON_DB" ] && [ "$DB_USER" = "$NEON_ROLE" ] || die "Neon database or role differs from the expected names"
  [[ "$host" =~ ^ep-[a-z0-9-]+\.([a-z0-9-]+\.){1,2}aws\.neon\.tech$ && "$host" != *-pooler* ]] || die "Neon host is not a direct ep-*.aws.neon.tech endpoint"
  [ "$host" = "$(jq -r '.endpoints[0].host // empty' "$W/ne.json")" ] || die "connection host differs from the project endpoint"
  DB_URL="jdbc:postgresql://$host/$NEON_DB?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory"
}
# neon_ensure: create the project only if absent (real run), then read the direct connection.
neon_ensure() {
  if [ -z "$NEON_ID" ]; then
    jq -n --arg n "$NEON_PROJECT" --arg r "$NEON_REGION" --argjson v "$NEON_PG" --arg o "$ORG_ID" '{project: {name: $n, region_id: $r, pg_version: $v, org_id: $o}}' > "$W/neon-create.json"
    call neon POST /projects "$W/np-create.json" "$W/neon-create.json"
    NEON_ID="$(jq -r '.project.id // empty' "$W/np-create.json")"; [[ "$NEON_ID" =~ ^[a-z0-9-]{4,64}$ ]] || die "Neon create returned no usable project id"
    jq -r '.. | .password? // empty' "$W/np-create.json" 2> /dev/null | while IFS= read -r l; do printf '::add-mask::%s\n' "$l"; done
    rm -f "$W/np-create.json"
  fi
  neon_connection
}
# backend_env: NON-secret values only (S14). DB_URL has no credentials. The secrets go afterwards, one key per PUT (put_keys).
backend_env() {
  jq -n --arg dburl "$DB_URL" --arg dbuser "$DB_USER" --arg iss "$UAT_ISSUER" --arg aud "$UAT_AUDIENCE" --arg origin "https://$FRONTEND_NAME.onrender.com" '[
    {key: "PORT", value: "8080"}, {key: "SPRING_PROFILES_ACTIVE", value: "uat"}, {key: "DB_URL", value: $dburl}, {key: "DB_USER", value: $dbuser},
    {key: "CASINO_UAT_JWT_ISSUER", value: $iss}, {key: "CASINO_UAT_JWT_AUDIENCE", value: $aud}, {key: "CASINO_ALLOWED_ORIGIN", value: $origin}]'
}
frontend_env() {
  jq -n --arg bh "$BACKEND_NAME.onrender.com" --arg origin "https://$FRONTEND_NAME.onrender.com" \
    '[{key: "PORT", value: "8080"}, {key: "BACKEND_HOST", value: $bh}, {key: "CASINO_ALLOWED_ORIGIN", value: $origin}, {key: "CASINO_ENVIRONMENT", value: "uat"}]'
}
# render_create <backend|frontend>: image BY DIGEST only (re-checked here), free plan, Frankfurt, no auto deploy, NO secret value in the body (S14).
# Sets <PFX>_ID and <PFX>_URL. The create may start its own first deploy (it fails on the backend before its secrets exist); the explicit deploy after the writes is the one waited on.
render_create() {
  local name ref hc pfx f sid; ref="$(image_name "$1")@$([ "$1" = backend ] && echo "$BACKEND_DIGEST" || echo "$FRONTEND_DIGEST")"
  [[ "$ref" =~ @sha256:[0-9a-f]{64}$ ]] || die "$1: image is not by digest: refused"
  if [ "$1" = backend ]; then name="$BACKEND_NAME"; hc=/actuator/health; pfx=B; backend_env > "$W/env.json"; else name="$FRONTEND_NAME"; hc=/healthz; pfx=F; frontend_env > "$W/env.json"; fi
  jq -e --arg ks "$CREATE_PUT_KEYS" '[.[].key] | all(. as $k | ($ks | split(" ") | index($k)) == null)' "$W/env.json" > /dev/null || die "$1: create body would carry a secret value: refused"
  jq -n --arg n "$name" --arg o "$OWNER_ID" --arg ref "$ref" --arg reg "$RENDER_REGION" --arg hc "$hc" --slurpfile env "$W/env.json" '{type: "web_service", name: $n, ownerId: $o, autoDeploy: "no",
    image: {ownerId: $o, imagePath: $ref}, envVars: $env[0], serviceDetails: {plan: "free", region: $reg, runtime: "image", healthCheckPath: $hc, numInstances: 1}}' > "$W/create-$1.json"
  rm -f "$W/env.json"; f="$W/rc-$1.json"; call render POST /services "$f" "$W/create-$1.json"; rm -f "$W/create-$1.json"
  sid="$(jq -r '.service.id // empty' "$f")"; [[ "$sid" =~ ^srv-[a-z0-9]+$ ]] || die "$1: create returned no usable service id"
  printf -v "${pfx}_ID" '%s' "$sid"; printf -v "${pfx}_URL" '%s' "$(jq -r '.service.serviceDetails.url // empty' "$f")"
  FIRST="$(jq -r '.deployId // .deploy.id // empty | strings' "$f" 2> /dev/null || true)"; [[ "$FIRST" =~ ^dep-[a-z0-9]+$ ]] || FIRST="" # Render's own create-time deploy, when the reply names it
}
# url_check <backend|frontend>: the predicted host (which the env vars were built from) must be the real one; otherwise stop for the owner.
url_check() {
  local want got; [ "$1" = backend ] && { want="https://$BACKEND_NAME.onrender.com"; got="$B_URL"; } || { want="https://$FRONTEND_NAME.onrender.com"; got="$F_URL"; }
  [ "$got" = "$want" ] || { STAGE="$1 service url differs from the predicted one: the run stopped at the url check, nothing was deleted and no later step ran; owner decision needed: remove the stray service in the Render dashboard, then decide a new name in a PR"; die "$1 service url differs from the predicted $want (name taken on Render?): the environment values built from it are wrong; owner decision needed, nothing was deleted"; }
}
# poll_budget: sets POLLS from WAIT_POLLS (at most 3 digits). poll_status <srv id> <deploy id>: sets ST to the validated status of one deploy (GET of that deploy only).
poll_budget() { POLLS="${WAIT_POLLS:-60}"; [[ "$POLLS" =~ ^[0-9]{1,3}$ ]] || die "WAIT_POLLS must be a number of at most 3 digits"; }
poll_status() {
  call render GET "/services/$1/deploys/$2" "$W/wd.json" > "$W/wd.log"
  ST="$(jq -r '.status // "unknown" | strings' "$W/wd.json" 2> /dev/null)" || die "deploy $2: the status reply could not be read (detail withheld)"
  [[ "$ST" =~ ^[a-z_]+$ ]] || die "deploy $2: the status has an unexpected shape (detail withheld)"
}
# newest_deploy <srv id>: the one read-only list call (limit 1, resolved service only). Sets NEWEST to the newest deploy id, "" when the list is empty.
newest_deploy() {
  call render GET "/services/$1/deploys?limit=1" "$W/dl.json"
  jq -e 'type == "array"' "$W/dl.json" > /dev/null 2>&1 || die "Render deploy list has an unexpected shape (detail withheld)"
  NEWEST="$(jq -r '[.[]? | (.deploy.id? // .id? // empty) | strings] | (.[0] // "")' "$W/dl.json")"
  [ -z "$NEWEST" ] || [[ "$NEWEST" =~ ^dep-[a-z0-9]+$ ]] || die "Render deploy list: unexpected deploy id shape (detail withheld)"
}
# settle_first <srv id>: Render may start its own deploy at create (FIRST from the create reply, else the newest listed). Wait for it to reach an end state, bounded by the
# poll budget, and CONTINUE whatever the end state (a first deploy of a backend without secrets is expected to fail); the deploy by digest that follows is the one confirmed.
settle_first() {
  local i last=""; poll_budget
  # a listing right after the create may still be empty: three listings, a nap between (a list reply of the wrong shape stops the run, as in deploy_digest)
  for i in 1 2 3; do [ -n "$FIRST" ] && break; newest_deploy "$1"; FIRST="$NEWEST"; [ -n "$FIRST" ] || [ "$i" = 3 ] || nap; done
  [ -n "$FIRST" ] || { echo "  no create-time deploy found after three listings: nothing to wait for"; return 0; }
  for i in $(seq 1 "$POLLS"); do
    poll_status "$1" "$FIRST"; [ "$ST" = "$last" ] || { echo "  first deploy $FIRST: $ST"; last="$ST"; }
    case "$ST" in live | build_failed | update_failed | pre_deploy_failed | canceled | deactivated) echo "  first deploy $FIRST ended as $ST: continuing"; return 0 ;; esac
    nap
  done
  echo "  first deploy $FIRST still $last after the wait: continuing"
}
# wait_deploy <service id> <deploy id> <digest>: poll the deploy status; prints status changes only. When live, the deploy image reference is
# compared with the digest if the API returns it (Proxy: the field name is unverified).
wait_deploy() {
  local i img last=""; poll_budget
  for i in $(seq 1 "$POLLS"); do
    poll_status "$1" "$2"; [ "$ST" = "$last" ] || { echo "  deploy $2: $ST"; last="$ST"; }
    case "$ST" in
      live) img="$(jq -r '[.image.ref?, .image.sha?, .imageUrl?] | map(select(type == "string")) | join(" ")' "$W/wd.json")"
        if [ -z "$img" ]; then echo "  deploy $2: image reference not returned by the API (Proxy), digest not re-checked"
        elif [[ "$img" == *"$3"* ]]; then echo "  deploy $2: image reference carries the digest (Proxy)"
        else die "deploy $2 is live but its image reference does not carry $3"; fi
        return 0 ;;
      build_failed | update_failed | pre_deploy_failed | canceled | deactivated) die "deploy $2 ended as $ST" ;;
    esac
    nap
  done
  die "deploy $2 not live after the wait (still $last)"
}
# put_keys <KEY>...: one allowlisted single-key PUT per key on the backend (never replace-all); values by file, bodies never printed.
put_keys() {
  local k f
  for k in "$@"; do
    case "$k" in
      DB_URL) jq -n --arg val "$DB_URL" '{value: $val}' > "$W/put.json" ;;
      DB_USER) jq -n --arg val "$DB_USER" '{value: $val}' > "$W/put.json" ;;
      *) case "$k" in DB_PASSWORD) f="$S/dbpass" ;; JWT_PRIVATE_KEY_PEM) f="$S/jwt-private.pem" ;; JWT_PUBLIC_KEY_PEM) f="$S/jwt-public.pem" ;; *) f="$S/pepper" ;; esac
        jq -n --rawfile v "$f" '{value: ($v | rtrimstr("\n"))}' > "$W/put.json" ;;
    esac
    call render PUT "/services/$B_ID/env-vars/$k" "$W/put-out.json" "$W/put.json"; rm -f "$W/put.json" "$W/put-out.json"
  done
}
# deploy_digest <backend|frontend>: ONE deploy by digest of the service resolved in this run (imageUrl field is Proxy; no tag fallback). Sets <PFX>_DEP.
# FIRST is the newest deploy that existed before the POST. A 202 with no usable id is not fatal: the newest listed deploy that is not FIRST (bounded retry) is the one.
deploy_digest() {
  local id dig pfx o i; if [ "$1" = backend ]; then id="$B_ID"; dig="$BACKEND_DIGEST"; pfx=B; else id="$F_ID"; dig="$FRONTEND_DIGEST"; pfx=F; fi
  jq -n --arg ref "$(image_name "$1")@$dig" '{imageUrl: $ref}' > "$W/dep.json"
  call render POST "/services/$id/deploys" "$W/dep-out.json" "$W/dep.json"; o="$(jq -r '.id // .deploy.id // empty' "$W/dep-out.json" 2> /dev/null || true)"; rm -f "$W/dep.json" "$W/dep-out.json"
  [[ "$o" =~ ^dep-[a-z0-9]+$ ]] || {
    o=""; echo "  $1: the deploy POST named no usable deploy id: looking for the newest listed deploy"
    for i in 1 2 3 4 5 6; do newest_deploy "$id"; [ -z "$NEWEST" ] || [ "$NEWEST" = "$FIRST" ] || { o="$NEWEST"; echo "  $1: using the newest listed deploy $o"; break; }; nap; done
    [ -n "$o" ] || die "$1: the deploy returned no usable deploy id and no newer deploy is listed: check the Render dashboard"
  }
  printf -v "${pfx}_DEP" '%s' "$o"
}
# deploy_state <backend|frontend>: DRY RUN ONLY, read only. Reads the newest deploy of an EXISTING service with the already allowlisted GET /services/<resolved id>/deploys?limit=1
# (reply shape per the Render OpenAPI: a list of {deploy: {id, status, trigger, image: {ref, sha}}}) and notes its id, status, trigger and whether the image carries the dispatched digest.
# It shows the NEWEST deploy only: a failed newest deploy leaves the previous one serving, so "failed" here is not "down". Never stops the run on an unreadable reply and never prints one.
deploy_state() {
  local id dig name code dep st tr img
  if [ "$1" = backend ]; then id="$B_ID"; dig="$BACKEND_DIGEST"; name="$BACKEND_NAME"; else id="$F_ID"; dig="$FRONTEND_DIGEST"; name="$FRONTEND_NAME"; fi
  [ -n "$id" ] || return 0
  code="$(api render GET "/services/$id/deploys?limit=1" "$W/ds.json")"
  [[ "$code" =~ ^2[0-9][0-9]$ ]] || { note "Render $name: newest deploy not readable (HTTP $code); read the Render dashboard"; return 0; }
  ds() { jq -r "[.[0]? | (.deploy? // .) | $1 | strings] | (.[0] // \"\")" "$W/ds.json" 2> /dev/null || true; }
  dep="$(ds .id?)"; st="$(ds .status?)"; tr="$(ds .trigger?)"; img="$(ds .image.ref?) $(ds .image.sha?)"
  if [ -z "$dep" ]; then note "Render $name: no deploy listed (or the reply is unreadable): state unknown, read the Render dashboard"; return 0; fi
  [[ "$dep" =~ ^dep-[a-z0-9]+$ && "$st" =~ ^[a-z_]+$ && "${tr:-none}" =~ ^[a-z_]+$ ]] || { note "Render $name: newest deploy reply has an unexpected shape; read the Render dashboard"; return 0; }
  note "Render $name: newest deploy $dep is $st (trigger ${tr:-not returned}); image $([ "$img" = " " ] && echo "reference not returned (Proxy)" || { [[ "$img" == *"$dig"* ]] && echo "carries the dispatched digest" || echo "does NOT carry the dispatched digest"; })"
}
# provision: env DRY_RUN FORCE_ROTATE (booleans) BACKEND_DIGEST FRONTEND_DIGEST REGISTRY_OWNER RENDER_API_KEY NEON_API_KEY RUNNER_TEMP.
provision() {
  local keyre='^[A-Za-z0-9_.-]{20,200}$' s15 deploy_stage fstage n0="" b0="" f0=""
  s15="backend created but its secrets are NOT complete: a re-run will not write them; recovery needs force_rotate=true and a recorded owner decision (sessions end, identity hashes break)"
  deploy_stage="backend secrets written, deploy by digest not confirmed: a re-run does not redeploy the backend (it creates only a missing frontend); redeploy through uat-deploy once the hooks are on uat"
  fstage="frontend step not confirmed: a re-run creates only a missing frontend, writes no secret and redeploys nothing; read both deploy states in the Render dashboard, and redeploy through uat-deploy (hooks on uat) any service that is not live"
  guard; refuse_debug; bool dry_run "${DRY_RUN:-}"; bool force_rotate "${FORCE_ROTATE:-}"; validate_inputs
  [[ "${RENDER_API_KEY:-}" =~ $keyre && "${NEON_API_KEY:-}" =~ $keyre ]] || die "environment secrets RENDER_API_KEY and NEON_API_KEY are missing or malformed (owner creates them on environment uat-provision)"
  printf '::add-mask::%s\n' "$RENDER_API_KEY" "$NEON_API_KEY"
  [[ "${DEADLINE_SECONDS:-2400}" =~ ^[0-9]{1,5}$ ]] || die "DEADLINE_SECONDS must be a number"; DEADLINE_AT=$((SECONDS + 10#${DEADLINE_SECONDS:-2400}))
  umask 077; W="$(mktemp -d "${RUNNER_TEMP:?RUNNER_TEMP is required}/uat-provision.XXXXXX")"; S="$W/secrets"; mkdir "$S"; : > "$W/plan.md"
  trap 'rc=$?; [ "$rc" = 0 ] || [ -z "$STAGE" ] || echo "uat-provision: $STAGE" >&2; rm -rf "$W"; unset RENDER_API_KEY NEON_API_KEY' EXIT
  echo "UAT provision (dry_run=$DRY_RUN, force_rotate=$FORCE_ROTATE) at $(date -u +%FT%TZ)"
  neon_org; neon_find
  call render GET "/owners?limit=20" "$W/ow.json"
  OWNER_ID="$(jq -r '[.[]?.owner.id] | if length == 1 then .[0] else empty end' "$W/ow.json")"; [[ "$OWNER_ID" =~ ^(tea|usr)-[a-z0-9]+$ ]] || die "the Render key must see exactly one workspace owner"
  render_find backend; render_find frontend
  [ -n "$B_ID" ] || [ -z "$F_ID" ] || die "frontend service exists without a backend: owner cleanup needed, refused"
  [ -z "$B_ID" ] || url_check backend; [ -z "$F_ID" ] || url_check frontend
  if [ -n "$NEON_ID" ]; then note "Neon project $NEON_PROJECT: present, kept"
  elif [ -z "$B_ID" ] || [ "$FORCE_ROTATE" = true ]; then note "Neon project $NEON_PROJECT ($NEON_REGION, Postgres $NEON_PG): absent, would create"
  else note "Neon absent but backend present: needs force_rotate=true (owner decision)"; fi
  if [ -z "$B_ID" ]; then note "Render $BACKEND_NAME (free, $RENDER_REGION): absent, would create from $(image_name backend)@$BACKEND_DIGEST with non-secret env only, then write generated secrets one key per call and deploy by digest"
  elif [ "$FORCE_ROTATE" = true ]; then note "Render $BACKEND_NAME: present, would re-read DB credentials, regenerate the JWT key pair and pepper (single-key writes, private key then public key) and redeploy $BACKEND_DIGEST"
  else note "Render $BACKEND_NAME: present, left untouched (secrets are never written again without force_rotate)"; fi
  if [ -z "$F_ID" ]; then note "Render $FRONTEND_NAME (free, $RENDER_REGION): absent, would create from $(image_name frontend)@$FRONTEND_DIGEST"; else note "Render $FRONTEND_NAME: present, left untouched"; fi
  [ "$DRY_RUN" != true ] || { deploy_state backend; deploy_state frontend; }
  if [ "$DRY_RUN" = true ]; then note "dry run: GET calls only, nothing created, no secret generated"
  else
    n0="$NEON_ID"; b0="$B_ID"; f0="$F_ID"
    if [ -z "$B_ID" ] || [ "$FORCE_ROTATE" = true ]; then neon_ensure; gen_secrets; fi
    B_DEP=""; F_DEP=""
    if [ -z "$B_ID" ]; then
      STAGE="$s15"; render_create backend
      url_check backend; put_keys $CREATE_PUT_KEYS; STAGE="$deploy_stage"; settle_first "$B_ID"; deploy_digest backend
    elif [ "$FORCE_ROTATE" = true ]; then
      STAGE="rotation incomplete: re-run with force_rotate=true (private and public key may be a mismatched pair until it completes)"
      put_keys $FORCE_PUT_KEYS; STAGE="$deploy_stage"; newest_deploy "$B_ID"; FIRST="$NEWEST"; deploy_digest backend
    fi
    if [ -z "$F_ID" ]; then STAGE="$fstage"; render_create frontend; url_check frontend; settle_first "$F_ID"; deploy_digest frontend; fi
    [ -z "$B_DEP" ] || { STAGE="$deploy_stage"; wait_deploy "$B_ID" "$B_DEP" "$BACKEND_DIGEST"; }
    [ -z "$F_DEP" ] || { STAGE="$fstage"; wait_deploy "$F_ID" "$F_DEP" "$FRONTEND_DIGEST"; }
    STAGE=""
    { echo "Done in this run (the lines above describe what was found at the start):"
      echo "- Neon project $NEON_PROJECT: $([ -n "$n0" ] && echo "present, kept" || { [ -n "$NEON_ID" ] && echo created || echo "absent, not created"; })"
      echo "- Render $BACKEND_NAME: $([ -z "$b0" ] && echo "created, secrets written, deploy $B_DEP by digest confirmed live" || { [ -n "$B_DEP" ] && echo "present, rotated, deploy $B_DEP by digest confirmed live" || echo "present, left untouched"; })"
      echo "- Render $FRONTEND_NAME: $([ -z "$f0" ] && echo "created, deploy $F_DEP by digest confirmed live" || echo "present, left untouched")"; } >> "$W/plan.md"
    note "result: frontend $F_URL (give it to uat-smoke as base_url), backend $B_URL"
  fi
  cat "$W/plan.md"; { echo "### UAT provision (dry_run=$DRY_RUN)"; cat "$W/plan.md"; } >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
