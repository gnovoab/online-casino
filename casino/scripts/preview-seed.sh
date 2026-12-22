#!/usr/bin/env bash
# Local-only preview seed/reset hook (board #200), called by casino/scripts/preview.sh.
#
# Modes: seed | reset | recover (reset then seed). Synthetic data only.
#   seed   creates the demo players through the public registration API (so age, internal
#          self-exclusion and GAMSTOP checks all run) and uses the public wallet/self-exclusion
#          APIs for balances, history and the self-excluded state. No SQL writes, no compliance bypass.
#   reset  truncates application data in the preview-labelled PostgreSQL container only.
#
# Fails closed unless the harness environment, the loopback datasource and the preview profile all
# verify. It never relies on CASINO_PREVIEW_LOCAL_ONLY alone. Demo credentials below are fixed,
# local-only and must never be referenced by hosted/UAT configuration. Secrets are never printed.
set -euo pipefail
umask 077

DATASET_VERSION="preview-demo-v1"
DEMO_PASSWORD='Preview-Demo-Only-2026!' # LOCAL-ONLY demo credential for the loopback preview.
DEMO_EMAIL_DOMAIN="example.com"
EXPECTED_API_URL="http://127.0.0.1:18080"
EXPECTED_WEB_URL="http://127.0.0.1:14173"
EXPECTED_DB_URL="jdbc:postgresql://127.0.0.1:55432/casino"
DB_HOST="127.0.0.1"
DB_PORT_NUM=55432
RATE_LIMIT_RETRIES=6
RATE_LIMIT_SLEEP="${PREVIEW_SEED_RATE_LIMIT_SLEEP:-15}"

info() { printf '[preview-seed] %s\n' "$*"; }
die() { printf '[preview-seed] ERROR: %s\n' "$1" >&2; exit "${2:-1}"; }

WORK_DIR=""
cleanup() { if [ -n "$WORK_DIR" ] && [ -d "$WORK_DIR" ]; then rm -rf "$WORK_DIR"; fi; }
trap cleanup EXIT

# ---------------------------------------------------------------- guards (fail closed)
require_env() { [ -n "${!1:-}" ] || die "required harness variable $1 is not set; run through casino/scripts/preview.sh" 2; }

verify_preview_context() {
  local name
  for name in CASINO_PREVIEW_ENABLED CASINO_PREVIEW_LOCAL_ONLY SPRING_PROFILES_ACTIVE PREVIEW_DIR \
    PREVIEW_DATASET_METADATA_FILE PREVIEW_API_URL PREVIEW_WEB_URL DB_URL; do
    require_env "$name"
  done
  [ "$CASINO_PREVIEW_ENABLED" = "true" ] || die "CASINO_PREVIEW_ENABLED must be exactly 'true'; refusing" 2
  [ "$CASINO_PREVIEW_LOCAL_ONLY" = "true" ] || die "CASINO_PREVIEW_LOCAL_ONLY must be exactly 'true'; refusing" 2
  [ "$SPRING_PROFILES_ACTIVE" = "preview" ] || die "active profile must be exactly 'preview' (dev/uat/combined profiles are refused)" 2
  # Independent of the flags above: the datasource itself must be the fixed loopback preview database.
  [ "$DB_URL" = "$EXPECTED_DB_URL" ] || die "datasource is not the loopback preview database (expected $EXPECTED_DB_URL); refusing" 2
  [ "$PREVIEW_API_URL" = "$EXPECTED_API_URL" ] || die "API URL is not the loopback preview API ($EXPECTED_API_URL); refusing" 2
  [ "$PREVIEW_WEB_URL" = "$EXPECTED_WEB_URL" ] || die "web URL is not the loopback preview frontend ($EXPECTED_WEB_URL); refusing" 2
  [ -z "${JWT_PRIVATE_KEY_PEM:-}${JWT_PUBLIC_KEY_PEM:-}" ] || die "ambient JWT key material present; refusing" 2
  [ "$PREVIEW_DATASET_METADATA_FILE" = "$PREVIEW_DIR/state/dataset.json" ] || die "dataset metadata path is not under the preview state directory; refusing" 2
  [ -d "$PREVIEW_DIR/state" ] || die "preview state directory missing; run './casino/scripts/preview.sh launch' first" 2
}

