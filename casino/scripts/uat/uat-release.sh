#!/usr/bin/env bash
# uat-release helpers (ai-task-board#240 step 2, ADR-008 s6) for .github/workflows/uat-release.yml, tested without Docker
# or network by uat-release.test.sh. Never deploys, holds no Render or Neon credential. Bash 3.2 compatible.
set -euo pipefail
die() { echo "uat-release: $*" >&2; exit 1; }
REQUIRED_CHECKS="backend frontend security frontend-image"
CI_WORKFLOW="casino-ci.yml"
CI_FOOTBALL_WORKFLOW="football-ci.yml"
REQUIRED_CHECKS_FOOTBALL="football-engine football-sportsbook football-contracts football-security"
# Declarative service catalogue (ai-task-board#438/#435): role|GHCR image name|build context|Dockerfile|target|Render hook env.
SERVICE_CATALOGUE='backend|casino-backend|casino/backend|casino/backend/Dockerfile|runtime|UAT_RENDER_BACKEND_HOOK
frontend|casino-frontend|casino/frontend|casino/frontend/Dockerfile||UAT_RENDER_FRONTEND_HOOK
football_engine|football-engine|virtual-sports/football|virtual-sports/football/engine/backend/Dockerfile|runtime|UAT_RENDER_FOOTBALL_ENGINE_HOOK
football_sportsbook|football-sportsbook|virtual-sports/football|virtual-sports/football/sportsbook/backend/Dockerfile|runtime|UAT_RENDER_FOOTBALL_SPORTSBOOK_HOOK'
SERVICES="backend frontend football_engine football_sportsbook"
DEPLOY_ORDER="backend football_engine football_sportsbook frontend"
# svc_field <role> <image|context|dockerfile|target|hook>: one catalogue field; unknown role or field dies.
svc_field() {
  local role="$1" field="$2" r img ctx df tgt hook
  while IFS='|' read -r r img ctx df tgt hook; do
    [ "$r" = "$role" ] || continue
    case "$field" in
      image) printf '%s' "$img" ;; context) printf '%s' "$ctx" ;; dockerfile) printf '%s' "$df" ;;
      target) printf '%s' "$tgt" ;; hook) printf '%s' "$hook" ;; *) die "unknown catalogue field: $field" ;;
    esac
    return 0
  done <<EOF
$SERVICE_CATALOGUE
EOF
  die "unknown service: $role"
}
# env_key <role>: uppercase role for env var names (Bash 3.2 has no ${x^^}).
env_key() { printf '%s' "$1" | tr '[:lower:]' '[:upper:]'; }
# svc_env <role> <suffix>: value of <ROLE>_<SUFFIX> or empty.
svc_env() { local k; k="$(env_key "$1")_$2"; printf '%s' "${!k:-}"; }
# selected_services: active roles in deploy order (4 with the football pair, else the 2-image baseline); dies on a lone football digest.
selected_services() {
  local fe fs; fe="$(svc_env football_engine DIGEST)"; fs="$(svc_env football_sportsbook DIGEST)"
  if [ -n "$fe" ] && [ -n "$fs" ]; then echo "$DEPLOY_ORDER"; elif [ -z "$fe" ] && [ -z "$fs" ]; then echo "backend frontend"; else die "football_engine_digest and football_sportsbook_digest must be given together (both or neither)"; fi
}
# reverse_services: active roles in rollback order (reverse of deploy).
reverse_services() { local s out=""; for s in $(selected_services); do out="$s${out:+ $out}"; done; echo "$out"; }
# check_digest_pair <engine> <sportsbook>: football digests are both or neither, both well formed.
check_digest_pair() {
  local fe="$1" fs="$2"
  if [ -n "$fe" ] || [ -n "$fs" ]; then
    [ -n "$fe" ] && [ -n "$fs" ] || die "football_engine_digest and football_sportsbook_digest must be given together (both or neither)"
    validate_digest "$fe"; validate_digest "$fs"
  fi
}
# validate_sha <value>: exactly 40 lowercase hex.
validate_sha() { [[ "${1:-}" =~ ^[0-9a-f]{40}$ ]] || die "git sha input must be 40 lowercase hex characters"; }

