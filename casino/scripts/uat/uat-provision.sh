#!/usr/bin/env bash
# uat-provision helpers (ai-task-board#240, ADR-008 s7.4 as amended) for .github/workflows/uat-provision.yml, tested offline by
# uat-provision.test.sh. Creates the Neon project and the two Render services IF MISSING, nothing else. Reuses guard, die,
# image_name (uat-release.sh) and verify_release (uat-deploy.sh): one guard, no copy. Bash 3.2 compatible.
# Provider keys come ONLY from the environment secrets of `uat` (NEON_API_KEY, RENDER_API_KEY). No value is ever printed, put on a
# command line, written to the summary or kept after the step: keys and request bodies go to curl by stdin or by a file in a
# temporary directory that a trap deletes; response bodies are never printed except the vendor error `message` of a failed call
# (those calls carry no secret value in their body). There is no DELETE, no suspend, no billing, no plan change in this file.
. "$(dirname "${BASH_SOURCE[0]}")/uat-deploy.sh"
NEON_API="https://console.neon.tech/api/v2"
RENDER_API="https://api.render.com/v1"
NEON_PROJECT="casino-uat"
NEON_REGION="aws-eu-central-1"
SVC_BACKEND="casino-uat-backend"
SVC_FRONTEND="casino-uat-frontend"
RENDER_REGION="frankfurt"
RENDER_FREE_PLAN="free"
KEY_RE='^[A-Za-z0-9_.:-]{16,255}$'
OWNER_RE='^(usr|tea)-[a-z0-9]+$'
SRV_RE='^srv-[a-z0-9]+$'
PTMP=""

emit() { printf '%s\n' "$*"; [ -z "${GITHUB_STEP_SUMMARY:-}" ] || printf '%s\n' "$*" >> "$GITHUB_STEP_SUMMARY"; }
# restriction <text>: spending stops at the owner. Ends the job with a clear message the owner can act on.
restriction() { die "RESTRICTION for the owner: $*. Nothing that costs money is chosen or created; the job stops here."; }

# validate_action: allowlist plan | apply | verify.
validate_action() { [[ "${ACTION:-}" =~ ^(plan|apply|verify)$ ]] || die "action must be one of plan, apply, verify"; }
# validate_prov_inputs: action; the two digests are both empty or both well formed and different (no tag is ever accepted).
validate_prov_inputs() {
  validate_action
  if [ -n "${BACKEND_DIGEST:-}${FRONTEND_DIGEST:-}" ]; then validate_inputs; fi
}
# has_digests: true when both digests were given (Render services are only created from verified digests).
has_digests() { [ -n "${BACKEND_DIGEST:-}" ] && [ -n "${FRONTEND_DIGEST:-}" ]; }

# mask_value <value>: masks the value line by line (a multi-line value is not masked as one value).
mask_value() { local l; while IFS= read -r l; do [ -z "$l" ] || printf '::add-mask::%s\n' "$l"; done <<< "$1"; }
# require_keys: both provider keys present and plausibly shaped; names only in messages, values masked at once.
require_keys() {
  local n
  for n in NEON_API_KEY RENDER_API_KEY; do
    [[ "${!n:-}" =~ $KEY_RE ]] || die "environment secret $n is missing or malformed (the owner places it on environment uat)"
    mask_value "${!n}"
  done
}

