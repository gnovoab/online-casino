#!/usr/bin/env bash
# uat-setup-check (ai-task-board#240, #317): read-only, credential-free check of the UAT environment and variables.
# Decision logic is offline (tested by uat-setup-check.test.sh on fixture JSON); `run` only fetches the two public
# API replies. Sets nothing, holds no secret. Reuses valid_date from uat-release.sh. Bash 3.2 compatible.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=uat-release.sh
. "$HERE/uat-release.sh"
OWNER_LOGIN="gnovoab"; OWNER_ID="6390215"; ENV_NAME="uat-release"; BACKSTOP="2027-01-31"; WARN_DAYS=5
NOT_CHECKED="branch protection details (strict, enforce_admins, required checks), secrets, rulesets bypass details"
# san <text>: printable, table-safe, at most 80 characters (API text is data, never markup).
san() { printf '%s' "$1" | tr -c '[:alnum:] ._()@:/,+=-' '?' | cut -c1-80; }
# daynum <YYYY-MM-DD>: days since a fixed epoch (valid dates only).
daynum() {
  local y=$((10#${1:0:4})) m=$((10#${1:5:2})) d=$((10#${1:8:2})) era yoe doy
  if (( m <= 2 )); then y=$((y - 1)); fi
  era=$((y / 400)); yoe=$((y - era * 400)); doy=$(( (153 * ((m + 9) % 12) + 2) / 5 + d - 1 ))
  echo $(( era * 146097 + yoe * 365 + yoe / 4 - yoe / 100 + doy ))
}
# blocked <why>: the check itself could not read the settings; fails closed.
blocked() { printf 'BLOCKED: UAT setup check could not read the settings\nNothing needed from you.\n%s\nNot checked: everything (no reliable reply).\n' "$(san "$1")"; exit 1; }
# row <fail|warn> <setting> <expected> <actual> <change>
row() {
  ROWS="$ROWS| $2 | $3 | $(san "$4") | $5 |"$'\n'
  if [ "$1" = fail ]; then FAILS=$((FAILS + 1)); else WARNS=$((WARNS + 1)); fi
}
# check <environments.json> <rulesets.json>: needs UAT_ENABLED UAT_EXPIRES_ON TODAY. Prints the report; exit 0 only if no row is a failure.
check() {
  local envf="$1" rsf="$2" e rev psr pol left ex rs
  ROWS=""; FAILS=0; WARNS=0; left=""
  jq -e '.environments | type == "array"' "$envf" > /dev/null 2>&1 || blocked "environments reply is empty, not JSON, or has no environments list"
  jq -e 'type == "array"' "$rsf" > /dev/null 2>&1 || blocked "rulesets reply is empty, not JSON, or not a list"
  valid_date "${TODAY:-}" || blocked "TODAY is not a real date"
  e="$(jq -c '[.environments[] | select(.name == "'"$ENV_NAME"'")] | first // empty' "$envf")"
  if [ -z "$e" ]; then
    row fail "environment $ENV_NAME" exists "missing" "Settings, Environments, New environment: $ENV_NAME"
  else
    jq -e '(.can_admins_bypass | type == "boolean") and (.protection_rules | type == "array") and has("deployment_branch_policy")' <<< "$e" > /dev/null 2>&1 \
      || blocked "environment reply lacks can_admins_bypass, protection_rules or deployment_branch_policy"
    rev="$(jq -r '[.protection_rules[] | select(.type == "required_reviewers") | .reviewers[]? | "\(.type) \(.reviewer.login) (\(.reviewer.id))"] | sort | join(", ")' <<< "$e")"
    [ "$rev" = "User $OWNER_LOGIN ($OWNER_ID)" ] \
      || row fail "required reviewer" "only $OWNER_LOGIN ($OWNER_ID)" "${rev:-none}" "Environment $ENV_NAME, Required reviewers: exactly $OWNER_LOGIN"
    psr="$(jq -r '[.protection_rules[] | select(.type == "required_reviewers") | .prevent_self_review] | if length == 0 then "none" else (.[0] | if type == "boolean" then tostring else "bad" end) end' <<< "$e")"
    case "$psr" in
      false|none) ;;  # none: no reviewer rule, already reported above
      true) row fail "prevent self-review" false true "Uncheck Prevent self-review until the agent dispatch identity (#276) exists" ;;
      *) blocked "prevent_self_review is not a boolean" ;;
    esac
    [ "$(jq -r '.can_admins_bypass' <<< "$e")" = false ] || row fail "admin bypass" "not allowed" "allowed" "Environment $ENV_NAME, uncheck Allow administrators to bypass"
    pol="$(jq -r 'if .deployment_branch_policy == null then "none"
      elif (.deployment_branch_policy.protected_branches | type) != "boolean" or (.deployment_branch_policy.custom_branch_policies | type) != "boolean" then "malformed"
      elif .deployment_branch_policy.protected_branches and (.deployment_branch_policy.custom_branch_policies | not) then "protected_branches"
      elif .deployment_branch_policy.custom_branch_policies and (.deployment_branch_policy.protected_branches | not) then "custom"
      else "malformed" end' <<< "$e")"
    case "$pol" in
      protected_branches) ;;
      none) row fail "deployment branches" "protected_branches (accepted)" "all branches" "Environment $ENV_NAME, Deployment branches: Protected branches only" ;;
      custom) row fail "deployment branches" "protected_branches (accepted)" "custom branch policy" "Environment $ENV_NAME, Deployment branches: Protected branches only" ;;
      *) blocked "deployment_branch_policy has unexpected fields" ;;
    esac
  fi
  [ "${UAT_ENABLED:-}" = true ] || row fail "UAT_ENABLED" true "${UAT_ENABLED:-not set} (kill switch, publish is off)" "Variables, UAT_ENABLED = true when you want UAT open"
  ex="${UAT_EXPIRES_ON:-}"
  if ! valid_date "$ex"; then
    row fail "UAT_EXPIRES_ON" "real YYYY-MM-DD, UTC" "${ex:-not set}" "Variables, UAT_EXPIRES_ON = a date such as 2027-01-20"
  elif [[ "$TODAY" > "$ex" ]]; then
    row fail "UAT_EXPIRES_ON" "today or later" "$ex (expired)" "Variables, UAT_EXPIRES_ON = a new date, at most $BACKSTOP"
  elif [[ "$ex" > "$BACKSTOP" ]]; then
    row fail "UAT_EXPIRES_ON" "at most $BACKSTOP" "$ex" "Variables, UAT_EXPIRES_ON = a date up to $BACKSTOP"
  else
    left=$(( $(daynum "$ex") - $(daynum "$TODAY") ))
    if (( left <= WARN_DAYS )); then row warn "UAT_EXPIRES_ON" "more than $WARN_DAYS days left" "$ex ($left left)" "Renew: Variables, UAT_EXPIRES_ON = a later date, at most $BACKSTOP"; fi
  fi
  while IFS= read -r rs; do
    [ -z "$rs" ] || row fail "repository ruleset" "none" "$rs" "Settings, Rules, Rulesets: review or remove"
  done <<< "$(jq -r '.[] | "\(.name // "unnamed") (id \(.id // "?"))"' "$rsf")"
  report "$left"
}
# report <days left or empty>: Owner Message Standard shape (state, action, table, details, ask).
report() {
  local what="change the settings in the table" where="GitHub repo Settings (Environments, Secrets and variables, Rules)"
  if (( FAILS > 0 )); then echo "WAITING ON YOU: UAT setup has $FAILS setting(s) to fix"
  elif (( WARNS > 0 )); then echo "WAITING ON YOU: UAT window ends in ${1} day(s)"; what="renew UAT_EXPIRES_ON"; where="GitHub repo Settings, Secrets and variables, Actions, Variables"
  else echo "DONE: UAT setup is correct"; fi
  if (( FAILS + WARNS > 0 )); then echo "Action: $what | Where: $where | Paste: nothing"; printf '\n| Setting | Expected | Actual | What to change |\n| --- | --- | --- | --- |\n%s' "$ROWS"; else echo "Nothing needed from you."; fi
  printf '\nDetails\n'
  [ -z "$1" ] || echo "Days remaining: $1 (UTC, backstop $BACKSTOP)"
  echo "Accepted setting: deployment branches = protected_branches; equivalent to main only only while main is protected; branch protection details not checked."
  echo "Not checked: $NOT_CHECKED."
  if (( FAILS + WARNS > 0 )); then printf '\nAsk: %s in %s.\n' "$what" "$where"; fi
  (( FAILS == 0 ))
}
# run: fetch the two public replies (built-in token read, no secret) and check. Env: GH_TOKEN GITHUB_REPOSITORY UAT_ENABLED UAT_EXPIRES_ON.
run() {
  local d out rc=0; d="$(mktemp -d "${TMPDIR:-/tmp}/uat-setup.XXXXXX")"
  gh api "repos/$GITHUB_REPOSITORY/environments?per_page=100" > "$d/env.json" 2> /dev/null || : > "$d/env.json"
  gh api "repos/$GITHUB_REPOSITORY/rulesets" > "$d/rs.json" 2> /dev/null || : > "$d/rs.json"
  TODAY="$(date -u +%F)"; export TODAY
  out="$(check "$d/env.json" "$d/rs.json")" || rc=$?
  rm -rf "$d"; echo "$out"
  [ -z "${GITHUB_STEP_SUMMARY:-}" ] || echo "$out" >> "$GITHUB_STEP_SUMMARY"
  return "$rc"
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