verify_backend_and_db() {
  local health
  health="$(curl -fsS --max-time 5 "$PREVIEW_API_URL/actuator/health" 2>/dev/null || true)"
  printf '%s' "$health" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"' \
    || die "preview backend is not healthy at $PREVIEW_API_URL; launch it first (seed does not start services)" 1
  (exec 3<>"/dev/tcp/$DB_HOST/$DB_PORT_NUM") 2>/dev/null \
    || die "preview PostgreSQL is not reachable on $DB_HOST:$DB_PORT_NUM" 1
}

instance_id_for() {
  printf '%s' "$1" | { if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi; } | awk '{print substr($1,1,16)}'
}

# Returns the verified preview-labelled container name (this preview instance only).
verified_db_container() {
  local container="${PREVIEW_DB_CONTAINER:-casino-preview-postgres}" want label instance
  [[ "$container" =~ ^casino-preview-[a-z0-9][a-z0-9-]*$ ]] || die "database container name is not a preview name; refusing" 2
  command -v docker >/dev/null 2>&1 || die "docker is required for reset" 3
  want="$(instance_id_for "$PREVIEW_DIR")"
  label="$(docker inspect --format '{{index .Config.Labels "casino.preview"}}' -- "$container" 2>/dev/null || true)"
  instance="$(docker inspect --format '{{index .Config.Labels "casino.preview.instance"}}' -- "$container" 2>/dev/null || true)"
  [ "$label" = "true" ] || die "container $container is not labelled casino.preview=true; refusing reset" 1
  [ "$instance" = "$want" ] || die "container $container belongs to another preview instance; refusing reset" 1
  [ "$(docker inspect --format '{{.State.Running}}' -- "$container" 2>/dev/null || true)" = "true" ] \
    || die "container $container is not running; refusing reset" 1
  printf '%s' "$container"
}

# ---------------------------------------------------------------- HTTP helper (no secrets in argv)
# api METHOD PATH BODY_JSON [TOKEN] [IDEMPOTENCY_KEY] -> sets HTTP_CODE; body in $WORK_DIR/resp.json
api() {
  local method="$1" path="$2" body="${3:-}" token="${4:-}" idem="${5:-}" attempt=0 cfg="$WORK_DIR/curl.cfg"
  while :; do
    {
      printf 'url = "%s%s"\n' "$PREVIEW_API_URL" "$path"
      printf 'request = "%s"\n' "$method"
      printf 'header = "Content-Type: application/json"\n'
      if [ -n "$token" ]; then printf 'header = "Authorization: Bearer %s"\n' "$token"; fi
      if [ -n "$idem" ]; then printf 'header = "Idempotency-Key: %s"\n' "$idem"; fi
    } >"$cfg"
    if [ -n "$body" ]; then printf '%s' "$body" >"$WORK_DIR/req.json"; else : >"$WORK_DIR/req.json"; fi
    HTTP_CODE="$(curl -sS --max-time 30 -K "$cfg" --data-binary "@$WORK_DIR/req.json" -o "$WORK_DIR/resp.json" -w '%{http_code}' 2>/dev/null || printf '000')"
    if [ "$HTTP_CODE" != "429" ] || [ "$attempt" -ge "$RATE_LIMIT_RETRIES" ]; then break; fi
    attempt=$((attempt + 1)); info "rate limited; waiting ${RATE_LIMIT_SLEEP}s (retry $attempt/$RATE_LIMIT_RETRIES)"; sleep "$RATE_LIMIT_SLEEP"
  done
  rm -f "$cfg" "$WORK_DIR/req.json"
}

