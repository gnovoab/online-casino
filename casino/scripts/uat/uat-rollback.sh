#!/usr/bin/env bash
# uat-rollback helpers (ai-task-board#240 step 3 rollback, ADR-008 s6 and 7.3) for .github/workflows/uat-rollback.yml, tested offline by
# uat-rollback.test.sh. STACKED on uat-deploy.sh (PR #121): reuses guard, validate_inputs, verify_release, require_hooks and render_deploy,
# copies none. Rolls back BY DIGEST ONLY. Holds no key: the Render hooks come from environment secrets of `uat` and are never printed.
# Never touches the database (Flyway is forward-only, ADR-008 s6 rollback limit). Bash 3.2 compatible.
. "$(dirname "${BASH_SOURCE[0]}")/uat-deploy.sh"
# select_target: the rollback target is EITHER explicit digests OR the images of an earlier uat-deploy-record artifact (FROM_RUN), never both.
# The record is an index, not a trust root: it only supplies the two digests, which verify_release then proves from the attestations.
# Env: BACKEND_DIGEST FRONTEND_DIGEST FROM_RUN OUT_DIR GH_TOKEN. Exports BACKEND_DIGEST and FRONTEND_DIGEST for verify_release.
select_target() {
  local d rec
  if [ -n "${FROM_RUN:-}" ]; then
    [ -z "${BACKEND_DIGEST:-}${FRONTEND_DIGEST:-}" ] || die "give either from_deploy_run_id or both digests, not both"
    [[ "$FROM_RUN" =~ ^[0-9]+$ ]] || die "from_deploy_run_id must be a run number"
    d="$OUT_DIR/target"; rec="$d/record.json"; mkdir -p "$d"
    gh run download "$FROM_RUN" --repo "$REPO" --name uat-deploy-record --dir "$d" > /dev/null 2>&1 || die "uat-deploy-record of run $FROM_RUN not downloadable (kept 90 days)"
    jq -e --arg r "$FROM_RUN" --arg b "$(image_name backend)@" --arg f "$(image_name frontend)@" '.kind == "uat-deploy-record" and .dry_run == false and .status == "triggered"
      and (.workflow.run_id | tostring) == $r and (.release.images.backend | startswith($b)) and (.release.images.frontend | startswith($f))' "$rec" > /dev/null \
      || die "run $FROM_RUN has no complete (status triggered, not a dry run) uat-deploy-record for these images"
    BACKEND_DIGEST="$(jq -r '.release.images.backend | split("@")[1]' "$rec")"; FRONTEND_DIGEST="$(jq -r '.release.images.frontend | split("@")[1]' "$rec")"
    export BACKEND_DIGEST FRONTEND_DIGEST
  fi
  validate_inputs
}
# rb_record <status>: rollback record JSON on stdout. Env: OUT_DIR DRY_RUN RUN_ID RUN_ATTEMPT WORKFLOW_SHA NOW FROM_RUN BACKEND_DEPLOY_ID FRONTEND_DEPLOY_ID.
rb_record() {
  jq -n --arg st "$1" --argjson dry "${DRY_RUN:-true}" --arg run "$RUN_ID" --arg att "$RUN_ATTEMPT" --arg wsha "$WORKFLOW_SHA" --arg now "$NOW" --arg from "${FROM_RUN:-}" \
    --arg bid "${BACKEND_DEPLOY_ID:-}" --arg fid "${FRONTEND_DEPLOY_ID:-}" --slurpfile rel "$OUT_DIR/release.json" '
    { schema_version: "1.0", kind: "uat-rollback-record", status: $st, dry_run: $dry,
      workflow: {path: ".github/workflows/uat-rollback.yml", sha: $wsha, run_id: ($run | tonumber), run_attempt: ($att | tonumber)},
      created_at: $now, target: $rel[0], target_from_deploy_run: (if $from == "" then null else ($from | tonumber) end),
      render: {region: "frankfurt", backend_deploy_id: (if $bid == "" then null else $bid end), frontend_deploy_id: (if $fid == "" then null else $fid end)} }'
}
# rb_plan: markdown for the job summary (nothing secret in it).
rb_plan() { jq -r '"- target release run: \(.release_run_id)\n- target revision: \(.git_sha)\n- frontend: \(.images.frontend)\n- backend: \(.images.backend)\n- order: frontend first, then backend (reverse of deploy)\n- database: not rolled back (Flyway is forward-only); if this backend cannot run on the current schema, stop and ask the owner"' "$OUT_DIR/release.json"; }
# rollback: after select_target and verify_release. Frontend first, then backend (reverse of deploy, ADR-008 s6): the pair passes through
# N backend + N-1 frontend, the same intermediate state a deploy passes through. require_hooks failure sends nothing and writes no record.
# Once the frontend request is sent, any failure writes a record: frontend-unconfirmed (outcome unknown, both ids null) or, after the backend fails, partial.
rollback() {
  require_hooks
  FRONTEND_DEPLOY_ID="$(render_deploy frontend "$UAT_RENDER_FRONTEND_HOOK")" || { FRONTEND_DEPLOY_ID=""; rb_record frontend-unconfirmed > "$OUT_DIR/record.json"; exit 1; }
  export FRONTEND_DEPLOY_ID
  BACKEND_DEPLOY_ID="$(render_deploy backend "$UAT_RENDER_BACKEND_HOOK")" || { rb_record partial > "$OUT_DIR/record.json"; exit 1; }
  export BACKEND_DEPLOY_ID
  rb_record triggered > "$OUT_DIR/record.json"
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
