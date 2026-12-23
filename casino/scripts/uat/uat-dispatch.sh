#!/bin/bash -p
# ai-task-board#276 (ADR-008 s6): start ONE allow-listed UAT workflow on gnovoab/online-casino as the GitHub App "casino-uat-dispatch".
#
# Usage: uat-dispatch.sh uat-smoke.yml main base_url=https://casino-uat-frontend.onrender.com dry_run=true|false [run_ip_probe=true|false]
#
# Contract (Security Reviewer conditions C1-C9, board #276):
#  - Allow-list is code, not configuration: workflow uat-smoke.yml only, ref main only, inputs base_url, dry_run, run_ip_probe only.
#    uat-deploy, uat-rollback, uat-release and uat-provision (incl. force_rotate) are NOT startable here; adding one is a reviewed code change.
#  - Every argument is validated BEFORE the key is touched and before any network call.
#  - Pure bash + openssl + curl. No jq, no eval, no sourced files, no `set -x`, no temporary files.
#  - Key: read by openssl from its path only (key bytes never in argv, env, a variable or a log). Path is derived from this script's location:
#    <conf>/bin/uat-dispatch.sh reads <conf>/app.pem and <conf>/ids (APP_ID=<n>, INSTALLATION_ID=<n>). Mode checks fail closed.
#  - JWT: RS256, signed with openssl, 9 minutes from iat to exp (limit 10), iat 60 s in the past for clock skew.
#  - The installation token is requested narrowed to repository online-casino and {"actions":"write"}; the response must confirm exactly that.
#    It lives in one shell variable, goes to curl on stdin (`-H @-`), never argv, env, a file or output. No header file exists, so there is nothing to clean up.
#  - Output: `HTTP <status>` and the workflow runs URL on stdout. Refusals and API errors are one fixed line on stderr; no response body is ever echoed.
# Installed read-only (mode 0500) outside every repository; see casino/docs/uat-smoke.md.
set -euo pipefail
umask 077
IFS=$' \t\n'
PATH=/usr/bin:/bin
export PATH
unset BASH_ENV ENV CDPATH GLOBIGNORE

# Tool paths are constants (the offline test substitutes exactly these two lines in a COPY and asserts that nothing else differs).
CURL=/usr/bin/curl
OPENSSL=/usr/bin/openssl

readonly OWNER_REPO='gnovoab/online-casino'
readonly REPO_NAME='online-casino'
readonly ALLOWED_WORKFLOW='uat-smoke.yml'
readonly ALLOWED_REF='main'
readonly BASE_URL_RE='^https://casino-uat-frontend(-[a-z0-9]{1,8})?\.onrender\.com$'
readonly API='https://api.github.com'
readonly TOKEN_REQUEST='{"repositories":["online-casino"],"permissions":{"actions":"write"}}'

refuse() { printf 'uat-dispatch: refused: %s\n' "$1" >&2; exit 2; }
fail() { printf 'uat-dispatch: failed: %s\n' "$1" >&2; exit 1; }

# ---- 1. argument validation (no key, no network) --------------------------------------------------------------------------------------------
[ "$#" -ge 2 ] || refuse 'usage: uat-dispatch.sh uat-smoke.yml main base_url=<url> dry_run=<true|false> [run_ip_probe=<true|false>]'
workflow="$1"; ref="$2"; shift 2
[ "$workflow" = "$ALLOWED_WORKFLOW" ] || refuse "workflow is not on the allow-list (only $ALLOWED_WORKFLOW)"
[ "$ref" = "$ALLOWED_REF" ] || refuse "ref must be exactly $ALLOWED_REF"