validate_digest() { [[ "${1:-}" =~ ^sha256:[0-9a-f]{64}$ ]] || die "image digest missing or malformed"; }
# valid_date <YYYY-MM-DD>: a real calendar date (rejects 2027-02-30).
valid_date() {
  local y m d max
  [[ "${1:-}" =~ ^([0-9]{4})-([0-9]{2})-([0-9]{2})$ ]] || return 1
  y=$((10#${BASH_REMATCH[1]})); m=$((10#${BASH_REMATCH[2]})); d=$((10#${BASH_REMATCH[3]}))
  case $m in 1|3|5|7|8|10|12) max=31 ;; 4|6|9|11) max=30 ;; 2) max=28; if (( y % 4 == 0 && (y % 100 != 0 || y % 400 == 0) )); then max=29; fi ;; *) return 1 ;; esac
  (( d >= 1 && d <= max ))
}
# window: kill switch and expiry (ADR-008 7.2), fail closed. Env: UAT_ENABLED UAT_EXPIRES_ON TODAY (YYYY-MM-DD, UTC).
window() {
  [ "${UAT_ENABLED:-}" = "true" ] || die "UAT_ENABLED is not 'true' (kill switch or not configured)"
  valid_date "${UAT_EXPIRES_ON:-}" || die "UAT_EXPIRES_ON missing or not a real YYYY-MM-DD date"
  valid_date "${TODAY:-}" || die "TODAY not a real YYYY-MM-DD date"
  [[ ! "$TODAY" > "$UAT_EXPIRES_ON" ]] || die "UAT window expired on $UAT_EXPIRES_ON"
}
# guard: main ref and window, first in every job (a re-run or delayed approval must not outlive the window).
guard() { [ "${GITHUB_REF:-}" = refs/heads/main ] || die "must run from refs/heads/main"; TODAY="$(date -u +%F)" window; }
# resolve: validate the push job digests of all four catalogue services, print step outputs <role>_name, <role>_digest, <role>_ref.
resolve() {
  local n d
  for n in $SERVICES; do
    d="$(svc_env "$n" DIGEST)"
    validate_digest "$d"
    echo "${n}_name=$(image_name "$n")" "${n}_digest=$d" "${n}_ref=$(image_name "$n")@$d" | tr ' ' '\n' >> "$GITHUB_OUTPUT"
  done
}
# check_pins <Dockerfile> <expected external FROM count>: every non-alias FROM must be image@sha256:<64 hex>; fails closed.
check_pins() {
  local n
  n="$(awk '
    toupper($1) == "FROM" {
      i = 2; while ($i ~ /^--/) i++
      img = $i
      if (!(img in st)) {
        n++
        if (img !~ /@sha256:[0-9a-f][0-9a-f]*$/ || length(img) - index(img, "@sha256:") != 71) { print FILENAME ": FROM not digest-pinned: " img > "/dev/stderr"; bad = 1 }
      }
      if (toupper($(i + 1)) == "AS") st[$(i + 2)] = 1
    }
    END { print n + 0; exit bad }' "$1")" || die "$1 has an FROM that is not digest-pinned (separate prerequisite PR, not fixed here)"
  [ "$n" = "$2" ] || die "$1 has $n external FROM lines, expected $2"
}
# select_run <runs.json> <sha> [workflow]: prints the id of the latest completed push run on main for the exact sha.
select_run() {
  local id
  id="$(jq -r --arg s "$2" '[.workflow_runs[]? | select(.head_sha == $s and .event == "push" and .head_branch == "main" and .status == "completed")]
    | sort_by(.run_number) | last | .id // empty' "$1")"
  [[ "$id" =~ ^[0-9]+$ ]] || die "no completed ${3:-$CI_WORKFLOW} push run on main for $2"
  echo "$id"
}
# gates <casino_runs.json> <casino_jobs.json> <sha> <football_runs.json> <football_jobs.json> [backend.log]:
# casino-ci and football-ci each need a completed push run on main for the exact sha with every required check exactly one, success.
# Prints evidence JSON; records, never judges, Gradle cache replay of test/pitest (#314 is OPEN).
gates() {
  local runs="$1" jobs="$2" sha="$3" fruns="$4" fjobs="$5" log="${6:-}" id fid c bad="" tout pout
  id="$(select_run "$runs" "$sha")" || exit 1
  for c in $REQUIRED_CHECKS; do
    [ "$(jq -r --arg c "$c" '[.jobs[]? | select(.name == $c)] | map(.conclusion) | . == ["success"]' "$jobs")" = true ] || bad="$bad $c"
  done
  [ -z "$bad" ] || die "required checks not successful (or not exactly one) for $sha:$bad"
  fid="$(select_run "$fruns" "$sha" "$CI_FOOTBALL_WORKFLOW")" || exit 1
  bad=""
  for c in $REQUIRED_CHECKS_FOOTBALL; do
    [ "$(jq -r --arg c "$c" '[.jobs[]? | select(.name == $c)] | map(.conclusion) | . == ["success"]' "$fjobs")" = true ] || bad="$bad $c"
  done
  [ -z "$bad" ] || die "required $CI_FOOTBALL_WORKFLOW checks not successful (or not exactly one) for $sha:$bad"
  tout="not-recorded"; pout="not-recorded"
  if [ -n "$log" ] && [ -s "$log" ]; then tout="$(gradle_outcome "$log" test)"; pout="$(gradle_outcome "$log" pitest)"; fi
  jq -n --arg id "$id" --arg fid "$fid" --arg t "$tout" --arg p "$pout" --slurpfile runs "$runs" --slurpfile jobs "$jobs" --slurpfile fruns "$fruns" --slurpfile fjobs "$fjobs" --arg req "$REQUIRED_CHECKS" --arg freq "$REQUIRED_CHECKS_FOOTBALL" '
    ($runs[0].workflow_runs[] | select(.id == ($id | tonumber))) as $r
    | ($fruns[0].workflow_runs[] | select(.id == ($fid | tonumber))) as $fr
    | { ci_workflow: "casino-ci.yml", ci_run_id: $r.id, ci_run_attempt: $r.run_attempt, ci_run_conclusion: $r.conclusion,
        checks: [ $jobs[0].jobs[] | select(.name as $n | ($req | split(" ") | index($n))) | {name, job_id: .id, conclusion, completed_at} ],
        football_ci: { workflow: "football-ci.yml", run_id: $fr.id, run_attempt: $fr.run_attempt, run_conclusion: $fr.conclusion,
          checks: [ $fjobs[0].jobs[] | select(.name as $n | ($freq | split(" ") | index($n))) | {name, job_id: .id, conclusion, completed_at} ] },
        backend_gradle: {test: $t, pitest: $p},
        policy_note: "recorded evidence only; Pitest gate policy is an open owner decision (#255, #314)" }'
}
# gradle_outcome <log> <task>: FROM-CACHE | UP-TO-DATE | NO-SOURCE | SKIPPED | FAILED | executed | unrecognised | not-found.
# Last "> Task :<task> [status]" line (timestamp prefix ok); a bare line means it ran. Step 3 must treat only "executed"
# as ran, never "not-recorded" (no log) or "not-found".
gradle_outcome() {
  local line rest
  line="$(tr -d '\r' < "$1" | grep -E "> Task :${2}( |\$)" | tail -n 1 || true)"
  [ -n "$line" ] || { echo not-found; return 0; }
  rest="${line#*> Task :"$2"}"; rest="${rest# }"
  case "$rest" in
    "") echo executed ;;
    FROM-CACHE|UP-TO-DATE|NO-SOURCE|SKIPPED|FAILED) echo "$rest" ;;
    *) echo unrecognised ;;
  esac
}
# image_name <role>: ghcr.io/<lowercase owner>/<catalogue image name> (no tag, no digest). Env: REGISTRY_OWNER.
image_name() { echo "ghcr.io/$(printf '%s' "$REGISTRY_OWNER" | tr '[:upper:]' '[:lower:]')/$(svc_field "$1" image)"; }
# build <role> <context> <dockerfile> <push|local>: passes the catalogued Dockerfile (--file) to buildx; push mode pushes BY DIGEST, no tag (tag_image adds :sha last); local builds, pushes nothing.
# Env: REGISTRY_OWNER SHA RUN_ID OUT_DIR. Writes $OUT_DIR/<role>.digest; push mode checks the digest resolves.
build() {
  local name="$1" ctx="$2" df="$3" mode="$4" ref meta digest target
  validate_sha "$SHA"; [[ "$RUN_ID" =~ ^[0-9]+$ ]] || die "bad RUN_ID"
  ref="$(image_name "$name")"
  target="$(svc_field "$name" target)"
  meta="$OUT_DIR/build-$name.json"
  set -- buildx build --progress=plain --provenance=mode=min --metadata-file "$meta" --file "$df" \
    --label "org.opencontainers.image.revision=$SHA" --label "org.opencontainers.image.source=https://github.com/gnovoab/online-casino"
  [ "$name" != frontend ] || set -- "$@" --build-arg "GIT_SHA=$SHA" --build-arg "RELEASE_RUN_ID=$RUN_ID"
  [ -z "$target" ] || set -- "$@" --target "$target"
  if [ "$mode" = push ]; then set -- "$@" -o "type=image,name=$ref,push-by-digest=true,name-canonical=true,push=true"; else set -- "$@" -o "type=image,name=$ref:$SHA,push=false"; fi
  docker "$@" "$ctx" || die "$name: docker build failed"
  [ "$mode" = push ] || { echo "local-only" > "$OUT_DIR/$name.digest"; return 0; }
  digest="$(jq -r '."containerimage.digest" // empty' "$meta")"
  validate_digest "$digest"
  docker buildx imagetools inspect "$ref@$digest" > /dev/null || die "$name: pushed digest does not resolve"
  echo "$digest" > "$OUT_DIR/$name.digest"
}
# tag_state <ref>: prints the digest the tag resolves to; prints nothing ONLY when the registry says the tag is absent.
# On a failed lookup the ref, its repo path and any 40+ hex run are removed from the error text first (they would otherwise put a
# stray 404 or 503 into the match). Then a DENY list is checked first and any hit dies: denied, unauthorized, forbidden,
# toomanyrequests, executable file, command not found, credential, timeout, dial tcp, EOF, connection (all substrings), and 401 403
# 429 5xx as whole numbers. Only then are specific absent forms accepted (case-insensitive): a line ending in ": not found" (the
# containerd resolver's text for a missing tag), manifest unknown / MANIFEST_UNKNOWN, name unknown / NAME_UNKNOWN, or 404 as a whole
# token (HTTP "404 Not Found"). Text matching both lists (denied ... not found) dies. The real GHCR text is confirmed by the first publish.
# Anything else (empty output, no digest) dies. Call as x="$(tag_state ref)" (a die in the substitution fails the assignment).
tag_state() {
  local ref="$1" ef m d e c t r p
  ef="$(mktemp "${TMPDIR:-/tmp}/uat-lookup.XXXXXX")"
  if m="$(docker buildx imagetools inspect "$ref" --format '{{json .Manifest}}' 2> "$ef")"; then
    rm -f "$ef"
    d="$(jq -r '.digest // empty' <<< "$m" 2> /dev/null || true)"
    [[ "$d" =~ ^sha256:[0-9a-f]{64}$ ]] || die "lookup of $ref returned no digest, refusing to tag blind"
    echo "$d"
  else
    e="$(cat "$ef")"; rm -f "$ef"
    c="$(printf '%s' "$e" | tr '\r\n\t' '   ' | tr -d '[:cntrl:]' | cut -c1-500)"; [ -n "${c//[[:space:]]/}" ] || c=""
    t="${e//"$ref"/}"; r="${ref%:*}"; p="${r#*/}"; t="${t//"$r"/}"; t="${t//"$p"/}"
    t="$(printf '%s\n' "$t" | sed -E 's/[0-9a-fA-F]{40,}//g')"
    if ! grep -qiE 'denied|unauthori[sz]ed|forbidden|toomanyrequests|timeout|dial tcp|EOF|connection|executable file|command not found|credential|(^|[^0-9a-z])(401|403|429|5[0-9][0-9])([^0-9a-z]|$)' <<< "$t" \
      && grep -qiE ': not found[[:space:]]*$|manifest[_ ]unknown|name[_ ]unknown|(^|[^0-9a-z])404([^0-9a-z]|$)' <<< "$t"; then return 0; fi
    die "lookup of $ref failed, refusing to tag blind: ${c:-no output}"
  fi
}
# assert_tag_free: push job, before any build or write: :SHA must not exist at ANY digest for any catalogue image. Env: REGISTRY_OWNER SHA.
assert_tag_free() {
  local n cur; validate_sha "${SHA:-}"
  for n in $SERVICES; do
    cur="$(tag_state "$(image_name "$n"):$SHA")" || exit 1
    [ -z "$cur" ] || die "$n: $(image_name "$n"):$SHA already exists at $cur; a published sha is never released again; re-run failed jobs on the same run, or see casino/docs/uat-release-recovery.md"
  done
}
# tag_image <backend|frontend> <digest>: add the :<sha> tag to an already attested digest (no rebuild); never moves an existing tag.
tag_image() {
  local ref cur; ref="$(image_name "$1")"; validate_sha "$SHA"; validate_digest "$2"
  cur="$(tag_state "$ref:$SHA")" || exit 1
  [ -z "$cur" ] || [ "$cur" = "$2" ] || die "$1: $ref:$SHA already points to $cur, refusing to move it"
  docker buildx imagetools create --prefer-index=false -t "$ref:$SHA" "$ref@$2" || die "$1: tagging failed"
  cur="$(tag_state "$ref:$SHA")" || exit 1
  [ "$cur" = "$2" ] || die "$1: $ref:$SHA resolves to ${cur:-nothing}, not the attested $2"
}
# require_attestations: every active image (selected_services) has a non-empty <ROLE>_ATTESTATION; before the first tag and for the manifest.
require_attestations() {
  local n
  for n in $(selected_services); do
    [ -n "$(svc_env "$n" ATTESTATION)" ] || die "manifest needs attestation ids for $n"
  done
}
# manifest: JSON on stdout. Env: SHA RUN_ID RUN_ATTEMPT DRY_RUN GATES_JSON REGISTRY_OWNER NOW WORKFLOW_SHA
# <ROLE>_DIGEST (empty on dry run) and <ROLE>_ATTESTATION (required for active images unless dry run). Schema 2.0: optional
# football_engine / football_sportsbook entries added when given; existing 2-image manifests (schema 1.0/2.0) stay valid for readers.
manifest() {
  local bd fd fed fsd
  validate_sha "$SHA"; validate_sha "${WORKFLOW_SHA:-}"
  bd="$(svc_env backend DIGEST)"; fd="$(svc_env frontend DIGEST)"
  fed="$(svc_env football_engine DIGEST)"; fsd="$(svc_env football_sportsbook DIGEST)"
  check_digest_pair "$fed" "$fsd"
  if [ "$DRY_RUN" = false ]; then
    validate_digest "${bd:-}"; validate_digest "${fd:-}"
    require_attestations
  fi
  jq -n --arg sha "$SHA" --arg run "$RUN_ID" --arg att "$RUN_ATTEMPT" --argjson dry "$DRY_RUN" --arg now "$NOW" --arg wsha "$WORKFLOW_SHA" \
    --arg bn "$(image_name backend)" --arg fn "$(image_name frontend)" --arg fen "$(image_name football_engine)" --arg fsn "$(image_name football_sportsbook)" \
    --arg bd "$bd" --arg fd "$fd" --arg fed "$fed" --arg fsd "$fsd" \
    --arg ba "$(svc_env backend ATTESTATION)" --arg fa "$(svc_env frontend ATTESTATION)" --arg fea "$(svc_env football_engine ATTESTATION)" --arg fsa "$(svc_env football_sportsbook ATTESTATION)" \
    --argjson gates "$GATES_JSON" '
    def img($r; $d; $a): if $d == "" then null else {ref: ($r + "@" + $d), digest: $d, tag: $sha, attestation_id: (if $a == "" then null else $a end)} end;
    { schema_version: "2.0", kind: "uat-release-manifest", dry_run: $dry,
      source: {repository: "gnovoab/online-casino", git_sha: $sha, ref: "refs/heads/main"},
      workflow: {path: ".github/workflows/uat-release.yml", sha: $wsha, run_id: ($run | tonumber), run_attempt: ($att | tonumber)},
      created_at: $now,
      images: ({backend: img($bn; $bd; $ba), frontend: img($fn; $fd; $fa)}
        + (if $fed != "" then {football_engine: img($fen; $fed; $fea)} else {} end)
        + (if $fsd != "" then {football_sportsbook: img($fsn; $fsd; $fsa)} else {} end)),
      gates: $gates,
      deploy: null, smoke: null, rollback_target: null }'
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
