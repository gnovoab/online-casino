#!/usr/bin/env bash
# Deterministic local-only Core Platform preview harness (board #199).
# Loopback-only, generated local secrets, immutable artefacts, structured ECS backend logs.
set -euo pipefail
umask 077
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CASINO_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
PROJECT_ROOT="$(cd "$CASINO_DIR/.." && pwd)"
PREVIEW_DIR="${PREVIEW_DIR:-$CASINO_DIR/.preview}"
ARTIFACTS_DIR="$PREVIEW_DIR/artifacts"
STATE_DIR="$PREVIEW_DIR/state"
RUN_DIR="$PREVIEW_DIR/run"
LOG_DIR="$PREVIEW_DIR/logs"
SEED_HOOK="${PREVIEW_SEED_HOOK:-$CASINO_DIR/scripts/preview-seed.sh}"
PROFILE="preview"
API_PORT=18080
WEB_PORT=14173
DB_PORT=55432
API_URL="http://127.0.0.1:$API_PORT"
WEB_URL="http://127.0.0.1:$WEB_PORT"
READY_TIMEOUT_SECONDS="${PREVIEW_READY_TIMEOUT_SECONDS:-120}"
DB_CONTAINER="${PREVIEW_DB_CONTAINER:-casino-preview-postgres}"
DB_VOLUME="${PREVIEW_DB_VOLUME:-casino-preview-pgdata}"
DB_IMAGE="postgres:16-alpine"
INSTANCE_ID="$(printf '%s' "$PREVIEW_DIR" | { if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi; } | awk '{print substr($1,1,16)}')"
LOCK_FILE="$PREVIEW_DIR/.lock"
LOCK_ACQUIRED=0

