# UAT release: recovering a half-tagged release

Applies to `.github/workflows/uat-release.yml` (ai-task-board#240, #321). The owner performs every step below; agents do not.

## Why a re-run refuses

The `push` job runs `assert_tag_free` before any build: if `:<sha>` already exists at any digest for the backend or the
frontend image, the run fails before writing anything. Tags are written last, so a failed `tag-and-manifest` job can leave
the backend tagged and the frontend not. That state is never repaired automatically. A dry run does not check for an
existing `:<sha>` (it does not log in).

## Read the state

1. Open the failed run and its step summary (the manifest is printed only if the last job finished).
2. In GitHub, Packages, open `casino-backend` and `casino-frontend`, Versions. Note which images carry `:<sha>` and the
   digest each tag resolves to. Compare with the `push` job digests and the attestation ids in the run.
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
again). Afterwards confirm both `:<sha>` tags resolve to the manifest digests and verify each by digest:
`gh attestation verify oci://ghcr.io/<owner>/casino-<name>@<digest> --repo gnovoab/online-casino --signer-workflow gnovoab/online-casino/.github/workflows/uat-release.yml`

## First publish

GHCR may answer `denied` for a package that does not exist yet, so `assert_tag_free` can stop the very first publish
before anything is written. Record the exact GHCR message on ai-task-board#321 (the real text for a missing package or
tag has not been seen yet; do not retry blind), then re-dispatch with `first_publish=true`. That input skips only
`assert_tag_free`; in its place the push job looks up the `:<sha>` tag of each image and stops before any push if any
lookup succeeds (a denied or not-found lookup is tolerated). The guard, scans, attestation and the rule that tagging
never moves an existing tag are unchanged, and the run prints a warning and a step-summary line.
Use it only while EITHER package does not yet exist (a partial first publish, where only one package was created,
needs it again). Never use it on a later publish, when both packages exist: leave it false. After the first
successful publish, the follow-up is to remove the `first_publish` input from the workflow.