# api <neon|render> <GET|POST> <path> [bodyfile]: the ONLY network call. Allowlist of method and path; anything else dies before
# sending. POST only when WRITE=true (apply). Prints the HTTP status; the body is left in $PTMP/last.json (never printed here).
api() {
  local svc="$1" m="$2" p="$3" body="${4:-}" base key code
  [[ "$p" =~ ^/[A-Za-z0-9_./?=\&%-]*$ ]] || die "api: refused a path with unexpected characters"
  case "$m" in GET) ;; POST) [ "${WRITE:-false}" = true ] || die "api: refused a write call outside apply (plan and verify are read-only)" ;; *) die "api: refused method $m (only GET and POST exist)" ;; esac
  case "$svc $m" in
    "neon GET") [[ "$p" =~ ^/projects(\?[A-Za-z0-9_=\&%.-]*)?$ ]] || die "api: refused neon GET $p"; base="$NEON_API"; key="${NEON_API_KEY:-}" ;;
    "neon POST") [ "$p" = /projects ] || die "api: refused neon POST $p"; base="$NEON_API"; key="${NEON_API_KEY:-}" ;;
    "render GET") [[ "$p" =~ ^/(owners|services)(\?[A-Za-z0-9_=\&%.-]*)?$ ]] || die "api: refused render GET $p"; base="$RENDER_API"; key="${RENDER_API_KEY:-}" ;;
    "render POST") [ "$p" = /services ] || die "api: refused render POST $p"; base="$RENDER_API"; key="${RENDER_API_KEY:-}" ;;
    *) die "api: refused $svc $m" ;;
  esac
  [ -n "$key" ] || die "api: no key for $svc"
  if [ "$m" = POST ]; then
    [ -s "$body" ] || die "api: POST without a body file"
    code="$(printf 'url = "%s%s"\nheader = "Authorization: Bearer %s"\nheader = "Accept: application/json"\nheader = "Content-Type: application/json"\n' "$base" "$p" "$key" \
      | curl -q -sS -K - --proto '=https' -X POST --data-binary "@$body" --max-time 60 -o "$PTMP/last.json" -w '%{http_code}' 2> /dev/null)" || die "$svc: request failed (detail withheld)"
  else
    code="$(printf 'url = "%s%s"\nheader = "Authorization: Bearer %s"\nheader = "Accept: application/json"\n' "$base" "$p" "$key" \
      | curl -q -sS -K - --proto '=https' -X GET --max-time 60 -o "$PTMP/last.json" -w '%{http_code}' 2> /dev/null)" || die "$svc: request failed (detail withheld)"
  fi
  [[ "$code" =~ ^[0-9]{3}$ ]] || die "$svc: no HTTP status"
  echo "$code"
}
# ok_or_die <what> <code> <expected-regex>: a vendor refusal prints its short message (error bodies carry no secret) and stops.
ok_or_die() {
  local msg
  [[ "$2" =~ $3 ]] && return 0
  msg="$(jq -r '.message // .error // empty' "$PTMP/last.json" 2> /dev/null | tr -cd '[:print:]' | head -c 200 || true)"
  case "$2" in 401|403) die "$1: the provider refused the key (HTTP $2)" ;; 402) restriction "$1 needs a paid plan or payment (HTTP 402)" ;; esac
  die "$1: provider answered HTTP $2${msg:+ ($msg)}. If the message concerns plan, quota or payment this is a restriction for the owner"
}

# ---- Neon (Proxy until the first run: vendor behaviour is not tested here) ----
# neon_find: prints the project id, or nothing when missing. More than one project of that name stops the job.
neon_find() {
  local code res
  code="$(api neon GET "/projects?search=$NEON_PROJECT&limit=100")"; ok_or_die "neon list projects" "$code" '^200$'
  res="$(jq -r --arg n "$NEON_PROJECT" '[.projects[]? | select(.name == $n)] | if length == 0 then "" elif length == 1 then (.[0].id + "|" + (.[0].region_id // "")) else "MULTIPLE" end' "$PTMP/last.json")"
  [ "$res" != MULTIPLE ] || die "more than one Neon project named $NEON_PROJECT; the owner resolves it (this job deletes nothing)"
  [ -z "$res" ] || [ "${res#*|}" = "$NEON_REGION" ] || die "Neon project $NEON_PROJECT exists in an unexpected region (${res#*|}); not touched"
  echo "${res%%|*}"
}
# neon_create: creates the project and sets NEON_NEW_ID. Called WITHOUT command substitution: the mask commands must reach the runner on
# stdout and never be captured into a value. The response carries credentials, so it is masked and never printed or kept.
neon_create() {
  local code id l
  jq -n --arg n "$NEON_PROJECT" --arg r "$NEON_REGION" '{project: {name: $n, region_id: $r}}' > "$PTMP/body.json"
  code="$(api neon POST /projects "$PTMP/body.json")"; ok_or_die "neon create project" "$code" '^20[01]$'
  while IFS= read -r l; do [ -z "$l" ] || mask_value "$l"; done < <(jq -r '.connection_uris[]?.connection_uri // empty' "$PTMP/last.json" 2> /dev/null || true)
  id="$(jq -r '.project.id // empty' "$PTMP/last.json")"; rm -f "$PTMP/last.json" "$PTMP/body.json"
  [[ "$id" =~ ^[a-z0-9-]+$ ]] || die "neon create project: no project id in the answer"
  NEON_NEW_ID="$id"
}

