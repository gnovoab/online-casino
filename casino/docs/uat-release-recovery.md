# UAT release: recovering a half-tagged release

Applies to `.github/workflows/uat-release.yml` (ai-task-board#240, #321). The owner performs every step below; agents do not.

## Why a re-run refuses

The `push` job runs `assert_tag_free` before any build: if `:<sha>` already exists at any digest for the backend or the
frontend image, the run fails before writing anything. Tags are written last, so a failed `tag-and-manifest` job can leave
the backend tagged and the frontend not. That state is never repaired automatically.

## Read the state

1. Open the failed run and its step summary (the manifest is printed only if the last job finished).
2. In GitHub, Packages, open `casino-backend` and `casino-frontend`, Versions. Note which images carry `:<sha>` and the
   digest each tag resolves to. Compare with the `push` job digests and the attestation ids in the run.
3. Decide whether each tagged digest is the one the failed run built (attested, scanned) or not.

## Fix it (owner only)

- Tagged digest matches the run and one image is untagged: add the missing tag from the Packages UI, or remove the
  `:<sha>` tag from the tagged image and re-run (below).
- Tagged digest is not the run's, or you are unsure: remove the `:<sha>` tag from both images, then re-run.
- API alternative: `gh api -X DELETE /users/<owner>/packages/container/<name>/versions/<version-id>` (list ids with
  `gh api /users/<owner>/packages/container/<name>/versions`); needs the `delete:packages` scope. Deleting a version
  removes every tag on it, so check its other tags first.

## Re-run

Dispatch `uat-release` again with the same `git_sha` and `dry_run` false (the window and the `uat-release` approval apply
again). Afterwards confirm both `:<sha>` tags resolve to the manifest digests and run `gh attestation verify`.