base_url=''; dry_run=''; run_ip_probe=''
for arg in "$@"; do
  case "$arg" in *=*) ;; *) refuse 'inputs must be name=value' ;; esac
  name="${arg%%=*}"; value="${arg#*=}"
  case "$name" in
    base_url)
      [ -z "$base_url" ] || refuse 'duplicate input base_url'
      [[ "$value" =~ $BASE_URL_RE ]] || refuse 'base_url is not an allowed UAT frontend origin'
      base_url="$value" ;;
    dry_run)
      [ -z "$dry_run" ] || refuse 'duplicate input dry_run'
      [ "$value" = true ] || [ "$value" = false ] || refuse 'dry_run must be true or false'
      dry_run="$value" ;;
    run_ip_probe)
      [ -z "$run_ip_probe" ] || refuse 'duplicate input run_ip_probe'
      [ "$value" = true ] || [ "$value" = false ] || refuse 'run_ip_probe must be true or false'
      run_ip_probe="$value" ;;
    *) refuse 'input name is not on the allow-list (base_url, dry_run, run_ip_probe)' ;;
  esac
done
[ -n "$base_url" ] || refuse 'base_url is required'
[ -n "$dry_run" ] || refuse 'dry_run is required (never rely on the workflow default)'

body="{\"ref\":\"$ALLOWED_REF\",\"inputs\":{\"base_url\":\"$base_url\",\"dry_run\":\"$dry_run\""
[ -z "$run_ip_probe" ] || body="$body,\"run_ip_probe\":\"$run_ip_probe\""
body="$body}}"

# ---- 2. local checks of the helper, key directory, key and ids (fail closed) --------------------------------------------------------------
fmode() { if [ "$(uname)" = Darwin ]; then stat -f '%Lp' "$1"; else stat -c '%a' "$1"; fi; }
fowner() { if [ "$(uname)" = Darwin ]; then stat -f '%u' "$1"; else stat -c '%u' "$1"; fi; }
me="$(id -u)"
self_dir="$(cd "$(dirname "$0")" && pwd -P)"
conf="$(dirname "$self_dir")"
self="$self_dir/$(basename "$0")"
key="$conf/app.pem"; ids="$conf/ids"

[ -f "$self" ] && [ ! -L "$self" ] || fail 'helper is not a regular file'
[ "$(fowner "$self")" = "$me" ] && (( (8#$(fmode "$self") & 8#0222) == 0 )) || fail 'helper must be owned by the current user and read-only (0500)'
[ -d "$conf" ] && [ ! -L "$conf" ] && [ "$(fowner "$conf")" = "$me" ] && [ "$(fmode "$conf")" = 700 ] || fail 'key directory must be owned by the current user, mode 700'
[ -f "$key" ] && [ ! -L "$key" ] && [ "$(fowner "$key")" = "$me" ] || fail 'key is missing, a symlink or not owned by the current user'
case "$(fmode "$key")" in 400|600) ;; *) fail 'key must be mode 400' ;; esac
[ -f "$ids" ] && [ ! -L "$ids" ] && [ "$(fowner "$ids")" = "$me" ] && (( (8#$(fmode "$ids") & 8#022) == 0 )) || fail 'ids file is missing or writable by others'

app_id=''; installation_id=''
while IFS= read -r line; do
  case "$line" in
    APP_ID=*) [ -z "$app_id" ] || fail 'ids: duplicate APP_ID'; app_id="${line#APP_ID=}" ;;
    INSTALLATION_ID=*) [ -z "$installation_id" ] || fail 'ids: duplicate INSTALLATION_ID'; installation_id="${line#INSTALLATION_ID=}" ;;
    '') ;;
    *) fail 'ids: unexpected line' ;;
  esac
done < "$ids"
[[ "$app_id" =~ ^[0-9]{1,12}$ ]] || fail 'ids: APP_ID must be digits'
[[ "$installation_id" =~ ^[0-9]{1,12}$ ]] || fail 'ids: INSTALLATION_ID must be digits'

# ---- 3. JWT (key read by openssl only) ---------------------------------------------------------------------------------------------------
b64url() { "$OPENSSL" base64 -A | tr '+/' '-_' | tr -d '=\n'; }
now="$(date +%s)"
[[ "$now" =~ ^[0-9]{10,}$ ]] || fail 'clock unavailable'
jwt_h="$(printf '%s' '{"alg":"RS256","typ":"JWT"}' | b64url)"
jwt_p="$(printf '{"iat":%d,"exp":%d,"iss":%d}' "$((now - 60))" "$((now + 480))" "$app_id" | b64url)"
jwt_s="$(printf '%s' "$jwt_h.$jwt_p" | "$OPENSSL" dgst -sha256 -sign "$key" 2>/dev/null | b64url)" || fail 'could not sign the app token'
[ -n "$jwt_s" ] || fail 'could not sign the app token'
jwt="$jwt_h.$jwt_p.$jwt_s"

