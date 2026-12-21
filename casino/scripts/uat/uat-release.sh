#!/usr/bin/env bash
# uat-release helpers (ai-task-board#240 step 2, ADR-008 section 6). Used by .github/workflows/uat-release.yml.
# Every function is testable without Docker or network by casino/scripts/uat/uat-release.test.sh.
# This script never deploys and holds no Render or Neon credential. Bash 3.2 compatible.
set -euo pipefail
die() { echo "uat-release: $*" >&2; exit 1; }
REQUIRED_CHECKS="backend frontend security frontend-image"
CI_WORKFLOW="casino-ci.yml"

# validate_sha <value>: exactly 40 lowercase hex.
validate_sha() { [[ "${1:-}" =~ ^[0-9a-f]{40}$ ]] || die "git sha input must be 40 lowercase hex characters"; }

# window: owner kill switch and expiry (ADR-008 7.2). Fails closed when either variable is missing.
# Env: UAT_ENABLED UAT_EXPIRES_ON (YYYY-MM-DD) TODAY (YYYY-MM-DD, UTC).
window() {
  [ "${UAT_ENABLED:-}" = "true" ] || die "UAT_ENABLED is not 'true' (kill switch or not configured)"
  [[ "${UAT_EXPIRES_ON:-}" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || die "UAT_EXPIRES_ON missing or not YYYY-MM-DD"
  [[ "${TODAY:-}" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || die "TODAY not YYYY-MM-DD"
  [[ ! "$TODAY" > "$UAT_EXPIRES_ON" ]] || die "UAT window expired on $UAT_EXPIRES_ON"
}

# check_pins <Dockerfile> <expected external FROM count>: every FROM that is not an earlier stage alias
# must be image@sha256:<64 hex>. Fails closed on any unpinned or variable-built FROM.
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

# gates <runs.json> <jobs.json> <sha> [backend.log]: fails unless each required check concluded success for the exact sha.
# Prints the gate evidence JSON. Records, never judges, whether Gradle replayed test/pitest from cache (#314 is OPEN).
gates() {
  local runs="$1" jobs="$2" sha="$3" log="${4:-}" id c bad="" tout pout
  id="$(select_run "$runs" "$sha")" || exit 1
  for c in $REQUIRED_CHECKS; do
    [ "$(jq -r --arg c "$c" '[.jobs[]? | select(.name == $c and .conclusion == "success")] | length' "$jobs")" = 1 ] || bad="$bad $c"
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

# gradle_outcome <log> <task>: FROM-CACHE | UP-TO-DATE | executed | not-found (Gradle plain console task lines).
gradle_outcome() {
  local line
  line="$(grep -E "Task :${2}( |\$)" "$1" | tail -n 1 || true)"
  case "$line" in
    "") echo not-found ;;
    *FROM-CACHE*) echo FROM-CACHE ;;
    *UP-TO-DATE*) echo UP-TO-DATE ;;
    *) echo executed ;;
  esac
}

# image_name <backend|frontend>: ghcr.io/<lowercase owner>/casino-<name> (no tag, no digest). Env: REGISTRY_OWNER.
image_name() { echo "ghcr.io/$(printf '%s' "$REGISTRY_OWNER" | tr '[:upper:]' '[:lower:]')/casino-$1"; }

# build <backend|frontend> <context> <push|local>: build one image from the checked-out sha, tag by sha.
# Env: REGISTRY_OWNER SHA RUN_ID OUT_DIR. writes $OUT_DIR/<name>.digest; push mode verifies the pushed digest resolves in the registry.
build() {
  local name="$1" ctx="$2" mode="$3" ref meta digest
  validate_sha "$SHA"; [[ "$RUN_ID" =~ ^[0-9]+$ ]] || die "bad RUN_ID"
  ref="$(image_name "$name")"
  meta="$OUT_DIR/build-$name.json"
  set -- buildx build --progress=plain -t "$ref:$SHA" --metadata-file "$meta" \
    --label "org.opencontainers.image.revision=$SHA" --label "org.opencontainers.image.source=https://github.com/gnovoab/online-casino"
  [ "$name" != frontend ] || set -- "$@" --build-arg "GIT_SHA=$SHA" --build-arg "RELEASE_RUN_ID=$RUN_ID"
  [ "$name" != backend ] || set -- "$@" --target runtime
  if [ "$mode" = push ]; then set -- "$@" --push; else set -- "$@" --load; fi
  docker "$@" "$ctx" || die "$name: docker build failed"
  [ "$mode" = push ] || { echo "local-only" > "$OUT_DIR/$name.digest"; return 0; }
  digest="$(jq -r '."containerimage.digest" // empty' "$meta")"
  [[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]] || die "$name: pushed digest missing or malformed"
  docker buildx imagetools inspect "$ref@$digest" > /dev/null || die "$name: pushed digest does not resolve"
  echo "$digest" > "$OUT_DIR/$name.digest"
}

# manifest: JSON on stdout. Env: SHA RUN_ID RUN_ATTEMPT DRY_RUN GATES_JSON REGISTRY_OWNER NOW
# BACKEND_DIGEST FRONTEND_DIGEST (empty on dry run) BACKEND_ATTESTATION FRONTEND_ATTESTATION (ids, may be empty).
manifest() {
  local own; own="$(printf '%s' "$REGISTRY_OWNER" | tr '[:upper:]' '[:lower:]')"
  validate_sha "$SHA"
  if [ "$DRY_RUN" = false ]; then
    [[ "${BACKEND_DIGEST:-}" =~ ^sha256:[0-9a-f]{64}$ && "${FRONTEND_DIGEST:-}" =~ ^sha256:[0-9a-f]{64}$ ]] || die "manifest needs both image digests"
  fi
  jq -n --arg sha "$SHA" --arg run "$RUN_ID" --arg att "$RUN_ATTEMPT" --argjson dry "$DRY_RUN" --arg own "$own" --arg now "$NOW" \
    --arg bd "${BACKEND_DIGEST:-}" --arg fd "${FRONTEND_DIGEST:-}" --arg ba "${BACKEND_ATTESTATION:-}" --arg fa "${FRONTEND_ATTESTATION:-}" \
    --argjson gates "$GATES_JSON" '
    def img($n; $d; $a): if $d == "" then null else {ref: ("ghcr.io/" + $own + "/casino-" + $n + "@" + $d), digest: $d, tag: $sha, attestation_id: (if $a == "" then null else $a end)} end;
    { schema_version: "1.0", kind: "uat-release-manifest", dry_run: $dry,
      source: {repository: "gnovoab/online-casino", git_sha: $sha, ref: "refs/heads/main"},
      workflow: {path: ".github/workflows/uat-release.yml", run_id: ($run | tonumber), run_attempt: ($att | tonumber)},
      created_at: $now,
      images: {backend: img("backend"; $bd; $ba), frontend: img("frontend"; $fd; $fa)},
      gates: $gates,
      deploy: null, smoke: null, rollback_target: null }'
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
