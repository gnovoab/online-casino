# UAT deploy

Applies to `.github/workflows/uat-deploy.yml` (ai-task-board#240 step 3, #317; ADR-008 s6 and s7; multi-service catalogue #438/#435). It deploys the digests that `uat-release` published and attested. It never builds, never selects by tag, and never touches Neon directly (the backend runs its own Flyway migrations on start).

**Catalogue:** the helper carries a declarative four-service catalogue (role, GHCR image, build context, Dockerfile, target, Render hook secret): `backend` (`casino-backend`), `frontend` (`casino-frontend`), `football_engine` (`football-engine`), `football_sportsbook` (`football-sportsbook`). The football pair is optional: without it the original two-image path and order (backend, then frontend) are unchanged; with it all four run (order: backend, football engine, football sportsbook, frontend).

## Run it

Actions, UAT Deploy, Run workflow, branch `main`. Inputs: `backend_digest` and `frontend_digest` (required; from the `uat-release` run summary or its `uat-release-manifest` artifact; form `sha256:<64 hex>`), optional `football_engine_digest` and `football_sportsbook_digest` (either both or neither, different from each other and from the base pair), `dry_run` (default true).

- **Dry run (default):** read-only, no environment, no secret, no Render. Checks the kill switch, window and `main`; verifies the attestation of every active image (`gh attestation verify`, signer workflow `uat-release.yml`, source ref `refs/heads/main`, no self-hosted runners; the certificate `buildSignerURI` must equal `https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main` exactly); binds digest, revision and release run for every active image (all must agree); cross-checks the release manifest (schema `1.0` or `2.0`, every active image digest); prints the plan in the run summary and uploads `uat-deploy-plan` (7 days).
- **Real deploy (`dry_run=false`):** the same checks, then the `deploy` job waits for the owner's approval on environment `uat`, re-checks everything in a first step that holds no hook secret, and a second step (guard, hooks check, triggers) holds only the hook secrets. It triggers Render in catalogue deploy order (`backend`, then `football_engine`, `football_sportsbook` when given, then `frontend`) with `image@sha256:<digest>`. Render pulls the same digest; nothing is rebuilt. The record `uat-deploy-record` (90 days) lists the deployed refs, revision, release run and per-service Render deploy ids (`backend_deploy_id`, `frontend_deploy_id`, `football_engine_deploy_id`, `football_sportsbook_deploy_id`; absent images are null).

A deploy trigger is not a finished deploy. Render builds asynchronously; the owner reads the backend digest on the Render dashboard (ADR-008 s6) and smoke (separate workflow) decides pass or fail.

## What the owner creates first (nothing here is required to merge)

On environment `uat` (required reviewer: owner; admin bypass off; `main` only): secrets `UAT_RENDER_BACKEND_HOOK` and `UAT_RENDER_FRONTEND_HOOK`, plus `UAT_RENDER_FOOTBALL_ENGINE_HOOK` and `UAT_RENDER_FOOTBALL_SPORTSBOOK_HOOK` when the football pair is deployed, each the per-service Render deploy hook URL (`https://api.render.com/deploy/srv-...?key=...`; not an account API key). Repository variables `UAT_ENABLED=true` and `UAT_EXPIRES_ON`. Hooks exist ONLY as `uat` environment secrets, never as repository or organisation secrets; do not define environment-level `UAT_ENABLED` or `UAT_EXPIRES_ON` variables on `uat` (they would shadow the repository values the guard reads). Services in Frankfurt, free tier, one instance, image-backed, auto-deploy and PR previews off; football services `football-uat-engine` and `football-uat-sportsbook` are created by the owner-manual provisioning runbook (ai-task-board#442), not by `uat-provision`. The frontend service sets `BACKEND_HOST` to the backend's `onrender.com` host (and `FOOTBALL_BACKEND_HOST` once frontend routes land) so nginx proxies `/v1/` same-origin. Without a required hook the deploy job stops before any request with `environment secret ... is missing`; the dry run needs none, and the two-image deploy does not require the football hooks.

## Checks and what stops the run

| Check | Source | Failure |
| --- | --- | --- |
| `UAT_ENABLED`, `UAT_EXPIRES_ON`, `refs/heads/main` | `guard` from `uat-release.sh`, first in each job | refuses (kill switch, expired, other ref) |
| Digest shape | regex `sha256:<64 hex>`; football pair both or neither; all digests distinct | refuses (a tag is never accepted) |
| Attestation | `gh attestation verify` per active image | stops the job |
| Revision | `org.opencontainers.image.revision` from the image config under each attested digest, equal for all active images | stops |
| Release run id | taken from each attestation certificate; equal for all active images; the frontend's baked `RELEASE_RUN_ID` (read from `build-info.json` with `docker create`, `docker cp` and `docker rm`: no image code runs, the container is always removed) must equal it | stops |
| Release manifest | downloaded from that attested run, compared only (schema `1.0` or `2.0`, digests of every active image, revision, run id, not a dry run); manifests are artifacts kept 90 days, so an older release cannot be deployed (fails closed) | stops on mismatch |
| Hooks | exact Render hook URL shape for each active image before the first request | stops, names the secret, nothing sent |

Hook values never appear in argv, logs, summary or record (the URL goes to curl on stdin; curl errors, response bodies and hook values are withheld).

## Failure and teardown

Statuses of `record.json`: `verified` (dry run), `triggered` (all active requests accepted), `partial` (a later request failed after at least one accepted; earlier ids recorded, failed/untriggered ids null), `backend-unconfirmed` (the first backend request was sent and its outcome is unknown: HTTP non-2xx or transport failure, all deploy ids null). Check the Render dashboard before re-running or rolling back: Render may have started the deploy. A missing hook writes no record (nothing was sent). `partial`: run again with the same digests, or roll back (separate workflow).

Concurrency: group `uat-hosted-ops` is serialized and never cancels a running deploy. A run waiting for approval on `uat` holds the group; a newer pending dispatch replaces an older pending one. Reject a waiting deploy before dispatching a rollback. Dry runs queue behind it too (kept at workflow level on purpose: one group for all hosted operations, ADR-008 7.1). Teardown follows ADR-008 7.3: with `UAT_ENABLED=false` the workflow refuses; cancel queued runs first.

## Limits (evidence)

Unavailable until the first real run: the exact `gh attestation verify --format json` fields, the `docker buildx imagetools inspect --format '{{json .Image}}'` shape for the index (both shapes are handled), Render accepting `imgURL` with a digest, and the deploy-id response shape (a missing id is recorded as `not-recorded`), and anonymous read of the public GHCR images (the helper never logs in, so the jobs hold no `packages` scope). GitHub Deployment records are not written yet (open question on the PR). Football images deployed by this path require the football Dockerfiles' base digest pins (parallel prerequisite #441); `uat-release` refuses while they are unpinned.
