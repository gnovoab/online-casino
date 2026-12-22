# UAT deploy

Applies to `.github/workflows/uat-deploy.yml` (ai-task-board#240 step 3, #317; ADR-008 s6 and s7). It deploys the digests that `uat-release` published and attested. It never builds, never selects by tag, and never touches Neon directly (the backend runs its own Flyway migrations on start).

## Run it

Actions, UAT Deploy, Run workflow, branch `main`. Inputs: `backend_digest` and `frontend_digest` (from the `uat-release` run summary or its `uat-release-manifest` artifact; form `sha256:<64 hex>`), `dry_run` (default true).

- **Dry run (default):** read-only, no environment, no secret, no Render. Checks the kill switch, window and `main`; verifies both attestations (`gh attestation verify`, signer workflow `uat-release.yml`, source ref `refs/heads/main`, no self-hosted runners); binds digest, revision and release run; cross-checks the release manifest; prints the plan in the run summary and uploads `uat-deploy-plan` (7 days).
- **Real deploy (`dry_run=false`):** the same checks, then the `deploy` job waits for the owner's approval on environment `uat`, re-checks everything, and triggers Render for the backend and then the frontend with `image@sha256:<digest>`. Render pulls the same digest; nothing is rebuilt. The record `uat-deploy-record` (90 days) lists the deployed refs, revision, release run and Render deploy ids.

A deploy trigger is not a finished deploy. Render builds asynchronously; the owner reads the backend digest on the Render dashboard (ADR-008 s6) and smoke (separate workflow) decides pass or fail.

## What the owner creates first (nothing here is required to merge)

On environment `uat` (required reviewer: owner; admin bypass off; `main` only): secrets `UAT_RENDER_BACKEND_HOOK` and `UAT_RENDER_FRONTEND_HOOK`, each the per-service Render deploy hook URL (`https://api.render.com/deploy/srv-...?key=...`; not an account API key). Repository variables `UAT_ENABLED=true` and `UAT_EXPIRES_ON`. Services in Frankfurt, free tier, one instance, image-backed, auto-deploy and PR previews off. The frontend service sets `BACKEND_HOST` to the backend's `onrender.com` host so nginx proxies `/v1/` same-origin. Without the secrets the deploy job stops before any request with `environment secret ... is missing`; the dry run needs none.

## Checks and what stops the run

| Check | Source | Failure |
| --- | --- | --- |
| `UAT_ENABLED`, `UAT_EXPIRES_ON`, `refs/heads/main` | `guard` from `uat-release.sh`, first in each job | refuses (kill switch, expired, other ref) |
| Digest shape | regex `sha256:<64 hex>`, two different values | refuses (a tag is never accepted) |
| Attestation | `gh attestation verify` per image | stops the job |
| Revision | `org.opencontainers.image.revision` from the image config under the attested digest, equal for both images | stops |
| Release run id | taken from the attestation certificate; equal for both; the frontend's baked `RELEASE_RUN_ID` (read with `cat` from `build-info.json`, container not started, no network) must equal it | stops |
| Release manifest | downloaded from that attested run, compared only (digests, revision, run id, not a dry run) | stops on mismatch |
| Hooks | exact Render hook URL shape, both present before the first request | stops, names the secret, nothing sent |

Hook values never appear in argv, logs, summary or record (the URL goes to curl on stdin; curl errors and response bodies are withheld).

## Failure and teardown

A failure after the backend trigger writes a `partial` record and fails the job; run again with the same digests, or roll back (separate workflow). Teardown follows ADR-008 7.3: with `UAT_ENABLED=false` the workflow refuses; cancel queued runs first. The group `uat-hosted-ops` is serialized and never cancels a running deploy.

## Limits (evidence)

Unavailable until the first real run: the exact `gh attestation verify --format json` fields, the `docker buildx imagetools inspect --format '{{json .Image}}'` shape for the index (both shapes are handled), Render accepting `imgURL` with a digest, and the deploy-id response shape (a missing id is recorded as `not-recorded`). GitHub Deployment records are not written yet (open question on the PR).