# api_get PATH TOKEN
api_get() {
  local cfg="$WORK_DIR/curl.cfg"
  {
    printf 'url = "%s%s"\n' "$PREVIEW_API_URL" "$1"
    printf 'header = "Authorization: Bearer %s"\n' "$2"
  } >"$cfg"
  HTTP_CODE="$(curl -sS --max-time 30 -K "$cfg" -o "$WORK_DIR/resp.json" -w '%{http_code}' 2>/dev/null || printf '000')"
  rm -f "$cfg"
}

json_field() { # json_field FILE dotted.path -> value (empty if absent)
  node -e 'try{let v=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"));for(const k of process.argv[2].split("."))v=v?.[k];process.stdout.write(v==null?"":String(v))}catch{}' "$1" "$2"
}

# ---------------------------------------------------------------- seeding
register_body() { # username email first last dob
  printf '{"firstName":"%s","lastName":"%s","dateOfBirth":"%s","addressLine1":"1 Demo Street","city":"London","postcode":"SW1A 2AA","country":"GB","email":"%s","username":"%s","password":"%s"}' \
    "$3" "$4" "$5" "$2" "$1" "$DEMO_PASSWORD"
}

register_player() { # username first last
  local user="$1" email="$1@$DEMO_EMAIL_DOMAIN"
  api POST /v1/auth/register "$(register_body "$user" "$email" "$2" "$3" "1990-01-15")"
  case "$HTTP_CODE" in
    201) info "registered $user (through the public registration path)" ;;
    409) info "$user already registered" ;;
    *) die "registering $user failed with HTTP $HTTP_CODE (compliance checks are never bypassed)" 1 ;;
  esac
}

login_token() { # sets TOKEN, LOGIN_CODE
  api POST /v1/auth/login "$(printf '{"identifier":"%s","password":"%s"}' "$1" "$DEMO_PASSWORD")"
  LOGIN_CODE="$HTTP_CODE"; TOKEN=""
  if [ "$HTTP_CODE" = "200" ]; then TOKEN="$(json_field "$WORK_DIR/resp.json" accessToken)"; [ -n "$TOKEN" ] || die "login for $1 returned no token" 1; fi
}

txn_count() { api_get "/v1/wallets/me/transactions?page=0&pageSize=1" "$TOKEN"; [ "$HTTP_CODE" = "200" ] || die "reading ledger failed with HTTP $HTTP_CODE" 1; json_field "$WORK_DIR/resp.json" totalItems; }

wallet_op() { # deposits|withdrawals amount idempotency-key
  api POST "/v1/wallets/me/$1" "$(printf '{"amount":%s}' "$2")" "$TOKEN" "$3"
  [ "$HTTP_CODE" = "200" ] || die "wallet $1 of $2 failed with HTTP $HTTP_CODE" 1
}

seed_wallet_once() { # user (deposit|withdraw amount)...  -- only when the ledger is still empty
  local user="$1" count; shift
  count="$(txn_count)"
  if [ "${count:-0}" != "0" ]; then info "$user ledger already has entries; leaving balance untouched"; return; fi
  local n=0
  while [ "$#" -gt 0 ]; do
    n=$((n + 1)); wallet_op "$1" "$2" "preview-seed-$DATASET_VERSION-$user-$n"; shift 2
  done
  info "$user wallet seeded"
}

probe_compliance() {
  # A GAMSTOP-excluded applicant and an under-18 applicant must be refused; any other result is a defect.
  api POST /v1/auth/register "$(register_body probe_excluded "gamstop-excluded-probe@$DEMO_EMAIL_DOMAIN" Probe Excluded "1990-01-15")"
  [ "$HTTP_CODE" = "403" ] || die "compliance probe: GAMSTOP-excluded applicant got HTTP $HTTP_CODE, expected 403" 1
  local young; young="$(date -u -v-10y +%Y-%m-%d 2>/dev/null || date -u -d '10 years ago' +%Y-%m-%d)"
  api POST /v1/auth/register "$(register_body probe_minor "probe-minor@$DEMO_EMAIL_DOMAIN" Probe Minor "$young")"
  [ "$HTTP_CODE" = "422" ] || die "compliance probe: under-18 applicant got HTTP $HTTP_CODE, expected 422" 1
  info "compliance probes passed (GAMSTOP-excluded refused 403, under-18 refused 422; no accounts created)"
}