info() { printf '[preview] %s\n' "$*"; }
die() { printf '[preview] ERROR: %s\n' "$1" >&2; exit "${2:-1}"; }
sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | awk '{print $1}'; else shasum -a 256 "$1" | awk '{print $1}'; fi
}
require_cmd() { command -v "$1" >/dev/null 2>&1 || die "required command '$1' not found; see casino/preview/README.md" 3; }
file_mode() {
  if stat -f '%Lp' "$1" >/dev/null 2>&1; then stat -f '%Lp' "$1"; else stat -c '%a' "$1" 2>/dev/null || true; fi
}
validate_preview_resource_names() {
  local name
  for name in "$DB_CONTAINER" "$DB_VOLUME"; do
    if [ -z "$name" ] || [ "${#name}" -gt 63 ] || ! [[ "$name" =~ ^casino-preview-[a-z0-9][a-z0-9-]*$ ]]; then
      die "preview container/volume names must match ^casino-preview-[a-z0-9][a-z0-9-]*$ and be <=63 chars (got '$name')" 2
    fi
  done
}
require_build_prereqs() {
  local c java_major node_major
  for c in git node npm java; do require_cmd "$c"; done
  java_major="$(java -version 2>&1 | awk -F'"' '/version/ {split($2, v, "."); print v[1]; exit}')"
  if [ -z "$java_major" ] || [ "$java_major" -lt 21 ] 2>/dev/null; then die "JDK 21+ required (found: $(java -version 2>&1 | head -n 1))" 3; fi
  node_major="$(node -p 'process.versions.node.split(".")[0]')"
  if [ -z "$node_major" ] || [ "$node_major" -lt 22 ] 2>/dev/null; then die "Node 22+ required (found $(node -v)); see casino/preview/README.md" 3; fi
}
require_launch_prereqs() {
  require_build_prereqs
  local c
  for c in docker curl openssl lsof; do require_cmd "$c"; done
  docker info >/dev/null 2>&1 || die "Docker daemon not reachable (on macOS with Colima run 'colima start' and retry)" 3
}
ensure_dirs() {
  mkdir -p "$ARTIFACTS_DIR" "$STATE_DIR" "$RUN_DIR" "$LOG_DIR" || die "failed to create preview directories under $PREVIEW_DIR" 5
  local d mode
  for d in "$PREVIEW_DIR" "$STATE_DIR" "$RUN_DIR" "$LOG_DIR"; do
    mode="$(file_mode "$d")"
    [ "$mode" = "700" ] || die "preview directory $d has mode ${mode:-unknown}, expected 700; refusing to continue (chmod 700 it)" 5
  done
}
release_lock() { if [ "$LOCK_ACQUIRED" = "1" ]; then if [ "$(tr -d '[:space:]' < "$LOCK_FILE" 2>/dev/null || true)" = "$$:$(id -u)" ]; then rm -f "$LOCK_FILE"; fi; LOCK_ACQUIRED=0; fi; }
lock_read_owner() {
  local c owner uid
  c="$(tr -d '[:space:]' < "$LOCK_FILE" 2>/dev/null || true)"
  owner="${c%%:*}"; uid="${c##*:}"; LOCK_OWNER=""
  case "$c" in *:*) is_uint "$owner" && is_uint "$uid" || return 1 ;; *) return 1 ;; esac
  [ "$uid" = "$(id -u)" ] || return 2
  LOCK_OWNER="$owner"
}
acquire_lock() {
  mkdir -p "$PREVIEW_DIR" || die "failed to create preview directory $PREVIEW_DIR" 5
  local tmp="$PREVIEW_DIR/.lock.tmp.$$" guard="$LOCK_FILE.reclaim" rc attempt=0
  printf '%s:%s\n' "$$" "$(id -u)" >"$tmp" || die "failed to write preview lock temp file" 1
  chmod 600 "$tmp" || die "failed to set preview lock temp mode" 1
  while [ "$attempt" -lt 3 ]; do
    if ln "$tmp" "$LOCK_FILE" 2>/dev/null; then rm -f "$tmp"; LOCK_ACQUIRED=1; trap release_lock EXIT; trap 'exit 130' INT TERM; return 0; fi
    rc=0; lock_read_owner || rc=$?
    if [ "$rc" = "1" ]; then rm -f "$tmp"; die "preview lock $LOCK_FILE has unknown or unreadable owner; verify no preview command is running, then remove it manually" 1; fi
    if [ "$rc" = "2" ]; then rm -f "$tmp"; die "preview lock $LOCK_FILE is owned by another user; refusing to continue" 1; fi
    if kill -0 -- "$LOCK_OWNER" 2>/dev/null; then rm -f "$tmp"; die "another preview command is running (pid $LOCK_OWNER); retry after it finishes" 1; fi
    if ! ln "$tmp" "$guard" 2>/dev/null; then rm -f "$tmp"; die "preview lock $LOCK_FILE is stale and another contender is reclaiming it; retry shortly (or verify no preview command is running and remove $LOCK_FILE and $guard)" 1; fi
    if lock_read_owner && ! kill -0 -- "$LOCK_OWNER" 2>/dev/null; then rm -f "$LOCK_FILE"; fi
    rm -f "$guard"
    attempt=$((attempt + 1))
  done
  rm -f "$tmp"
  die "could not acquire preview lock $LOCK_FILE after bounded retries; retry shortly" 1
}
run_locked() { acquire_lock; "$@"; }
ensure_clean_source() {
  SOURCE_SHA="$(git -C "$PROJECT_ROOT" rev-parse HEAD)"
  if [ -n "$(git -C "$PROJECT_ROOT" status --porcelain --untracked-files=all)" ]; then
    die "tracked or untracked working tree changes detected; commit or use a clean checkout for immutable preview metadata" 4
  fi
  PREVIEW_VERSION="${PREVIEW_VERSION:-0.1.0-preview.${SOURCE_SHA:0:12}}"
  if ! [[ "$PREVIEW_VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9._-]*$ ]] || [[ "$PREVIEW_VERSION" == *..* ]]; then die "PREVIEW_VERSION must match [A-Za-z0-9][A-Za-z0-9._-]* and must not contain '..'" 2; fi
  ARTIFACT_DIR="$ARTIFACTS_DIR/$PREVIEW_VERSION"
  MANIFEST_FILE="$ARTIFACT_DIR/manifest.json"
}
frontend_tree_digest() {
  ( cd "$1" && find . -type f | LC_ALL=C sort | while IFS= read -r f; do printf '%s  %s\n' "$(sha256_file "$f")" "${f#./}"; done ) | \
    { if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi; } | awk '{print $1}'
}
manifest_artifact_sha() {
  node -e 'const fs=require("fs");const m=JSON.parse(fs.readFileSync(process.argv[1],"utf8"));const a=(m.artifacts||[]).find(x=>x.name===process.argv[2]);process.stdout.write(a&&typeof a.sha256==="string"?a.sha256:"");' "$1" "$2"
}
resolve_postgres_image_digest() {
  local digest=""
  if command -v docker >/dev/null 2>&1 && docker info >/dev/null 2>&1 && docker image inspect "$DB_IMAGE" >/dev/null 2>&1; then
    digest="$(docker image inspect --format '{{.Id}}' "$DB_IMAGE" 2>/dev/null || true)"
  fi
  case "$digest" in sha256:????????????????*) ;; *) digest="unresolved" ;; esac
  printf '%s' "$digest"
}
write_manifest() {
  cat >"$1" <<EOF
{
  "schemaVersion": 1,
  "version": "$PREVIEW_VERSION",
  "sourceCommitSha": "$SOURCE_SHA",
  "sourceCommitShort": "${SOURCE_SHA:0:12}",
  "sourceDirty": false,
  "builtAtUtc": "$(date -u +%Y-%m-%dT%H:%M:%SZ)",
  "profile": "$PROFILE",
  "runtime": { "bindAddress": "127.0.0.1", "apiPort": $API_PORT, "webPort": $WEB_PORT, "dbPort": $DB_PORT, "postgresImage": "$DB_IMAGE", "postgresImageDigest": "$6" },
  "artifacts": [
    { "name": "backend-bootJar", "path": "backend.jar", "sha256": "$2", "bytes": $3 },
    { "name": "frontend-dist", "path": "frontend-dist", "sha256": "$4", "files": $5 }
  ]
}
EOF
}
verify_artifacts() {
  local actual expected
  [ -f "$MANIFEST_FILE" ] || die "artefact directory $ARTIFACT_DIR exists without manifest.json; refusing mutable/partial artefact reuse" 4
  [ -f "$ARTIFACT_DIR/backend.jar" ] || die "missing backend.jar in immutable artefact $PREVIEW_VERSION" 4
  [ -d "$ARTIFACT_DIR/frontend-dist" ] || die "missing frontend-dist in immutable artefact $PREVIEW_VERSION" 4
  expected="$(node -e 'const m=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"));process.stdout.write([m.version,m.sourceCommitSha].join(" "));' "$MANIFEST_FILE")"
  [ "$expected" = "$PREVIEW_VERSION $SOURCE_SHA" ] || die "manifest identity '$expected' does not match expected '$PREVIEW_VERSION $SOURCE_SHA'" 4
  actual="$(sha256_file "$ARTIFACT_DIR/backend.jar")"; expected="$(manifest_artifact_sha "$MANIFEST_FILE" "backend-bootJar")"
  [ "$actual" = "$expected" ] || die "backend.jar digest mismatch for immutable preview artefact $PREVIEW_VERSION" 4
  actual="$(frontend_tree_digest "$ARTIFACT_DIR/frontend-dist")"; expected="$(manifest_artifact_sha "$MANIFEST_FILE" "frontend-dist")"
  [ "$actual" = "$expected" ] || die "frontend-dist digest mismatch for immutable preview artefact $PREVIEW_VERSION" 4
}
ensure_artifacts() {
  local staging tmp_jar backend_sha backend_bytes frontend_sha file_count postgres_digest
  ensure_clean_source
  if [ -d "$ARTIFACT_DIR" ]; then verify_artifacts; info "reusing immutable preview artefacts $PREVIEW_VERSION ($SOURCE_SHA)"; return 0; fi
  info "building immutable preview artefacts $PREVIEW_VERSION from $SOURCE_SHA (build logs: $LOG_DIR)"
  staging="$ARTIFACTS_DIR/.staging-$$"
  rm -rf "$staging"; mkdir -p "$staging/frontend-dist"
  info "building backend bootJar"
  ( cd "$CASINO_DIR/backend" && ./gradlew bootJar --console=plain ) >"$LOG_DIR/build-backend.log" 2>&1 || die "backend bootJar build failed; see $LOG_DIR/build-backend.log" 1
  tmp_jar="$(find "$CASINO_DIR/backend/build/libs" -maxdepth 1 -type f -name '*.jar' | sort)"
  if [ -z "$tmp_jar" ] || [ "$(printf '%s\n' "$tmp_jar" | wc -l | tr -d ' ')" != "1" ]; then die "expected exactly one backend bootJar in casino/backend/build/libs; see $LOG_DIR/build-backend.log" 1; fi
  cp "$tmp_jar" "$staging/backend.jar"
  info "building frontend dist"
  ( cd "$CASINO_DIR/frontend" && npm ci --no-audit --no-fund && npm run build ) >"$LOG_DIR/build-frontend.log" 2>&1 || die "frontend build failed; see $LOG_DIR/build-frontend.log" 1
  [ -f "$CASINO_DIR/frontend/dist/index.html" ] || die "frontend build produced no dist/index.html" 1
  cp -R "$CASINO_DIR/frontend/dist/." "$staging/frontend-dist/"
  backend_sha="$(sha256_file "$staging/backend.jar")"; backend_bytes="$(wc -c < "$staging/backend.jar" | tr -d ' ')"
  frontend_sha="$(frontend_tree_digest "$staging/frontend-dist")"; file_count="$(find "$staging/frontend-dist" -type f | wc -l | tr -d ' ')"
  postgres_digest="$(resolve_postgres_image_digest)"
  write_manifest "$staging/manifest.json" "$backend_sha" "$backend_bytes" "$frontend_sha" "$file_count" "$postgres_digest"
  if [ -e "$ARTIFACT_DIR" ]; then rm -rf "$staging"; die "artefact directory $ARTIFACT_DIR appeared concurrently; refusing overwrite" 4; fi
  mv "$staging" "$ARTIFACT_DIR"
  verify_artifacts
  info "published immutable preview artefacts: $MANIFEST_FILE"
}
load_state_env() {
  local env_file="$STATE_DIR/preview.env" mode tmp
  ensure_dirs
  if [ ! -f "$env_file" ]; then
    require_cmd openssl
    tmp="$(umask 077; mktemp "$STATE_DIR/.preview.env.XXXXXX")" || die "failed to create temp preview secret file" 5
    { printf 'PREVIEW_DB_PASSWORD=%s\nIDENTITY_HASH_PEPPER=%s\n' "$(openssl rand -hex 24)" "$(openssl rand -hex 32)" >"$tmp"; chmod 600 "$tmp"; [ "$(file_mode "$tmp")" = "600" ]; } || { rm -f "$tmp"; die "failed to write preview secret file $env_file" 5; }
    mv "$tmp" "$env_file" || { rm -f "$tmp"; die "failed to publish preview secret file $env_file" 5; }
    info "generated local preview secrets in $env_file (gitignored, mode 600)"
  fi
  mode="$(file_mode "$env_file")"
  [ "$mode" = "600" ] || die "preview secret file $env_file has mode ${mode:-unknown}, expected 600; refusing to continue (chmod 600 it; delete it and run 'recover' to rotate)" 5
  PREVIEW_DB_PASSWORD="$(sed -n 's/^PREVIEW_DB_PASSWORD=//p' "$env_file" | head -n 1)"
  IDENTITY_HASH_PEPPER="$(sed -n 's/^IDENTITY_HASH_PEPPER=//p' "$env_file" | head -n 1)"
  if [ -z "$PREVIEW_DB_PASSWORD" ] || [ -z "$IDENTITY_HASH_PEPPER" ]; then die "preview secret file $env_file is incomplete; fix it or run 'recover'" 4; fi
}
dataset_version() {
  local file="$STATE_DIR/dataset.json" value="unseeded"
  if [ -f "$file" ]; then
    value="$(node -e 'try{const d=JSON.parse(require("fs").readFileSync(process.argv[1],"utf8"));process.stdout.write(typeof d.datasetVersion==="string"?d.datasetVersion:"unknown")}catch{process.stdout.write("invalid")}' "$file" 2>/dev/null || true)"
    [ -n "$value" ] || value="invalid"
  fi
  printf '%s' "$value"
}
state_get() { [ -f "$RUN_DIR/state.env" ] && sed -n "s/^${1}=//p" "$RUN_DIR/state.env" | head -n 1 || true; }
is_uint() { [[ "${1:-}" =~ ^[0-9]+$ ]]; }
process_owned() {
  local pid="$1" marker="$2" cmd
  is_uint "$pid" || return 1
  cmd="$(ps -p "$pid" -o command= 2>/dev/null || true)"
  case "$cmd" in *"$marker"*) ;; *) return 1 ;; esac
  [ "$(ps -p "$pid" -o uid= 2>/dev/null | tr -d ' ')" = "$(id -u)" ]
}
running_pid_file() {
  local pidfile="$1" marker="$2" pid
  [ -f "$pidfile" ] || return 0
  pid="$(tr -d '[:space:]' < "$pidfile")"
  if is_uint "$pid" && kill -0 -- "$pid" 2>/dev/null && process_owned "$pid" "$marker"; then printf '%s' "$pid"; fi
  return 0
}
http_ok() { curl -fsS --max-time 2 -o /dev/null "$1" 2>/dev/null; }
container_is_preview() {
  [ "$(docker inspect --format '{{index .Config.Labels "casino.preview"}}' -- "$DB_CONTAINER" 2>/dev/null || true)" = "true" ] && \
    [ "$(docker inspect --format '{{index .Config.Labels "casino.preview.instance"}}' -- "$DB_CONTAINER" 2>/dev/null || true)" = "$INSTANCE_ID" ]
}
volume_is_preview() {
  [ "$(docker volume inspect --format '{{index .Labels "casino.preview"}}' -- "$DB_VOLUME" 2>/dev/null || true)" = "true" ] && \
    [ "$(docker volume inspect --format '{{index .Labels "casino.preview.instance"}}' -- "$DB_VOLUME" 2>/dev/null || true)" = "$INSTANCE_ID" ]
}
ensure_postgres_image() {
  if ! docker image inspect "$DB_IMAGE" >/dev/null 2>&1; then
    info "pulling $DB_IMAGE"
    docker pull "$DB_IMAGE" >>"$LOG_DIR/docker.log" 2>&1 || die "failed to pull $DB_IMAGE; see $LOG_DIR/docker.log" 1
  fi
}
wait_postgres_healthy() {
  local i=0 status=""
  while [ "$i" -lt 60 ]; do
    status="$(docker inspect --format '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' -- "$DB_CONTAINER" 2>/dev/null || true)"
    if [ "$status" = "healthy" ]; then info "postgres: healthy"; return 0; fi
    if [ "$status" = "unhealthy" ]; then break; fi
    i=$((i + 1)); sleep 1
  done
  tail -n 20 "$LOG_DIR/docker.log" >&2 2>/dev/null || true
  die "preview PostgreSQL did not become healthy (status: ${status:-unknown}); see $LOG_DIR/docker.log (run '$0 recover' to reset preview data)" 1
}
start_postgres() {
  if [ ! -f "$STATE_DIR/preview.env" ] && { docker inspect -- "$DB_CONTAINER" >/dev/null 2>&1 || docker volume inspect -- "$DB_VOLUME" >/dev/null 2>&1; }; then
    die "preview secret file is missing while preview container/volume exists; run '$0 recover' to reset/rotate cleanly" 4
  fi
  load_state_env
  ensure_postgres_image
  if docker inspect -- "$DB_CONTAINER" >/dev/null 2>&1; then
    container_is_preview || die "container '$DB_CONTAINER' exists but is not preview-managed for this preview instance; refusing to touch it" 1
    if [ "$(docker inspect --format '{{.State.Running}}' -- "$DB_CONTAINER" 2>/dev/null || true)" != "true" ]; then
      info "starting existing preview PostgreSQL container $DB_CONTAINER"
      docker start -- "$DB_CONTAINER" >>"$LOG_DIR/docker.log" 2>&1 || die "failed to start preview PostgreSQL container; see $LOG_DIR/docker.log" 1
    else
      info "postgres: container $DB_CONTAINER already running; checking health"
    fi
  else
    if docker volume inspect -- "$DB_VOLUME" >/dev/null 2>&1; then
      volume_is_preview || die "volume '$DB_VOLUME' exists but is not preview-managed for this preview instance; refusing to use it" 1
    else
      info "creating labeled preview PostgreSQL volume $DB_VOLUME"
      docker volume create --label casino.preview=true --label "casino.preview.instance=$INSTANCE_ID" -- "$DB_VOLUME" >>"$LOG_DIR/docker.log" 2>&1 || die "failed to create preview PostgreSQL volume; see $LOG_DIR/docker.log" 1
      volume_is_preview || die "volume '$DB_VOLUME' is missing preview ownership labels after creation; refusing to continue" 1
    fi
    info "creating preview PostgreSQL container $DB_CONTAINER (image $DB_IMAGE, loopback 127.0.0.1:$DB_PORT)"
    POSTGRES_PASSWORD="$PREVIEW_DB_PASSWORD" docker run -d --name "$DB_CONTAINER" --label casino.preview=true --label "casino.preview.instance=$INSTANCE_ID" \
      -e POSTGRES_DB=casino -e POSTGRES_USER=casino -e POSTGRES_PASSWORD \
      -p "127.0.0.1:$DB_PORT:5432" --mount "type=volume,source=$DB_VOLUME,target=/var/lib/postgresql/data" \
      --health-cmd "pg_isready -U casino -d casino" --health-interval 2s --health-timeout 3s --health-retries 30 \
      "$DB_IMAGE" >>"$LOG_DIR/docker.log" 2>&1 || die "failed to create preview PostgreSQL container; see $LOG_DIR/docker.log" 1
  fi
  wait_postgres_healthy
}
port_busy() { lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1; }
ensure_port_free() { if port_busy "$1"; then die "loopback port $1 is already in use; stop the existing listener or preview ('$0 stop') before launch" 1; fi; }
ensure_ports_free() { local db_owned="${1:-0}" port; for port in "$API_PORT" "$WEB_PORT"; do ensure_port_free "$port"; done; if [ "$db_owned" != "1" ]; then ensure_port_free "$DB_PORT"; fi; }
pid_owns_port() { lsof -nP -iTCP:"$1" -sTCP:LISTEN -t 2>/dev/null | grep -Fxq -- "$2"; }
wait_http_up() {
  local name="$1" url="$2" pidfile="$3" logfile="$4" port="$5" i=0 pid
  while [ "$i" -lt "$READY_TIMEOUT_SECONDS" ]; do
    pid="$(tr -d '[:space:]' < "$pidfile" 2>/dev/null || true)"
    if ! is_uint "$pid" || ! kill -0 -- "$pid" 2>/dev/null; then
      printf '\n' >&2; tail -n 20 "$logfile" >&2 2>/dev/null || true
      die "$name exited before becoming ready; see $logfile" 1
    fi
    if http_ok "$url"; then
      if pid_owns_port "$port" "$pid"; then return 0; fi
      die "$name responded at $url but pid $pid does not own loopback port $port (port conflict/external listener); see $logfile" 1
    fi
    i=$((i + 1)); sleep 1
  done
  tail -n 20 "$logfile" >&2 2>/dev/null || true
  die "$name did not become ready at $url within ${READY_TIMEOUT_SECONDS}s; see $logfile" 1
}
start_backend() {
  (
    cd "$CASINO_DIR/backend"
    unset JWT_PRIVATE_KEY_PEM JWT_PUBLIC_KEY_PEM
    export SPRING_PROFILES_ACTIVE="$PROFILE" CASINO_PREVIEW_ENABLED="true" CASINO_PREVIEW_LOCAL_ONLY="true" CASINO_ALLOWED_ORIGIN="$WEB_URL" \
      SERVER_ADDRESS="127.0.0.1" SERVER_PORT="$API_PORT" DB_URL="jdbc:postgresql://127.0.0.1:$DB_PORT/casino" \
      DB_USER="casino" DB_PASSWORD="$PREVIEW_DB_PASSWORD" IDENTITY_HASH_PEPPER="$IDENTITY_HASH_PEPPER"
    exec java -jar "$ARTIFACT_DIR/backend.jar" >>"$LOG_DIR/backend.log" 2>&1 </dev/null
  ) &
  local pid=$!
  echo "$pid" >"$RUN_DIR/backend.pid"; disown "$pid" 2>/dev/null || true
  info "backend: starting pid $pid (profile $PROFILE, loopback 127.0.0.1:$API_PORT)"
  wait_http_up "backend" "$API_URL/actuator/health/readiness" "$RUN_DIR/backend.pid" "$LOG_DIR/backend.log" "$API_PORT"
}
start_frontend() {
  if [ ! -x "$CASINO_DIR/frontend/node_modules/.bin/vite" ]; then
    info "installing frontend dependencies for preview server"
    ( cd "$CASINO_DIR/frontend" && npm ci --no-audit --no-fund ) >>"$LOG_DIR/build-frontend.log" 2>&1 || die "npm ci failed; see $LOG_DIR/build-frontend.log" 1
  fi
  (
    cd "$CASINO_DIR/frontend"
    exec node "$CASINO_DIR/frontend/node_modules/vite/bin/vite.js" preview --host 127.0.0.1 --port "$WEB_PORT" --strictPort \
      --outDir "$ARTIFACT_DIR/frontend-dist" >>"$LOG_DIR/frontend.log" 2>&1 </dev/null
  ) &
  local pid=$!
  echo "$pid" >"$RUN_DIR/frontend.pid"; disown "$pid" 2>/dev/null || true
  info "frontend: starting pid $pid (loopback 127.0.0.1:$WEB_PORT, immutable dist $PREVIEW_VERSION)"
  wait_http_up "frontend" "$WEB_URL/" "$RUN_DIR/frontend.pid" "$LOG_DIR/frontend.log" "$WEB_PORT"
}
launch_preview() {
  ensure_dirs; require_launch_prereqs; ensure_clean_source
  local running_version running_sha running_manifest
  if [ -n "$(running_pid_file "$RUN_DIR/backend.pid" "backend.jar")" ] && [ -n "$(running_pid_file "$RUN_DIR/frontend.pid" "vite/bin/vite.js preview")" ]; then
    running_version="$(state_get PREVIEW_VERSION)"; running_sha="$(state_get SOURCE_SHA)"; running_manifest="$(state_get MANIFEST_FILE)"
    if [ "$running_version" != "$PREVIEW_VERSION" ] || [ "$running_sha" != "$SOURCE_SHA" ] || [ "$running_manifest" != "$MANIFEST_FILE" ]; then
      die "preview already running version '${running_version:-unknown}' (source ${running_sha:-unknown}) but current checkout expects '$PREVIEW_VERSION' (source $SOURCE_SHA); run '$0 stop' then '$0 launch' or '$0 recover'" 1
    fi
    verify_artifacts
    info "preview already running; reporting status"; status_preview; return $?
  fi
  if [ -f "$RUN_DIR/backend.pid" ] || [ -f "$RUN_DIR/frontend.pid" ]; then
    info "cleaning stale or partial preview process records before launch"
    stop_process "frontend" "$RUN_DIR/frontend.pid" "vite/bin/vite.js preview" >/dev/null
    stop_process "backend" "$RUN_DIR/backend.pid" "backend.jar" >/dev/null
  fi
  local db_running=0
  if docker inspect -- "$DB_CONTAINER" >/dev/null 2>&1; then
    container_is_preview || die "container '$DB_CONTAINER' exists but is not preview-managed for this preview instance; refusing to touch it" 1
    if [ "$(docker inspect --format '{{.State.Running}}' -- "$DB_CONTAINER" 2>/dev/null || true)" = "true" ]; then db_running=1; fi
  fi
  if docker volume inspect -- "$DB_VOLUME" >/dev/null 2>&1; then
    volume_is_preview || die "volume '$DB_VOLUME' exists but is not preview-managed for this preview instance; refusing to use it" 1
  fi
  ensure_ports_free "$db_running"
  ensure_postgres_image; ensure_artifacts; start_postgres
  : >"$LOG_DIR/backend.log"; : >"$LOG_DIR/frontend.log"
  start_backend; start_frontend
  local tmp_state="$RUN_DIR/state.env.tmp"
  printf 'STARTED_AT=%s\nPREVIEW_VERSION=%s\nSOURCE_SHA=%s\nMANIFEST_FILE=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$PREVIEW_VERSION" "$SOURCE_SHA" "$MANIFEST_FILE" >"$tmp_state"
  mv "$tmp_state" "$RUN_DIR/state.env"
  printf '%s launch version=%s sourceSha=%s manifest=%s\n' "$(state_get STARTED_AT)" "$PREVIEW_VERSION" "$SOURCE_SHA" "$MANIFEST_FILE" >>"$LOG_DIR/launch.log"
  info "preview ready: frontend=$WEB_URL backend=$API_URL"
  info "version=$PREVIEW_VERSION sourceSha=$SOURCE_SHA dataset=$(dataset_version)"
  info "manifest=$MANIFEST_FILE"; info "logs=$LOG_DIR (use '$0 status', '$0 stop', '$0 recover')"
}
stop_process() {
  local name="$1" pidfile="$2" marker="$3" pid cmd i=0
  if [ ! -f "$pidfile" ]; then info "$name: not running (no pid file)"; return 0; fi
  pid="$(tr -d '[:space:]' < "$pidfile")"
  if ! is_uint "$pid" || ! kill -0 -- "$pid" 2>/dev/null; then rm -f "$pidfile"; info "$name: not running (stale pid file removed)"; return 0; fi
  if ! process_owned "$pid" "$marker"; then rm -f "$pidfile"; info "$name: pid $pid does not match expected preview process; left untouched and removed stale pid file"; return 0; fi
  kill -TERM -- "$pid" 2>/dev/null || true
  while kill -0 -- "$pid" 2>/dev/null && [ "$i" -lt 15 ]; do sleep 1; i=$((i + 1)); done
  if kill -0 -- "$pid" 2>/dev/null; then kill -KILL -- "$pid" 2>/dev/null || true; info "$name: forced stop pid $pid"; else info "$name: stopped pid $pid"; fi
  rm -f "$pidfile"
}
stop_preview() {
  ensure_dirs
  local touched=0
  if [ -n "$(running_pid_file "$RUN_DIR/frontend.pid" "vite/bin/vite.js preview")" ] || [ -n "$(running_pid_file "$RUN_DIR/backend.pid" "backend.jar")" ]; then touched=1; fi
  stop_process "frontend" "$RUN_DIR/frontend.pid" "vite/bin/vite.js preview"
  stop_process "backend" "$RUN_DIR/backend.pid" "backend.jar"
  if command -v docker >/dev/null 2>&1 && docker inspect -- "$DB_CONTAINER" >/dev/null 2>&1; then
    if container_is_preview; then
      if [ "$(docker inspect --format '{{.State.Running}}' -- "$DB_CONTAINER" 2>/dev/null || true)" = "true" ]; then
        touched=1
        docker stop -- "$DB_CONTAINER" >>"$LOG_DIR/docker.log" 2>&1 || die "failed to stop preview PostgreSQL container; see $LOG_DIR/docker.log" 1
        info "postgres: stopped container $DB_CONTAINER"
      else
        info "postgres: container $DB_CONTAINER already stopped"
      fi
    else
      die "container $DB_CONTAINER is not preview-managed for this preview instance; refusing to stop it" 1
    fi
  fi
  rm -f "$RUN_DIR/state.env"
  if [ "$touched" = "0" ]; then info "preview already stopped"; else info "preview stopped; artefacts, logs and preview data volume preserved (use 'recover' for a clean state)"; fi
}
status_preview() {
  ensure_dirs
  local version sha manifest dataset bpid fpid backend_ok=0 frontend_ok=0 db_ok=0 db_state="absent" backend_health="unhealthy" frontend_health="unhealthy"
  version="$(state_get PREVIEW_VERSION)"; sha="$(state_get SOURCE_SHA)"; manifest="$(state_get MANIFEST_FILE)"; dataset="$(dataset_version)"
  bpid="$(running_pid_file "$RUN_DIR/backend.pid" "backend.jar")"; fpid="$(running_pid_file "$RUN_DIR/frontend.pid" "vite/bin/vite.js preview")"
  if [ -n "$bpid" ] && http_ok "$API_URL/actuator/health" && http_ok "$API_URL/actuator/health/liveness" && http_ok "$API_URL/actuator/health/readiness"; then backend_ok=1; fi
  if [ -n "$fpid" ] && http_ok "$WEB_URL/"; then frontend_ok=1; fi
  if command -v docker >/dev/null 2>&1; then
    db_state="$(docker inspect --format '{{.State.Status}}/{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' -- "$DB_CONTAINER" 2>/dev/null || true)"
    [ -n "$db_state" ] || db_state="absent"
    if [ "$db_state" = "running/healthy" ] && container_is_preview; then db_ok=1; fi
  fi
  if [ "$backend_ok" = 1 ]; then backend_health="healthy"; fi
  if [ "$frontend_ok" = 1 ]; then frontend_health="healthy"; fi
  printf 'preview status\n'
  printf '  version: %s\n  sourceSha: %s\n  manifest: %s\n  dataset: %s\n' "${version:-unknown}" "${sha:-unknown}" "${manifest:-none}" "$dataset"
  printf '  backend: %s %s (%s)\n  frontend: %s %s (%s)\n  postgres: %s %s\n' "${bpid:-stopped}" "$API_URL" "$backend_health" "${fpid:-stopped}" "$WEB_URL" "$frontend_health" "$DB_CONTAINER" "$db_state"
  if [ "$backend_ok" = 1 ] && [ "$frontend_ok" = 1 ] && [ "$db_ok" = 1 ]; then printf 'preview: healthy\n'; return 0; fi
  if [ -z "$bpid" ] && [ -z "$fpid" ] && [ "$db_ok" = 0 ]; then
    case "$db_state" in running/*) printf 'preview: degraded (postgres state %s)\n' "$db_state" ;; *) printf 'preview: stopped\n' ;; esac
  else
    printf 'preview: degraded\n'
  fi
  return 3
}
recover_preview() {
  ensure_dirs; ensure_clean_source; require_launch_prereqs
  local container_id="" current_id="" volume_exists=0
  if docker inspect -- "$DB_CONTAINER" >/dev/null 2>&1; then
    container_is_preview || die "container $DB_CONTAINER is not preview-managed for this preview instance; refusing recovery" 1
    container_id="$(docker inspect --format '{{.Id}}' -- "$DB_CONTAINER" 2>/dev/null || true)"
    [ -n "$container_id" ] || die "could not resolve container id for $DB_CONTAINER; refusing recovery" 1
  fi
  if docker volume inspect -- "$DB_VOLUME" >/dev/null 2>&1; then
    volume_is_preview || die "volume $DB_VOLUME is not preview-managed for this preview instance; refusing recovery" 1
    volume_exists=1
  fi
  if [ -f "$STATE_DIR/preview.env" ] && [ "$(file_mode "$STATE_DIR/preview.env")" != "600" ]; then die "preview secret file $STATE_DIR/preview.env must be mode 600; refusing recovery (chmod 600 it or delete it to rotate)" 5; fi
  stop_preview
  info "recovering preview to clean known-good state (preview-only container/volume only)"
  if [ -n "$container_id" ]; then
    container_is_preview || die "container $DB_CONTAINER ownership changed before removal; refusing recovery" 1
    current_id="$(docker inspect --format '{{.Id}}' -- "$DB_CONTAINER" 2>/dev/null || true)"
    [ "$current_id" = "$container_id" ] || die "container $DB_CONTAINER changed before removal; refusing recovery" 1
    docker rm -f -- "$container_id" >>"$LOG_DIR/docker.log" 2>&1 || die "failed to remove preview PostgreSQL container; see $LOG_DIR/docker.log" 1
  fi
  if [ "$volume_exists" = 1 ]; then
    volume_is_preview || die "volume $DB_VOLUME ownership changed before removal; refusing recovery" 1
    docker volume rm -- "$DB_VOLUME" >>"$LOG_DIR/docker.log" 2>&1 || die "failed to remove preview PostgreSQL volume; see $LOG_DIR/docker.log" 1
  fi
  rm -f "$STATE_DIR/dataset.json" "$RUN_DIR/state.env"
  launch_preview
  if [ -f "$SEED_HOOK" ]; then info "running preview seed hook after recovery"; run_seed_hook "seed"; else info "preview is clean and unseeded (seed hook not installed; board #200 adds $SEED_HOOK)"; fi
}
run_seed_hook() {
  local mode="$1" version sha manifest head_sha dataset_file="$STATE_DIR/dataset.json"
  ensure_dirs
  if [ ! -f "$SEED_HOOK" ]; then die "preview seed hook not installed at $SEED_HOOK (delivered by board #200); '$mode' refused" 2; fi
  [ -x "$SEED_HOOK" ] || die "preview seed hook $SEED_HOOK is not executable; '$mode' refused" 2
  load_state_env
  version="$(state_get PREVIEW_VERSION)"; sha="$(state_get SOURCE_SHA)"; manifest="$(state_get MANIFEST_FILE)"
  head_sha="$(git -C "$PROJECT_ROOT" rev-parse HEAD 2>/dev/null || true)"
  if [ -z "$sha" ]; then sha="$head_sha"; fi
  if [ -z "$version" ]; then version="0.1.0-preview.${sha:0:12}"; fi
  if [ -z "$manifest" ]; then manifest="$(find "$ARTIFACTS_DIR" -maxdepth 2 -type f -name manifest.json 2>/dev/null | sort | tail -n 1 || true)"; fi
  (
    unset JWT_PRIVATE_KEY_PEM JWT_PUBLIC_KEY_PEM
    export CASINO_PREVIEW_ENABLED="true" CASINO_PREVIEW_LOCAL_ONLY="true" SPRING_PROFILES_ACTIVE="$PROFILE" PREVIEW_DIR="$PREVIEW_DIR" \
      PREVIEW_VERSION="$version" PREVIEW_SOURCE_SHA="$sha" PREVIEW_METADATA_FILE="$manifest" \
      PREVIEW_DATASET_METADATA_FILE="$dataset_file" PREVIEW_API_URL="$API_URL" PREVIEW_WEB_URL="$WEB_URL" \
      DB_URL="jdbc:postgresql://127.0.0.1:$DB_PORT/casino" DB_USER="casino" DB_PASSWORD="$PREVIEW_DB_PASSWORD" \
      IDENTITY_HASH_PEPPER="$IDENTITY_HASH_PEPPER"
    exec "$SEED_HOOK" "$mode"
  )
  info "dataset version: $(dataset_version)"
}
manifest_preview() {
  ensure_dirs; require_cmd git; require_cmd node; ensure_clean_source
  if [ ! -f "$MANIFEST_FILE" ]; then die "no immutable preview artefacts for $PREVIEW_VERSION ($SOURCE_SHA); run '$0 build' or '$0 launch'" 4; fi
  verify_artifacts
  printf '%s\n' "$MANIFEST_FILE"; cat "$MANIFEST_FILE"
}
build_preview() { ensure_dirs; require_build_prereqs; ensure_clean_source; ensure_artifacts; printf 'manifest=%s\n' "$MANIFEST_FILE"; }
logs_preview() {
  local target="${1:-backend}" lines="${2:-60}" file
  case "$target" in backend|frontend|launch|docker|build-backend|build-frontend) ;; *) die "unknown log target '$target' (use backend, frontend, launch, docker, build-backend, build-frontend)" 2 ;; esac
  case "$lines" in ''|*[!0-9]*) die "logs lines must be a non-negative integer (got '$lines')" 2 ;; esac
  ensure_dirs; file="$LOG_DIR/$target.log"
  [ -f "$file" ] || die "log file $file does not exist yet" 1
  tail -n "$lines" "$file"
}
usage() {
  cat <<EOF
Local-only Online Casino Core Platform preview harness (board #199)
Usage: $0 <command>
Commands:
  build    Build/verify immutable preview artefacts for HEAD (manifest.json)
  launch   Build if needed, start Postgres/backend/frontend, wait until healthy (idempotent)
  status   Show version, source SHA, manifest, dataset version, pids and health checks
  stop     Gracefully stop frontend, backend and preview Postgres (idempotent)
  recover  Stop, reset preview-only Postgres volume, launch clean, run seed hook if present
  seed     Run preview seed hook (casino/scripts/preview-seed.sh seed; board #200)
  reset    Run preview reset hook (casino/scripts/preview-seed.sh reset; board #200)
  manifest Verify and print the immutable artefact manifest for HEAD
  logs [target [lines]]  Tail backend|frontend|launch|docker|build-backend|build-frontend logs
  help     Show this help
Local URLs: frontend $WEB_URL  backend $API_URL  (loopback 127.0.0.1 only)
State/artefacts/logs: $PREVIEW_DIR (gitignored; secrets in state/preview.env mode 600; delete it and run recover to rotate)
EOF
}
validate_preview_resource_names
case "${1:-help}" in
  build) run_locked build_preview ;;
  launch) run_locked launch_preview ;;
  status) status_preview ;;
  stop) run_locked stop_preview ;;
  recover) run_locked recover_preview ;;
  seed) run_locked run_seed_hook seed ;;
  reset) run_locked run_seed_hook reset ;;
  manifest) manifest_preview ;;
  logs) shift || true; logs_preview "$@" ;;
  help|-h|--help) usage ;;
  *) usage >&2; exit 2 ;;
esac
