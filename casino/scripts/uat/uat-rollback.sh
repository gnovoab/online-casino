#!/usr/bin/env bash
# uat-rollback helpers (ai-task-board#240 step 3 rollback, ADR-008 s6 and 7.3) for .github/workflows/uat-rollback.yml, tested offline by
# uat-rollback.test.sh. Reuses uat-deploy.sh (merged, PR #121): guard, validate_inputs, verify_release, require_hooks and render_deploy,
# copies none. Rolls back BY DIGEST ONLY. Holds no key: the Render hooks come from environment secrets of `uat` and are never printed.
# Never touches the database (Flyway is forward-only, ADR-008 s6 rollback limit). Bash 3.2 compatible.
. "$(dirname "${BASH_SOURCE[0]}")/uat-deploy.sh"
# select_target: the rollback target is EITHER explicit digests (base pair, optionally the football pair) OR the images of an
# earlier uat-deploy-record artifact (FROM_RUN), never both. A 2-image record describes only a 2-image target; rolling back a
# 4-image deployment from such a record fails closed: give all four digests explicitly (no silent mixed-version rollback).
# The record is an index, not a trust root: it only supplies the digests, which verify_release then proves from the attestations.
# Env: BACKEND_DIGEST FRONTEND_DIGEST FOOTBALL_ENGINE_DIGEST FOOTBALL_SPORTSBOOK_DIGEST FROM_RUN OUT_DIR GH_TOKEN. Exports the digests.
select_target() {
  local d rec own fe fs
  if [ -n "${FROM_RUN:-}" ]; then
    [ -z "${BACKEND_DIGEST:-}${FRONTEND_DIGEST:-}$(svc_env football_engine DIGEST)$(svc_env football_sportsbook DIGEST)" ] \
      || die "give either from_deploy_run_id or explicit digests, not both (a 2-image record cannot supply a 4-image target: give all four digests explicitly)"
    [[ "$FROM_RUN" =~ ^[0-9]+$ ]] || die "from_deploy_run_id must be a run number"
    d="$OUT_DIR/target"; rec="$d/record.json"; rm -rf "$d"; mkdir -p "$d"
    gh run download "$FROM_RUN" --repo "$REPO" --name uat-deploy-record --dir "$d" > /dev/null 2>&1 || die "uat-deploy-record of run $FROM_RUN not downloadable (kept 90 days)"
    own="$(printf '%s' "$REGISTRY_OWNER" | tr '[:upper:]' '[:lower:]')"
    jq -e --arg r "$FROM_RUN" --arg own "$own" '
      def pre($v; $p): if ($v | type) == "string" then ($v | startswith($p)) else false end;
      .kind == "uat-deploy-record" and .dry_run == false and .status == "triggered"
      and (.workflow.run_id | tostring) == $r
      and pre(.release.images.backend; ("ghcr.io/" + $own + "/casino-backend@"))
      and pre(.release.images.frontend; ("ghcr.io/" + $own + "/casino-frontend@"))
      and (((.release.images.football_engine // null) == null and (.release.images.football_sportsbook // null) == null)
        or (pre(.release.images.football_engine; ("ghcr.io/" + $own + "/football-engine@"))
          and pre(.release.images.football_sportsbook; ("ghcr.io/" + $own + "/football-sportsbook@"))))' "$rec" > /dev/null \
      || die "run $FROM_RUN has no complete (status triggered, not a dry run) uat-deploy-record for these images"
    BACKEND_DIGEST="$(jq -r '.release.images.backend | split("@")[1]' "$rec")"; FRONTEND_DIGEST="$(jq -r '.release.images.frontend | split("@")[1]' "$rec")"
    fe="$(jq -r 'if (.release.images.football_engine // "") == "" then "" else (.release.images.football_engine | split("@")[1]) end' "$rec")"
    fs="$(jq -r 'if (.release.images.football_sportsbook // "") == "" then "" else (.release.images.football_sportsbook | split("@")[1]) end' "$rec")"
    FOOTBALL_ENGINE_DIGEST="$fe"; FOOTBALL_SPORTSBOOK_DIGEST="$fs"
    export BACKEND_DIGEST FRONTEND_DIGEST FOOTBALL_ENGINE_DIGEST FOOTBALL_SPORTSBOOK_DIGEST
  fi
  validate_inputs
}
# rb_record <status>: rollback record JSON on stdout. Env: OUT_DIR DRY_RUN RUN_ID RUN_ATTEMPT WORKFLOW_SHA NOW FROM_RUN <ROLE>_DEPLOY_ID.
rb_record() {
  jq -n --arg st "$1" --argjson dry "${DRY_RUN:-true}" --arg run "$RUN_ID" --arg att "$RUN_ATTEMPT" --arg wsha "$WORKFLOW_SHA" --arg now "$NOW" --arg from "${FROM_RUN:-}" \
    --arg bid "${BACKEND_DEPLOY_ID:-}" --arg fid "${FRONTEND_DEPLOY_ID:-}" \
    --arg feid "${FOOTBALL_ENGINE_DEPLOY_ID:-}" --arg fsid "${FOOTBALL_SPORTSBOOK_DEPLOY_ID:-}" --slurpfile rel "$OUT_DIR/release.json" '
    def id($v): if $v == "" then null else $v end;
    { schema_version: "1.0", kind: "uat-rollback-record", status: $st, dry_run: $dry,
      workflow: {path: ".github/workflows/uat-rollback.yml", sha: $wsha, run_id: ($run | tonumber), run_attempt: ($att | tonumber)},
      created_at: $now, target: $rel[0], target_from_deploy_run: (if $from == "" then null else ($from | tonumber) end),
      render: {region: "frankfurt", backend_deploy_id: id($bid), frontend_deploy_id: id($fid),
        football_engine_deploy_id: id($feid), football_sportsbook_deploy_id: id($fsid)} }'
}
# rb_plan: markdown for the job summary (nothing secret in it).
rb_plan() {
  jq -r '"- target release run: \(.release_run_id)\n- target revision: \(.git_sha)\n- frontend: \(.images.frontend)\n"
    + (if .images.football_sportsbook then "- football sportsbook: \(.images.football_sportsbook)\n- football engine: \(.images.football_engine)\n" else "" end)
    + "- backend: \(.images.backend)\n- order: frontend first"
    + (if .images.football_sportsbook then ", then football sportsbook, football engine, then backend (reverse of deploy)" else ", then backend (reverse of deploy)" end)
    + "\n- database: not rolled back (Flyway is forward-only); if this backend cannot run on the current schema, stop and ask the owner"' "$OUT_DIR/release.json"
}
# rollback: after select_target and verify_release. Reverse of deploy: frontend, [football sportsbook, football engine], backend.
# require_hooks failure sends nothing and writes no record. Once the frontend request is sent, any failure writes a record:
# frontend-unconfirmed (outcome unknown, all ids null) or partial (earlier services accepted; failed/untriggered ids null).
rollback() {
  local s id n=0
  require_hooks
  for s in $SERVICES; do set_deploy_id "$s" ""; done
  for s in $(reverse_services); do
    if id="$(render_deploy "$s" "$(service_hook "$s")")"; then
      set_deploy_id "$s" "$id"; n=$((n + 1))
    else
      set_deploy_id "$s" ""
      if [ "$n" = 0 ]; then rb_record frontend-unconfirmed > "$OUT_DIR/record.json"; else rb_record partial > "$OUT_DIR/record.json"; fi
      exit 1
    fi
  done
  rb_record triggered > "$OUT_DIR/record.json"
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