# ---- 4. API calls: token on stdin only; the response body is never printed --------------------------------------------------------------
# post <bearer> <url> <json>: prints the body, a newline and the HTTP status. Errors from curl are discarded (they could name URLs only).
post() {
  printf 'Authorization: Bearer %s\n' "$1" | "$CURL" -sS --proto '=https' --tlsv1.2 --connect-timeout 10 --max-time 30 -X POST \
    -H @- -H 'Accept: application/vnd.github+json' -H 'X-GitHub-Api-Version: 2022-11-28' -H 'Content-Type: application/json' \
    -H 'User-Agent: casino-uat-dispatch' --data "$3" -w '\n%{http_code}' "$2" 2>/dev/null
}
split_response() { code="${1##*$'\n'}"; resp_body="${1%$'\n'*}"; [[ "$code" =~ ^[0-9]{3}$ ]] || code=000; }

raw="$(post "$jwt" "$API/app/installations/$installation_id/access_tokens" "$TOKEN_REQUEST")" || raw=$'\n000'
unset jwt jwt_s
split_response "$raw"; unset raw
[ "$code" = 201 ] || fail "installation token request: HTTP $code (check the App is installed on $OWNER_REPO and the key is current)"

# Defence in depth: the token must be what was asked for (selected repositories, exactly online-casino, actions write, nothing wider).
compact="$(printf '%s' "$resp_body" | tr -d ' \n\r\t')"; unset resp_body
token_re='"token":"(ghs_[A-Za-z0-9_]{20,})"'
perm_re='"permissions":\{([^}]*)\}'
[[ "$compact" =~ $token_re ]] || fail 'installation token response had no token'
token="${BASH_REMATCH[1]}"
[[ "$compact" =~ $perm_re ]] || fail 'installation token response had no permissions'
perms="${BASH_REMATCH[1]}"
have_actions=0
IFS=',' read -r -a perm_list <<< "$perms"
for p in "${perm_list[@]}"; do
  case "$p" in
    '"actions":"write"') have_actions=1 ;;
    '"metadata":"read"') ;;
    *) fail 'installation token is wider than requested (permissions); not used' ;;
  esac
done
[ "$have_actions" = 1 ] || fail 'installation token lacks actions:write'
case "$compact" in *'"repository_selection":"selected"'*) ;; *) fail 'installation token is not limited to selected repositories; not used' ;; esac
repo_count="$(printf '%s' "$compact" | grep -o '"full_name":"' | wc -l | tr -d ' ')"
[ "$repo_count" = 1 ] && case "$compact" in *"\"full_name\":\"$OWNER_REPO\""*) true ;; *) false ;; esac || fail 'installation token covers other repositories; not used'
unset compact perms perm_list

raw="$(post "$token" "$API/repos/$OWNER_REPO/actions/workflows/$ALLOWED_WORKFLOW/dispatches" "$body")" || raw=$'\n000'
unset token
split_response "$raw"; unset raw resp_body

case "$code" in
  204) printf 'HTTP 204\nhttps://github.com/%s/actions/workflows/%s\n' "$OWNER_REPO" "$ALLOWED_WORKFLOW" ;;
  403) fail 'dispatch: HTTP 403 (App lacks Actions write, or the repository blocks it; if Actions write is granted, Contents read may be required)' ;;
  404) fail 'dispatch: HTTP 404 (workflow not found on main, or the installation does not cover the repository)' ;;
  422) fail 'dispatch: HTTP 422 (the workflow rejected the inputs or ref)' ;;
  *) fail "dispatch: HTTP $code" ;;
esac
