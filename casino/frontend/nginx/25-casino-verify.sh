#!/bin/sh
# Fail-closed post-render check (ai-task-board#269/#270). Runs after 20-envsubst-on-templates.sh:
# the rendered config must be fully substituted and the resolver and backend lines strictly shaped.
set -eu
LC_ALL=C
export LC_ALL
F=/tmp/casino-nginx/casino.conf
if [ "${CASINO_GUARD_TEST:-}" = 1 ]; then F="${CASINO_RENDERED_CONF:-$F}"; fi
die() { echo "casino-verify: ERROR: $*" >&2; exit 1; }
[ -s "$F" ] || die "rendered config is missing or empty"
if grep -qF '${' "$F"; then die "unreplaced variable in rendered config"; fi
IP='[0-9]{1,3}(\.[0-9]{1,3}){3}'
V6='\[[0-9a-f:]+(%[A-Za-z0-9_.-]+)?\]'
[ "$(grep -cE '^[[:space:]]*resolver ' "$F")" = 1 ] || die "resolver line count is not 1"
grep -Eq "^[[:space:]]*resolver (($IP|$V6)[[:space:]]+)+valid=30s ipv6=off;\$" "$F" || die "resolver line is malformed"
grep -Eq '^[[:space:]]*set \$backend_host "[a-z0-9]([a-z0-9-]*[a-z0-9])?\.onrender\.com";$' "$F" || die "backend host line is malformed"
# Football Sportsbook host: exactly one line. In uat it must be a valid host; outside uat the empty
# value (unset default) is allowed so the shared image still renders (#439/#435).
[ "$(grep -cE '^[[:space:]]*set \$football_backend_host ' "$F")" = 1 ] || die "football backend host line count is not 1"
if [ "${CASINO_ENVIRONMENT:-}" = uat ]; then
  grep -Eq '^[[:space:]]*set \$football_backend_host "[a-z0-9]([a-z0-9-]*[a-z0-9])?\.onrender\.com";$' "$F" || die "football backend host line is malformed"
else
  grep -Eq '^[[:space:]]*set \$football_backend_host ("[a-z0-9]([a-z0-9-]*[a-z0-9])?\.onrender\.com"|"");$' "$F" || die "football backend host line is malformed"
fi
echo "casino-verify: ok"