# ---- Render (Proxy until the first run) ----
# render_owner: the single workspace of the key, pinned for every create (S10). More or fewer than one stops the job.
render_owner() {
  local code n id
  code="$(api render GET "/owners?limit=100")"; ok_or_die "render list owners" "$code" '^200$'
  n="$(jq -r '[.[]?.owner] | length' "$PTMP/last.json")"; [ "$n" = 1 ] || die "the Render key sees $n workspaces, expected exactly 1 (UAT-only account); not guessing"
  id="$(jq -r '.[0].owner.id // empty' "$PTMP/last.json")"; [[ "$id" =~ $OWNER_RE ]] || die "render owner id has an unexpected shape"
  echo "$id"
}
# render_find <name> <owner>: prints "<srv-id>|<plan>|<region>", or nothing when missing. A plan other than the no-cost plan is a restriction.
render_find() {
  local code res
  code="$(api render GET "/services?name=$1&ownerId=$2&limit=20")"; ok_or_die "render list services" "$code" '^200$'
  res="$(jq -r --arg n "$1" --arg o "$2" '[.[]?.service | select(.name == $n and .ownerId == $o)]
    | if length == 0 then "" elif length == 1 then (.[0].id + "|" + (.[0].serviceDetails.plan // "unknown") + "|" + (.[0].serviceDetails.region // "unknown")) else "MULTIPLE" end' "$PTMP/last.json")"
  [ "$res" != MULTIPLE ] || die "more than one Render service named $1; the owner resolves it (this job deletes nothing)"
  if [ -n "$res" ]; then
    [[ "${res%%|*}" =~ $SRV_RE ]] || die "render service id has an unexpected shape"
    [ "$(cut -d'|' -f2 <<< "$res")" = "$RENDER_FREE_PLAN" ] || restriction "existing Render service $1 is not on the no-cost plan"
  fi
  echo "$res"
}
# render_create <name> <image-ref-with-digest> <owner>: web service from an existing image BY DIGEST (never a tag), no-cost plan, Frankfurt,
# no env vars in the body (S14). If Render rejects image@digest the job stops (S9).
render_create() {
  local code id plan
  [[ "$2" =~ ^ghcr\.io/[a-z0-9._-]+/casino-(backend|frontend)@sha256:[0-9a-f]{64}$ ]] || die "render create: image reference is not a digest reference"
  jq -n --arg n "$1" --arg i "$2" --arg o "$3" --arg p "$RENDER_FREE_PLAN" --arg r "$RENDER_REGION" \
    '{type: "web_service", name: $n, ownerId: $o, image: {ownerId: $o, imagePath: $i}, serviceDetails: {runtime: "image", plan: $p, region: $r}}' > "$PTMP/body.json"
  code="$(api render POST /services "$PTMP/body.json")"; ok_or_die "render create service $1" "$code" '^20[01]$'
  id="$(jq -r '.service.id // .id // empty' "$PTMP/last.json")"; plan="$(jq -r '.service.serviceDetails.plan // .serviceDetails.plan // empty' "$PTMP/last.json")"
  rm -f "$PTMP/last.json" "$PTMP/body.json"
  [[ "$id" =~ $SRV_RE ]] || die "render create service $1: no service id in the answer"
  [ "$plan" = "$RENDER_FREE_PLAN" ] || restriction "Render created $1 ($id) on a plan other than the no-cost plan; the owner must review it in the dashboard"
  echo "$id"
}

# secret_names: names only. Presence of the two keys is read from the environment, the hook secrets from HAS_* flags set by the workflow
# as booleans (a value never reaches this step). A repository secret of the same name cannot be told apart from an environment secret here.
secret_names() {
  local n f s
  emit "### Secret names visible to this job (names only, never values)"
  for n in NEON_API_KEY RENDER_API_KEY; do if [ -n "${!n:-}" ]; then s=present; else s=MISSING; fi; emit "- $n: $s"; done
  for n in UAT_RENDER_BACKEND_HOOK UAT_RENDER_FRONTEND_HOOK; do
    f="HAS_$n"; if [ "${!f:-false}" = true ]; then s=present; else s="missing (needed later by uat-deploy)"; fi; emit "- $n: $s"
  done
}
# env_report: environments of the repository and the settings of `uat`, read-only with the job token. Best effort: unreadable is reported, not fatal.
env_report() {
  local f="$PTMP/env.json" l
  emit "### Environments (read with the job token)"
  if gh api "repos/$GITHUB_REPOSITORY/environments?per_page=100" > "$f" 2> /dev/null && jq -e '.environments | type == "array"' "$f" > /dev/null 2>&1; then
    emit "- environments present: $(jq -r '[.environments[].name] | sort | join(", ")' "$f")"
    jq -r '.environments[] | select(.name == "uat") |
      "- uat: required reviewers = \([.protection_rules[]? | select(.type == "required_reviewers") | .reviewers[]?.reviewer.login] | join(","))"
      + "; admin bypass allowed = \(.can_admins_bypass)"
      + "; deployment branch policy = \(if .deployment_branch_policy == null then "none (any branch)" elif .deployment_branch_policy.protected_branches then "protected_branches" else "custom" end)"' "$f" \
      | while IFS= read -r l; do emit "$l"; done
    jq -e '[.environments[] | select(.name == "uat")] | length == 1' "$f" > /dev/null || emit "- uat: NOT FOUND among the environments"
  else
    emit "- environments: not readable with the job token (Unavailable)"
  fi
  emit "- gate proof: this job waited for the owner's approval on environment uat; if no approval prompt appeared, the environment was unprotected, stop and tell the project coordinator"
}

# report_resources <owner|-> : read-only description of the three resources (names, ids, region, plan; never a connection string).
report_resources() {
  local nid owner r n
  emit "### Resources"
  nid="$(neon_find)"; if [ -n "$nid" ]; then emit "- Neon project $NEON_PROJECT: exists ($nid), region $NEON_REGION"; else emit "- Neon project $NEON_PROJECT: missing"; fi
  owner="$(render_owner)"; emit "- Render workspace: $owner (pinned, the only one the key sees)"
  for n in "$SVC_BACKEND" "$SVC_FRONTEND"; do
    r="$(render_find "$n" "$owner")"
    if [ -n "$r" ]; then emit "- Render service $n: exists (${r%%|*}), plan $(cut -d'|' -f2 <<< "$r"), region $(cut -d'|' -f3 <<< "$r")"; else emit "- Render service $n: missing"; fi
  done
}

# provision <plan|apply>: create-if-missing. plan reads and prints what apply would do; it makes no write call (WRITE=false, and api refuses POST).
provision() {
  local mode="$1" nid owner r n ref sid
  emit "### UAT provision ($mode)"
  nid="$(neon_find)"
  if [ -n "$nid" ]; then emit "- Neon project $NEON_PROJECT: exists ($nid), left untouched"
  elif [ "$mode" = apply ]; then neon_create; nid="$NEON_NEW_ID"; emit "- Neon project $NEON_PROJECT: CREATED ($nid), region $NEON_REGION"
  else emit "- Neon project $NEON_PROJECT: would be created, region $NEON_REGION"; fi
  owner="$(render_owner)"; emit "- Render workspace pinned: $owner"
  for n in "$SVC_BACKEND" "$SVC_FRONTEND"; do
    r="$(render_find "$n" "$owner")"
    if [ -n "$r" ]; then emit "- Render service $n: exists (${r%%|*}), plan $(cut -d"|" -f2 <<< "$r"), left untouched"; continue; fi
    if ! has_digests; then emit "- Render service $n: missing; NOT created, because no verified image digests were supplied (re-run with both digests)"; continue; fi
    case "$n" in "$SVC_BACKEND") ref="$(jq -r '.images.backend' "$OUT_DIR/release.json")" ;; *) ref="$(jq -r '.images.frontend' "$OUT_DIR/release.json")" ;; esac
    if [ "$mode" = apply ]; then sid="$(render_create "$n" "$ref" "$owner")"; emit "- Render service $n: CREATED ($sid) from the verified digest, no-cost plan, $RENDER_REGION"
    else emit "- Render service $n: would be created from the verified digest, no-cost plan, $RENDER_REGION"; fi
  done
  emit "- Not done by this job: environment variables and secrets of the services (JWT key pair, pepper, database credentials) and deploy hooks; see ADR-008 s7.4 follow-up"
}

# run_action: the whole keyed step. Env: ACTION NEON_API_KEY RENDER_API_KEY GH_TOKEN GITHUB_REPOSITORY, plus OUT_DIR/release.json when digests were given.
run_action() {
  validate_action; require_keys
  PTMP="$(mktemp -d "${TMPDIR:-/tmp}/uat-provision.XXXXXX")"; trap 'rm -rf "$PTMP"' EXIT
  case "$ACTION" in
    verify) WRITE=false; secret_names; env_report; report_resources ;;
    plan) WRITE=false; secret_names; provision plan ;;
    apply) WRITE=true; secret_names; provision apply ;;
  esac
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
