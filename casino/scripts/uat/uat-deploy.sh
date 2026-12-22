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
# validate_inputs: both digests well formed (sha256 form) and different.
validate_inputs() {
  validate_digest "${BACKEND_DIGEST:-}"; validate_digest "${FRONTEND_DIGEST:-}"
  [ "$BACKEND_DIGEST" != "$FRONTEND_DIGEST" ] || die "backend and frontend digest are identical"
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
# verify_release: everything that must hold before any write. Env: BACKEND_DIGEST FRONTEND_DIGEST OUT_DIR GH_TOKEN REGISTRY_OWNER.
# Writes $OUT_DIR/release.json {release_run_id, git_sha, images}. Binds digest, revision and run (F5), then cross-checks the
# release manifest (an index, not a trust root: compared against, never read from).
verify_release() {
  local brun frun brev frev info mdir rid
  validate_inputs; mkdir -p "$OUT_DIR"
  brun="$(attest_verify backend "$BACKEND_DIGEST")" || exit 1; frun="$(attest_verify frontend "$FRONTEND_DIGEST")" || exit 1
  [ "$brun" = "$frun" ] || die "backend and frontend attestations come from different release runs ($brun, $frun)"
  brev="$(image_revision backend "$BACKEND_DIGEST")" || exit 1; frev="$(image_revision frontend "$FRONTEND_DIGEST")" || exit 1
  [ "$brev" = "$frev" ] || die "backend and frontend revision labels differ"
  info="$(frontend_build_info "$FRONTEND_DIGEST")" || exit 1
  [ "$(jq -r '.releaseRunId // empty' <<< "$info")" = "$brun" ] || die "frontend baked RELEASE_RUN_ID is not the attested run $brun"
  [ "$(jq -r '.gitSha // empty' <<< "$info")" = "$brev" ] || die "frontend baked git sha differs from its revision label"
  mdir="$OUT_DIR/manifest"; rid="$brun"
  gh run download "$rid" --repo "$REPO" --name uat-release-manifest --dir "$mdir" > /dev/null 2>&1 || die "release manifest of run $rid not downloadable"
  jq -e --arg rid "$rid" --arg sha "$brev" --arg bd "$BACKEND_DIGEST" --arg fd "$FRONTEND_DIGEST" '.kind == "uat-release-manifest" and .dry_run == false
    and (.workflow.run_id | tostring) == $rid and .source.git_sha == $sha and .images.backend.digest == $bd and .images.frontend.digest == $fd' \
    "$mdir/manifest.json" > /dev/null || die "release manifest does not match the attested run, revision and digests"
  jq -n --arg rid "$rid" --arg sha "$brev" --arg b "$(image_name backend)@$BACKEND_DIGEST" --arg f "$(image_name frontend)@$FRONTEND_DIGEST" \
    '{release_run_id: ($rid | tonumber), git_sha: $sha, images: {backend: $b, frontend: $f}}' > "$OUT_DIR/release.json"
}
# require_hooks: fail closed, naming the missing environment secret, before any trigger (no half deploy). Never prints a value.
require_hooks() {
  [[ "${UAT_RENDER_BACKEND_HOOK:-}" =~ $HOOK_RE ]] || die "environment secret UAT_RENDER_BACKEND_HOOK is missing or not a Render deploy hook URL (owner creates it on environment uat)"
  [[ "${UAT_RENDER_FRONTEND_HOOK:-}" =~ $HOOK_RE ]] || die "environment secret UAT_RENDER_FRONTEND_HOOK is missing or not a Render deploy hook URL (owner creates it on environment uat)"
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
# record <status>: deploy record JSON on stdout. Env: OUT_DIR DRY_RUN RUN_ID RUN_ATTEMPT WORKFLOW_SHA NOW BACKEND_DEPLOY_ID FRONTEND_DEPLOY_ID.
# smoke and rollback read it: deployed digests, revision, release run, Render deploy ids; rollback_target stays null (set by smoke).
record() {
  jq -n --arg st "$1" --argjson dry "${DRY_RUN:-true}" --arg run "$RUN_ID" --arg att "$RUN_ATTEMPT" --arg wsha "$WORKFLOW_SHA" --arg now "$NOW" \
    --arg bid "${BACKEND_DEPLOY_ID:-}" --arg fid "${FRONTEND_DEPLOY_ID:-}" --slurpfile rel "$OUT_DIR/release.json" '
    { schema_version: "1.0", kind: "uat-deploy-record", status: $st, dry_run: $dry,
      workflow: {path: ".github/workflows/uat-deploy.yml", sha: $wsha, run_id: ($run | tonumber), run_attempt: ($att | tonumber)},
      created_at: $now, release: $rel[0],
      render: {region: "frankfurt", backend_deploy_id: (if $bid == "" then null else $bid end), frontend_deploy_id: (if $fid == "" then null else $fid end)},
      smoke: null, rollback_target: null }'
}
# plan: markdown for the job summary (nothing secret in it).
plan() { jq -r '"- release run: \(.release_run_id)\n- revision: \(.git_sha)\n- backend: \(.images.backend)\n- frontend: \(.images.frontend)\n- order: backend first, then frontend (rollback reverses it)"' "$OUT_DIR/release.json"; }
# deploy: after verify_release. Backend first, then frontend. require_hooks failure sends nothing and writes no record. Once the backend
# request is sent, any failure writes a record: backend-unconfirmed (outcome unknown, both ids null) or, after the frontend fails, partial.
deploy() {
  require_hooks
  BACKEND_DEPLOY_ID="$(render_deploy backend "$UAT_RENDER_BACKEND_HOOK")" || { BACKEND_DEPLOY_ID=""; record backend-unconfirmed > "$OUT_DIR/record.json"; exit 1; }
  export BACKEND_DEPLOY_ID
  FRONTEND_DEPLOY_ID="$(render_deploy frontend "$UAT_RENDER_FRONTEND_HOOK")" || { record partial > "$OUT_DIR/record.json"; exit 1; }
  export FRONTEND_DEPLOY_ID
  record triggered > "$OUT_DIR/record.json"
}

[ "${BASH_SOURCE[0]}" != "$0" ] || "$@"