seed_dataset() {
  info "seeding dataset $DATASET_VERSION (synthetic, local-only)"
  probe_compliance

  register_player preview_fresh Fiona Fresh
  login_token preview_fresh; [ "$LOGIN_CODE" = "200" ] || die "login for preview_fresh failed with HTTP $LOGIN_CODE" 1
  seed_wallet_once preview_fresh deposits 500.00

  register_player preview_history Harry History
  login_token preview_history; [ "$LOGIN_CODE" = "200" ] || die "login for preview_history failed with HTTP $LOGIN_CODE" 1
  seed_wallet_once preview_history deposits 1000.00 deposits 250.00 withdrawals 120.00 deposits 75.50

  register_player preview_excluded Eve Excluded
  login_token preview_excluded
  case "$LOGIN_CODE" in
    200)
      seed_wallet_once preview_excluded deposits 300.00
      api POST /v1/players/me/self-exclusions "$(printf '{"duration":"SIX_MONTHS","currentPassword":"%s"}' "$DEMO_PASSWORD")" "$TOKEN"
      [ "$HTTP_CODE" = "201" ] || die "self-excluding preview_excluded failed with HTTP $HTTP_CODE" 1
      info "preview_excluded self-excluded (six months) through the public API" ;;
    403) info "preview_excluded already self-excluded" ;;
    *) die "login for preview_excluded failed with HTTP $LOGIN_CODE" 1 ;;
  esac
  login_token preview_excluded
  [ "$LOGIN_CODE" = "403" ] || die "preview_excluded must be refused at login (got HTTP $LOGIN_CODE)" 1

  write_dataset_metadata
}

write_dataset_metadata() {
  local tmp="$PREVIEW_DATASET_METADATA_FILE.tmp.$$" now
  now="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  printf '{"datasetVersion":"%s","seededAtUtc":"%s","players":["preview_fresh","preview_history","preview_excluded"]}\n' "$DATASET_VERSION" "$now" >"$tmp"
  chmod 600 "$tmp"; mv -f "$tmp" "$PREVIEW_DATASET_METADATA_FILE"
  info "dataset metadata written (version $DATASET_VERSION)"
}

reset_data() {
  local container tables
  container="$(verified_db_container)"
  tables="$(docker exec -i -- "$container" psql -X -q -t -A -U casino -d casino \
    -c "select string_agg(format('%I.%I', schemaname, tablename), ', ') from pg_tables where schemaname='public' and tablename <> 'flyway_schema_history'" 2>/dev/null || true)"
  tables="$(printf '%s' "$tables" | tr -d '[:space:]' | head -c 4000)"
  if [ -n "$tables" ] && [[ "$tables" =~ ^[a-zA-Z0-9_.,\"]+$ ]]; then
    docker exec -i -- "$container" psql -X -q -v ON_ERROR_STOP=1 -U casino -d casino -c "TRUNCATE TABLE $tables RESTART IDENTITY CASCADE" >/dev/null \
      || die "truncating preview data failed" 1
    info "preview application data wiped in $container (schema and migration history kept)"
  else
    info "no application tables found to wipe"
  fi
  rm -f "$PREVIEW_DATASET_METADATA_FILE"
}

main() {
  local mode="${1:-}"
  case "$mode" in seed | reset | recover) ;; *) die "usage: $0 seed|reset|recover" 2 ;; esac
  verify_preview_context
  command -v node >/dev/null 2>&1 || die "node is required" 3
  command -v curl >/dev/null 2>&1 || die "curl is required" 3
  verify_backend_and_db
  WORK_DIR="$(mktemp -d "$PREVIEW_DIR/state/.seed.XXXXXX")"
  case "$mode" in
    seed) seed_dataset ;;
    reset) reset_data ;;
    recover) reset_data; seed_dataset ;;
  esac
}
main "$@"
