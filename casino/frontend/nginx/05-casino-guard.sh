#!/bin/sh
# Fail-closed start-up guard (ai-task-board#269/#270). Runs FIRST from /docker-entrypoint.d (the
# official entrypoint skips non-executable scripts, hence COPY --chmod=0555 and the 05- prefix).
# Any failure exits non-zero, so the container stops before nginx is ever started.
# Logs only the allowlisted marker value: never env dumps, hostnames or origins (public repo).
set -eu
LC_ALL=C
export LC_ALL

# Paths are fixed. Only the explicit test flag (never set in the image) allows overrides.
SRC=/opt/casino/index.html
DIR=/tmp/casino-web
CONF_DIR=/tmp/casino-nginx
TMP_DIR=/tmp/nginx
if [ "${CASINO_GUARD_TEST:-}" = 1 ]; then
  SRC="${CASINO_INDEX_SRC:-$SRC}"; DIR="${CASINO_RUNTIME_DIR:-$DIR}"; TMP_DIR="${CASINO_NGINX_TMP:-$TMP_DIR}"
  CONF_DIR="${NGINX_ENVSUBST_OUTPUT_DIR:-$CONF_DIR}"
fi
EMPTY='<meta name="casino-environment" content="" />'
UAT='<meta name="casino-environment" content="uat" />'

die() { echo "casino-guard: ERROR: $*" >&2; exit 1; }
count() { grep -oF -- "$2" "$1" | wc -l | tr -d ' '; }

# 0. Production defaults: no path overrides, and the resolver comes only from resolv.conf (the
# entrypoint then overwrites NGINX_LOCAL_RESOLVERS; any injected value cannot survive).
if [ "${CASINO_GUARD_TEST:-}" != 1 ]; then
  [ -z "${CASINO_INDEX_SRC:-}${CASINO_RUNTIME_DIR:-}${CASINO_NGINX_TMP:-}" ] || die "path overrides are not allowed"
  [ "${NGINX_ENVSUBST_OUTPUT_DIR:-}" = /tmp/casino-nginx ] || die "NGINX_ENVSUBST_OUTPUT_DIR was changed"
fi
[ "${NGINX_ENVSUBST_TEMPLATE_DIR:-/etc/nginx/templates}" = /etc/nginx/templates ] || die "NGINX_ENVSUBST_TEMPLATE_DIR was changed"
[ "${NGINX_ENVSUBST_TEMPLATE_SUFFIX:-.template}" = .template ] || die "NGINX_ENVSUBST_TEMPLATE_SUFFIX was changed"
[ "${NGINX_ENTRYPOINT_LOCAL_RESOLVERS:-}" = 1 ] || die "NGINX_ENTRYPOINT_LOCAL_RESOLVERS must be 1"

# 1. BACKEND_HOST: one Render host label, lower case, no leading or trailing hyphen.
host="${BACKEND_HOST:-}"
case "$host" in *[!a-z0-9.-]*) die "BACKEND_HOST has forbidden characters" ;; esac
printf '%s\n' "$host" | grep -Eq '^[a-z0-9]([a-z0-9-]*[a-z0-9])?\.onrender\.com$' || die "BACKEND_HOST is not an allowed onrender.com host"

# 2. CASINO_ALLOWED_ORIGIN: an https origin on the default port only (no port, path, query, quotes
# or spaces; a browser never sends :443, so an explicit port could never match).
origin="${CASINO_ALLOWED_ORIGIN:-}"
case "$origin" in *[!a-z0-9.:/-]*) die "CASINO_ALLOWED_ORIGIN has forbidden characters" ;; esac
printf '%s\n' "$origin" | grep -Eq '^https://[a-z0-9]([a-z0-9.-]*[a-z0-9])?$' || die "CASINO_ALLOWED_ORIGIN is not an https origin"

# 3. Template filter must be exactly the variable list, so env substitution cannot widen (N2).
[ "${NGINX_ENVSUBST_FILTER:-}" = '^(BACKEND_HOST|FOOTBALL_BACKEND_HOST|CASINO_ALLOWED_ORIGIN|NGINX_LOCAL_RESOLVERS)$' ] || die "NGINX_ENVSUBST_FILTER was changed"

# 4. Environment marker allowlist: uat or empty (unset counts as empty); anything else fails.
env="${CASINO_ENVIRONMENT:-}"
case "$env" in "" | uat) ;; *) die "CASINO_ENVIRONMENT must be uat or empty" ;; esac

# 4b. FOOTBALL_BACKEND_HOST: required in uat; optional (empty) outside uat so the shared image still
# starts; when set it must have the same one-label onrender.com shape as BACKEND_HOST (#439/#435).
fb="${FOOTBALL_BACKEND_HOST:-}"
if [ "$env" = uat ] && [ -z "$fb" ]; then die "FOOTBALL_BACKEND_HOST is required when CASINO_ENVIRONMENT is uat"; fi
if [ -n "$fb" ]; then
  case "$fb" in *[!a-z0-9.-]*) die "FOOTBALL_BACKEND_HOST has forbidden characters" ;; esac
  printf '%s\n' "$fb" | grep -Eq '^[a-z0-9]([a-z0-9-]*[a-z0-9])?\.onrender\.com$' || die "FOOTBALL_BACKEND_HOST is not an allowed onrender.com host"
fi

# 5. Exactly one marker element, and exactly one empty marker, in the built index.html.
[ -f "$SRC" ] || die "built index.html is missing"
[ "$(count "$SRC" '<meta name="casino-environment"')" = 1 ] || die "marker element count is not 1 in the built index.html"
[ "$(count "$SRC" "$EMPTY")" = 1 ] || die "empty marker string count is not 1 in the built index.html"

# 6. One serving path: always write the runtime copy (also when empty), served by nginx from DIR.
mkdir -p "$DIR" "$CONF_DIR" "$TMP_DIR"
rm -f "$CONF_DIR/casino.conf" # a stale rendered config must never satisfy 25-casino-verify.sh
rm -f "$DIR/index.html.tmp" "$DIR/index.html.verify" # a stale read-only temp must not break a restart
if [ "$env" = uat ]; then
  sed "s|$EMPTY|$UAT|" "$SRC" > "$DIR/index.html.tmp"
else
  cp "$SRC" "$DIR/index.html.tmp"
fi
chmod 0444 "$DIR/index.html.tmp"
mv -f "$DIR/index.html.tmp" "$DIR/index.html"

# 7. Verify the result: one marker element, the expected string once, differing only in that line
# (proved by reversing the rewrite and comparing byte for byte; BusyBox has no diff -u markers to count).
out="$DIR/index.html"
[ "$(count "$out" '<meta name="casino-environment"')" = 1 ] || die "marker element count is not 1 after rewrite"
if [ "$env" = uat ]; then
  [ "$(count "$out" "$UAT")" = 1 ] && [ "$(count "$out" "$EMPTY")" = 0 ] || die "uat marker not written exactly once"
  sed "s|$UAT|$EMPTY|" "$out" > "$DIR/index.html.verify"
  cmp -s "$SRC" "$DIR/index.html.verify" || die "runtime copy differs beyond the marker line"
  rm -f "$DIR/index.html.verify"
else
  cmp -s "$SRC" "$out" || die "runtime copy differs from the built index.html"
fi
echo "casino-guard: ok marker=${env:-empty}"
