#!/usr/bin/env bash
# uat-deploy helpers (ai-task-board#240 step 3 deploy, ADR-008 s6 binding conditions) for .github/workflows/uat-deploy.yml, tested
# offline by uat-deploy.test.sh. Reuses guard, window, validate_digest, image_name and die from uat-release.sh (one guard, no copy).
# Deploys BY DIGEST ONLY. Holds no key: the Render deploy hooks come from environment secrets of `uat` and are never printed.
# Bash 3.2 compatible.
. "$(dirname "${BASH_SOURCE[0]}")/uat-release.sh"
REPO="gnovoab/online-casino"
SIGNER="gnovoab/online-casino/.github/workflows/uat-release.yml"
SIGNER_URI="https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main"
HOOK_RE='^https://api\.render\.com/deploy/srv-[a-z0-9]+\?key=[A-Za-z0-9_-]+$'
REV_LABEL="org.opencontainers.image.revision"
# validate_inputs: required digests well formed; optional football pair both or neither, well formed; all digests distinct.
validate_inputs() {
  local seen="" d
  validate_digest "${BACKEND_DIGEST:-}"; validate_digest "${FRONTEND_DIGEST:-}"
  check_digest_pair "$(svc_env football_engine DIGEST)" "$(svc_env football_sportsbook DIGEST)"
  for d in "${BACKEND_DIGEST:-}" "${FRONTEND_DIGEST:-}" "$(svc_env football_engine DIGEST)" "$(svc_env football_sportsbook DIGEST)"; do
    [ -n "$d" ] || continue
    case " $seen " in *" $d "*) die "image digests must differ (identical digests given)" ;; esac
    seen="$seen $d"
  done
}
# service_ref <role>: ghcr.io/<owner>/<image>@<digest> for an active <ROLE>_DIGEST (empty when absent).
service_ref() {
  local d
  d="$(svc_env "$1" DIGEST)"
  if [ -n "$d" ]; then printf '%s@%s' "$(image_name "$1")" "$d"; fi
}
# attest_verify <backend|frontend> <digest>: F4. Prints the release run id taken from the verified attestation certificate
# (runInvocationURI, exactly one id) of a certificate whose buildSignerURI is exactly SIGNER_URI; never from the manifest.
attest_verify() {
  local ref id; ref="$(image_name "$1")@$2"
  gh attestation verify "oci://$ref" --repo "$REPO" --signer-workflow "$SIGNER" --source-ref refs/heads/main --deny-self-hosted-runners \
    --format json > "$OUT_DIR/att-$1.json" 2> "$OUT_DIR/att-$1.err" || { head -c 300 "$OUT_DIR/att-$1.err" >&2; die "$1: attestation verification failed for $ref"; }
  id="$(jq -r --arg su "$SIGNER_URI" '[.[]?.verificationResult.signature.certificate | select(.buildSignerURI == $su) | .runInvocationURI // empty
    | select(test("^https://github\\.com/gnovoab/online-casino/actions/runs/[0-9]+/attempts/[0-9]+$")) | split("/")[7]] | unique
    | if length == 1 then .[0] else empty end' "$OUT_DIR/att-$1.json")"
  [[ "$id" =~ ^[0-9]+$ ]] || die "$1: attestation names no single release run id"
  echo "$id"
}
# image_revision <backend|frontend> <digest>: F5. org.opencontainers.image.revision from the image CONFIG under the attested
# digest (buildx resolves the platform manifest's config out of the index; a multi-entry result is keyed by platform).
image_revision() {
  local rev
  rev="$(docker buildx imagetools inspect "$(image_name "$1")@$2" --format '{{json .Image}}' \
    | jq -r --arg l "$REV_LABEL" 'if has("config") then . else (.["linux/amd64"] // {}) end | .config.Labels[$l] // empty')" || die "$1: cannot read the image config"
  [[ "$rev" =~ ^[0-9a-f]{40}$ ]] || die "$1: image config has no valid $REV_LABEL"
  echo "$rev"
}
# frontend_build_info <digest>: the baked build-info.json (gitSha, releaseRunId). docker create + docker cp only: no image code runs,
# no network. The container is always removed (EXIT trap of the subshell, also on die).
frontend_build_info() {
  (
    cid="$(docker create "$(image_name frontend)@$1")" || die "frontend: cannot create a container from the image"
    trap 'docker rm -f "$cid" > /dev/null 2>&1 || true' EXIT
    docker cp "$cid:/usr/share/nginx/html/build-info.json" - | tar -xOf - || die "frontend: cannot read build-info.json from the image"
  )
}
# verify_release: everything that must hold before any write. Env: <ROLE>_DIGEST OUT_DIR GH_TOKEN REGISTRY_OWNER.
# Writes $OUT_DIR/release.json {release_run_id, git_sha, images}. Binds digest, revision and run (F5) for every active
# image (2-image baseline, or 4 with the football pair), then cross-checks the release manifest (an index, not a trust
# root: compared against, never read from). Accepts schema 1.0 or 2.0 manifests, so existing 2-image artifacts verify.
verify_release() {
  local rid="" s run rev r brev="" info mdir
  validate_inputs; mkdir -p "$OUT_DIR"
  for s in $(selected_services); do
    run="$(attest_verify "$s" "$(svc_env "$s" DIGEST)")" || exit 1
    if [ -z "$rid" ]; then rid="$run"; elif [ "$run" != "$rid" ]; then die "attestations come from different release runs ($rid, $run)"; fi
  done
  for s in $(selected_services); do
    r="$(image_revision "$s" "$(svc_env "$s" DIGEST)")" || exit 1
    if [ -z "$brev" ]; then brev="$r"; elif [ "$r" != "$brev" ]; then die "revision labels differ ($s: $r, expected $brev)"; fi
  done
  info="$(frontend_build_info "$FRONTEND_DIGEST")" || exit 1
  [ "$(jq -r '.releaseRunId // empty' <<< "$info")" = "$rid" ] || die "frontend baked RELEASE_RUN_ID is not the attested run $rid"
  [ "$(jq -r '.gitSha // empty' <<< "$info")" = "$brev" ] || die "frontend baked git sha differs from its revision label"
  mdir="$OUT_DIR/manifest"
  gh run download "$rid" --repo "$REPO" --name uat-release-manifest --dir "$mdir" > /dev/null 2>&1 || die "release manifest of run $rid not downloadable"
  jq -e --arg rid "$rid" --arg sha "$brev" '.kind == "uat-release-manifest" and .dry_run == false
    and (.schema_version == "1.0" or .schema_version == "2.0")
    and (.workflow.run_id | tostring) == $rid and .source.git_sha == $sha' \
    "$mdir/manifest.json" > /dev/null || die "release manifest does not match the attested run, revision and digests"
  for s in $(selected_services); do
    jq -e --arg n "$s" --arg d "$(svc_env "$s" DIGEST)" '.images[$n].digest == $d' "$mdir/manifest.json" > /dev/null \
      || die "release manifest does not match the attested run, revision and digests ($s)"
  done
  jq -n --arg rid "$rid" --arg sha "$brev" --arg b "$(service_ref backend)" --arg f "$(service_ref frontend)" \
    --arg fe "$(service_ref football_engine)" --arg fs "$(service_ref football_sportsbook)" '
    {release_run_id: ($rid | tonumber), git_sha: $sha,
     images: ({backend: $b, frontend: $f}
       + (if $fe == "" then {} else {football_engine: $fe} end)
       + (if $fs == "" then {} else {football_sportsbook: $fs} end))}' > "$OUT_DIR/release.json"
}
# service_hook <role>: value of the Render hook environment secret named by the catalogue; never printed.
service_hook() { local v; v="$(svc_field "$1" hook)"; printf '%s' "${!v:-}"; }
# set_deploy_id <role> <id>: set and export <ROLE>_DEPLOY_ID for record()/rb_record().
set_deploy_id() { local k; k="$(env_key "$1")_DEPLOY_ID"; printf -v "$k" '%s' "$2"; export "$k"; }
# require_hooks: fail closed for each active image, naming the missing environment secret, before any trigger. Never prints a value.
require_hooks() {
  local s v
  for s in $(selected_services); do
    v="$(svc_field "$s" hook)"
    [[ "${!v:-}" =~ $HOOK_RE ]] || die "environment secret $v is missing or not a Render deploy hook URL (owner creates it on environment uat)"
  done
}
# render_deploy <backend|frontend> <hook>: deploy exactly image@digest (imgURL) through the per-service hook; prints the deploy id.
# The URL goes to curl on stdin (not argv), curl stderr and the response body are never shown.
render_deploy() {
  local ref url code id; ref="$(jq -r --arg n "$1" '.images[$n]' "$OUT_DIR/release.json")"
  url="$2&imgURL=$(jq -rn --arg v "$ref" '$v | @uri')"
  code="$(printf 'url = "%s"\n' "$url" | curl -q -sS -K - -X POST --max-time 60 -o "$OUT_DIR/render-$1.json" -w '%{http_code}' 2> /dev/null)" || die "$1: Render request failed (detail withheld)"
  [[ "$code" =~ ^20[012]$ ]] || die "$1: Render answered HTTP $code"
  id="$(jq -r '.deploy.id // .id // empty' "$OUT_DIR/render-$1.json" 2> /dev/null || true)"
  [[ "$id" =~ ^dep-[a-z0-9]+$ ]] && echo "$id" || echo "not-recorded"
}
# record <status>: deploy record JSON on stdout. Env: OUT_DIR DRY_RUN RUN_ID RUN_ATTEMPT WORKFLOW_SHA NOW <ROLE>_DEPLOY_ID.
# smoke and rollback read it: deployed digests, revision, release run, Render deploy ids (None when absent); rollback_target stays null (set by smoke).
record() {
  jq -n --arg st "$1" --argjson dry "${DRY_RUN:-true}" --arg run "$RUN_ID" --arg att "$RUN_ATTEMPT" --arg wsha "$WORKFLOW_SHA" --arg now "$NOW" \
    --arg bid "${BACKEND_DEPLOY_ID:-}" --arg fid "${FRONTEND_DEPLOY_ID:-}" \
    --arg feid "${FOOTBALL_ENGINE_DEPLOY_ID:-}" --arg fsid "${FOOTBALL_SPORTSBOOK_DEPLOY_ID:-}" --slurpfile rel "$OUT_DIR/release.json" '
    def id($v): if $v == "" then null else $v end;
    { schema_version: "1.0", kind: "uat-deploy-record", status: $st, dry_run: $dry,
      workflow: {path: ".github/workflows/uat-deploy.yml", sha: $wsha, run_id: ($run | tonumber), run_attempt: ($att | tonumber)},
      created_at: $now, release: $rel[0],
      render: {region: "frankfurt", backend_deploy_id: id($bid), frontend_deploy_id: id($fid),
        football_engine_deploy_id: id($feid), football_sportsbook_deploy_id: id($fsid)},
      smoke: null, rollback_target: null }'
}
# plan: markdown for the job summary (nothing secret in it).
plan() {
  jq -r '"- release run: \(.release_run_id)\n- revision: \(.git_sha)\n- backend: \(.images.backend)\n"
    + (if .images.football_engine then "- football engine: \(.images.football_engine)\n- football sportsbook: \(.images.football_sportsbook)\n" else "" end)
    + "- frontend: \(.images.frontend)\n- order: backend first"
    + (if .images.football_engine then ", then football engine, football sportsbook, frontend (rollback reverses it)" else ", then frontend (rollback reverses it)" end)' "$OUT_DIR/release.json"
}
# deploy: after verify_release. Deploy order backend, [football engine, football sportsbook], frontend. require_hooks failure sends
# nothing and writes no record. Once the backend request is sent, any failure writes a record: backend-unconfirmed (outcome unknown,
# all ids null) or partial (an earlier service was accepted; failed and untriggered ids null).
deploy() {
  local s id n=0
  require_hooks
  for s in $SERVICES; do set_deploy_id "$s" ""; done
  for s in $(selected_services); do
    if id="$(render_deploy "$s" "$(service_hook "$s")")"; then
      set_deploy_id "$s" "$id"; n=$((n + 1))
    else
      set_deploy_id "$s" ""
      if [ "$n" = 0 ]; then record backend-unconfirmed > "$OUT_DIR/record.json"; else record partial > "$OUT_DIR/record.json"; fi
      exit 1
    fi
  done
  record triggered > "$OUT_DIR/record.json"
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
