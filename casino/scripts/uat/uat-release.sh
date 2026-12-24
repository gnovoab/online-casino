#!/usr/bin/env bash
# uat-release helpers (ai-task-board#240 step 2, ADR-008 s6) for .github/workflows/uat-release.yml, tested without Docker
# or network by uat-release.test.sh. Never deploys, holds no Render or Neon credential. Bash 3.2 compatible.
set -euo pipefail
die() { echo "uat-release: $*" >&2; exit 1; }
REQUIRED_CHECKS="backend frontend security frontend-image"
CI_WORKFLOW="casino-ci.yml"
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
# resolve: validate the push job digests (BACKEND_DIGEST FRONTEND_DIGEST), print step outputs <n>_name, <n>_digest, <n>_ref.
resolve() {
  local p
  validate_digest "${BACKEND_DIGEST:-}"; validate_digest "${FRONTEND_DIGEST:-}"
  for p in backend:"$BACKEND_DIGEST" frontend:"$FRONTEND_DIGEST"; do
    echo "${p%%:*}_name=$(image_name "${p%%:*}")" "${p%%:*}_digest=${p#*:}" "${p%%:*}_ref=$(image_name "${p%%:*}")@${p#*:}" | tr ' ' '\n' >> "$GITHUB_OUTPUT"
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
# select_run <runs.json> <sha>: prints the id of the latest completed push run on main for the exact sha.
select_run() {
  local id
  id="$(jq -r --arg s "$2" '[.workflow_runs[]? | select(.head_sha == $s and .event == "push" and .head_branch == "main" and .status == "completed")]
    | sort_by(.run_number) | last | .id // empty' "$1")"
  [[ "$id" =~ ^[0-9]+$ ]] || die "no completed $CI_WORKFLOW push run on main for $2"
  echo "$id"
}
# gates <runs.json> <jobs.json> <sha> [backend.log]: each required check must be exactly one job, success, for the exact sha.
# Prints evidence JSON; records, never judges, Gradle cache replay of test/pitest (#314 is OPEN).
gates() {
  local runs="$1" jobs="$2" sha="$3" log="${4:-}" id c bad="" tout pout
  id="$(select_run "$runs" "$sha")" || exit 1
  for c in $REQUIRED_CHECKS; do
    [ "$(jq -r --arg c "$c" '[.jobs[]? | select(.name == $c)] | map(.conclusion) | . == ["success"]' "$jobs")" = true ] || bad="$bad $c"
  done
  [ -z "$bad" ] || die "required checks not successful (or not exactly one) for $sha:$bad"
  tout="not-recorded"; pout="not-recorded"
  if [ -n "$log" ] && [ -s "$log" ]; then tout="$(gradle_outcome "$log" test)"; pout="$(gradle_outcome "$log" pitest)"; fi
  jq -n --arg id "$id" --arg t "$tout" --arg p "$pout" --slurpfile runs "$runs" --slurpfile jobs "$jobs" --arg req "$REQUIRED_CHECKS" '
    ($runs[0].workflow_runs[] | select(.id == ($id | tonumber))) as $r
    | { ci_workflow: "casino-ci.yml", ci_run_id: $r.id, ci_run_attempt: $r.run_attempt, ci_run_conclusion: $r.conclusion,
        checks: [ $jobs[0].jobs[] | select(.name as $n | ($req | split(" ") | index($n))) | {name, job_id: .id, conclusion, completed_at} ],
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
# image_name <backend|frontend>: ghcr.io/<lowercase owner>/casino-<name> (no tag, no digest). Env: REGISTRY_OWNER.
image_name() { echo "ghcr.io/$(printf '%s' "$REGISTRY_OWNER" | tr '[:upper:]' '[:lower:]')/casino-$1"; }
# build <backend|frontend> <context> <push|local>: push mode pushes BY DIGEST, no tag (tag_image adds :sha last); local builds, pushes nothing.
# Env: REGISTRY_OWNER SHA RUN_ID OUT_DIR. Writes $OUT_DIR/<name>.digest; push mode checks the digest resolves.
build() {
  local name="$1" ctx="$2" mode="$3" ref meta digest
  validate_sha "$SHA"; [[ "$RUN_ID" =~ ^[0-9]+$ ]] || die "bad RUN_ID"
  ref="$(image_name "$name")"
  meta="$OUT_DIR/build-$name.json"
  set -- buildx build --progress=plain --provenance=mode=min --metadata-file "$meta" \
    --label "org.opencontainers.image.revision=$SHA" --label "org.opencontainers.image.source=https://github.com/gnovoab/online-casino"
  [ "$name" != frontend ] || set -- "$@" --build-arg "GIT_SHA=$SHA" --build-arg "RELEASE_RUN_ID=$RUN_ID"
  [ "$name" != backend ] || set -- "$@" --target runtime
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
# assert_tag_free: push job, before any build or write: :SHA must not exist at ANY digest for either image. Env: REGISTRY_OWNER SHA.
assert_tag_free() {
  local n cur; validate_sha "${SHA:-}"
  for n in backend frontend; do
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
# require_attestations: both ids (BACKEND_ATTESTATION FRONTEND_ATTESTATION) non-empty; called before the first tag and for the manifest.
require_attestations() { [ -n "${BACKEND_ATTESTATION:-}" ] && [ -n "${FRONTEND_ATTESTATION:-}" ] || die "manifest needs both attestation ids"; }
# manifest: JSON on stdout. Env: SHA RUN_ID RUN_ATTEMPT DRY_RUN GATES_JSON REGISTRY_OWNER NOW
# WORKFLOW_SHA BACKEND_DIGEST FRONTEND_DIGEST (empty on dry run) BACKEND_ATTESTATION FRONTEND_ATTESTATION (both required unless dry run).
manifest() {
  local own; own="$(printf '%s' "$REGISTRY_OWNER" | tr '[:upper:]' '[:lower:]')"
  validate_sha "$SHA"; validate_sha "${WORKFLOW_SHA:-}"
  if [ "$DRY_RUN" = false ]; then
    validate_digest "${BACKEND_DIGEST:-}"; validate_digest "${FRONTEND_DIGEST:-}"
    require_attestations
  fi
  jq -n --arg sha "$SHA" --arg run "$RUN_ID" --arg att "$RUN_ATTEMPT" --argjson dry "$DRY_RUN" --arg own "$own" --arg now "$NOW" --arg wsha "$WORKFLOW_SHA" \
    --arg bd "${BACKEND_DIGEST:-}" --arg fd "${FRONTEND_DIGEST:-}" --arg ba "${BACKEND_ATTESTATION:-}" --arg fa "${FRONTEND_ATTESTATION:-}" \
    --argjson gates "$GATES_JSON" '
    def img($n; $d; $a): if $d == "" then null else {ref: ("ghcr.io/" + $own + "/casino-" + $n + "@" + $d), digest: $d, tag: $sha, attestation_id: (if $a == "" then null else $a end)} end;
    { schema_version: "1.0", kind: "uat-release-manifest", dry_run: $dry,
      source: {repository: "gnovoab/online-casino", git_sha: $sha, ref: "refs/heads/main"},
      workflow: {path: ".github/workflows/uat-release.yml", sha: $wsha, run_id: ($run | tonumber), run_attempt: ($att | tonumber)},
      created_at: $now,
      images: {backend: img("backend"; $bd; $ba), frontend: img("frontend"; $fd; $fa)},
      gates: $gates,
      deploy: null, smoke: null, rollback_target: null }'
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
