# UAT release: recovering a half-tagged release

Applies to `.github/workflows/uat-release.yml` (ai-task-board#240, #321; four-service catalogue #438/#435). The owner performs every step below; agents do not.

The release builds, scans, attests and tags the catalogue images from `casino/scripts/uat/uat-release.sh`: `casino-backend`, `casino-frontend`, `football-engine` (`virtual-sports/football`, `engine/backend/Dockerfile`) and `football-sportsbook` (`virtual-sports/football`, `sportsbook/backend/Dockerfile`). Every Dockerfile must have digest-pinned bases (`check_pins`, two external `FROM` images each), including the football ones (parallel prerequisite #441); the workflow refuses until they are pinned. Verify requires completed push runs on the exact sha for both `casino-ci.yml` (`backend`, `frontend`, `security`, `frontend-image`) and `football-ci.yml` (`football-engine`, `football-sportsbook`, `football-contracts`, `football-security`).

## Why a re-run refuses

The `push` job runs `assert_tag_free` before any build: if `:<sha>` already exists at any digest for ANY of the four catalogue images, the run fails before writing anything. Tags are written last, so a failed `tag-and-manifest` job can leave some images tagged and others not. That state is never repaired automatically. A dry run does not check for an existing `:<sha>` (it does not log in).

## Read the state

1. Open the failed run and its step summary (the manifest is printed only if the last job finished; schema `2.0` with optional `football_engine` / `football_sportsbook` image entries alongside `backend` / `frontend`).
2. In GitHub, Packages, open `casino-backend`, `casino-frontend`, `football-engine` and `football-sportsbook`, Versions. Note which images carry `:<sha>` and the digest each tag resolves to. Compare with the `push` job digests and the attestation ids in the run.
3. Decide whether each tagged digest is the one the failed run built (attested, scanned) or not.

## Fix it (owner only)

1. First remedy: while the `uat-release` window is open, use "Re-run failed jobs" on the same run. `tag_image` is
   idempotent for the same attested digest and the re-run does not repeat `assert_tag_free`, so the missing tag is added.
2. Tagged digest is not the run's, or you are unsure, or the window has closed: GHCR cannot add or remove a single tag
   in the Packages UI; it deletes a whole version, with every tag on it. Deleting the tagged version also removes the image
   the attestation refers to, so a clean re-dispatch rebuilds it. Delete per version:
   `gh api -X DELETE /users/<owner>/packages/container/<name>/versions/<version-id>` (list ids with
   `gh api /users/<owner>/packages/container/<name>/versions`); needs the `delete:packages` scope
   (`gh auth refresh -s delete:packages`). Afterwards remove it: `gh auth refresh --remove-scopes delete:packages`.
3. Last resort, only for the missing tag on the same attested digest: add it by hand with
   `docker buildx imagetools create --prefer-index=false -t <ref>:<sha> <ref>@<digest>`. A manual tag produces no manifest
   artifact; the run's manifest is still missing.

## Re-run

Dispatch `uat-release` again with the same `git_sha` and `dry_run` false (the window and the `uat-release` approval apply
again). Afterwards confirm all four `:<sha>` tags resolve to the manifest digests and verify each by digest:
`gh attestation verify oci://ghcr.io/<owner>/<image>@<digest> --repo gnovoab/online-casino --signer-workflow gnovoab/online-casino/.github/workflows/uat-release.yml`
where `<image>` is one of `casino-backend`, `casino-frontend`, `football-engine`, `football-sportsbook`.

## First publish

If `assert_tag_free` stops with `denied` before the package exists, record the exact GHCR message on ai-task-board#321
and do not retry blind: the real text for a missing tag has not been seen yet. GHCR package visibility for `football-engine`
and `football-sportsbook` (public) is an owner action in the provisioning/teardown runbook (ai-task-board#442).
