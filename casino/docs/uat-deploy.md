# UAT deploy

Applies to `.github/workflows/uat-deploy.yml` (ai-task-board#240 step 3, #317; ADR-008 s6 and s7). It deploys the digests that `uat-release` published and attested. It never builds, never selects by tag, and never touches Neon directly (the backend runs its own Flyway migrations on start).

## Run it

Actions, UAT Deploy, Run workflow, branch `main`. Inputs: `backend_digest` and `frontend_digest` (from the `uat-release` run summary or its `uat-release-manifest` artifact; form `sha256:<64 hex>`), `dry_run` (default true).

- **Dry run (default):** read-only, no environment, no secret, no Render. Checks the kill switch, window and `main`; verifies both attestations (`gh attestation verify`, signer workflow `uat-release.yml`, source ref `refs/heads/main`, no self-hosted runners; the certificate `buildSignerURI` must equal `https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main` exactly); binds digest, revision and release run; cross-checks the release manifest; prints the plan in the run summary and uploads `uat-deploy-plan` (7 days).
- **Real deploy (`dry_run=false`):** the same checks, then the `deploy` job waits for the owner's approval on environment `uat`, re-checks everything in a first step that holds no hook secret, and a second step (guard, hooks check, triggers) holds only the two hook secrets. It triggers Render for the backend and then the frontend with `image@sha256:<digest>`. Render pulls the same digest; nothing is rebuilt. The record `uat-deploy-record` (90 days) lists the deployed refs, revision, release run and Render deploy ids.

A deploy trigger is not a finished deploy. Render builds asynchronously; the owner reads the backend digest on the Render dashboard (ADR-008 s6) and smoke (separate workflow) decides pass or fail.

## What the owner creates first (nothing here is required to merge)

On environment `uat` (required reviewer: owner; admin bypass off; `main` only): secrets `UAT_RENDER_BACKEND_HOOK` and `UAT_RENDER_FRONTEND_HOOK`, each the per-service Render deploy hook URL (`https://api.render.com/deploy/srv-...?key=...`; not an account API key). Repository variables `UAT_ENABLED=true` and `UAT_EXPIRES_ON`. The two hooks exist ONLY as `uat` environment secrets, never as repository or organisation secrets; do not define environment-level `UAT_ENABLED` or `UAT_EXPIRES_ON` variables on `uat` (they would shadow the repository values the guard reads). Services in Frankfurt, free tier, one instance, image-backed, auto-deploy and PR previews off. Render service settings are in the next section. Without the secrets the deploy job stops before any request with `environment secret ... is missing`; the dry run needs none.

## Render service settings (owner steps, in order)

1. **Run `uat-release` first** (`dry_run=false`). Create the Render services only after it has published, because Render needs a released image to start from. Read both `sha256:` digests from the release run summary. If a package shows as private, make it public under GitHub, Packages, package settings, before creating the service (Render pulls without a credential).
2. **Service names, exactly:** `casino-uat-backend` and `casino-uat-frontend`. The smoke host allow-list accepts only `casino-uat-frontend.onrender.com` (or a Render clash suffix), so any other frontend name is refused.
3. **Image URL.** Render service type: existing image. Backend Image URL `ghcr.io/gnovoab/casino-backend@sha256:<released backend digest>`, frontend `ghcr.io/gnovoab/casino-frontend@sha256:<released frontend digest>` (lowercase). The deploy workflow sends `imgURL=<same repository>@sha256:<digest>`, and Render accepts it only if everything except the tag or digest equals the service's own Image URL; otherwise the hook answers 400. Auto-deploy off (an image-backed service never auto-deploys), PR previews off, Frankfurt, free, one instance.
4. **Backend environment** (names only; values come from the owner's secret handling and are never written in the repository or in chat): the contract is the table in [`casino/README.md`](../README.md#hosted-uat-profile-uat) (lines 65 to 80): `SPRING_PROFILES_ACTIVE=uat`, `DB_URL`, `DB_USER`, `DB_PASSWORD`, `JWT_PRIVATE_KEY_PEM`, `JWT_PUBLIC_KEY_PEM`, `CASINO_UAT_JWT_ISSUER`, `CASINO_UAT_JWT_AUDIENCE`, `IDENTITY_HASH_PEPPER`, `CASINO_ALLOWED_ORIGIN` (the frontend origin, `https://casino-uat-frontend.onrender.com`, exact, no path). `PORT` may stay at Render's default; the backend binds `${PORT:8080}`.
5. **Frontend environment:**

   | Variable | Value |
   | --- | --- |
   | `BACKEND_HOST` | the backend's `casino-uat-backend.onrender.com` host (bare host, no scheme); nginx proxies `/v1/` to it same-origin |
   | `CASINO_ALLOWED_ORIGIN` | the frontend's own origin, `https://casino-uat-frontend.onrender.com` (bare `https://<host>`) |
   | `CASINO_ENVIRONMENT` | exactly `uat`; any other non-empty value stops the container, and an empty one lets it start but the smoke row "SPA served with UAT marker" fails |
   | `PORT` | `8080` (nginx listens on a fixed 8080; set it so Render does not have to guess) |

   The container refuses to start if `BACKEND_HOST` is not `<label>.onrender.com` or `CASINO_ALLOWED_ORIGIN` is not a bare `https://<host>`.
6. **Health check path.** Frontend: `/healthz`. Backend: `/actuator/health/liveness`. Why not `/actuator/health`: that endpoint includes the database indicator, so a sleeping or waking Neon database would make Render mark a healthy JVM unhealthy and fail or restart the deploy. Liveness does not touch the database; Flyway has already finished before the port opens, and database reachability is proven by the smoke checks (`/v1/lobby/games`). Both paths are public in the UAT profile (only `health` is exposed).
7. **Backend variables that must NOT exist** (the UAT profile fixes these values on purpose (rate limits, exposed endpoints, API docs, proxy trust, preview mode), and an environment variable overrides the profile): any `CASINO_RATE_LIMIT_*`, any `MANAGEMENT_*`, any `SPRINGDOC_*`, any `SERVER_TOMCAT_REMOTEIP_*`, any `CASINO_PREVIEW_*`, any `SPRING_*` other than `SPRING_PROFILES_ACTIVE`, and `JAVA_TOOL_OPTIONS` (the one deliberate exception, below).
8. **If the free 512 MB backend container is killed for memory** (Render reports out of memory), add `JAVA_TOOL_OPTIONS=-Xmx256m -XX:+UseSerialGC -Xss512k` to the backend only, then redeploy. Do not set it beforehand.
9. **Secrets on environment `uat`:** `UAT_RENDER_BACKEND_HOOK` and `UAT_RENDER_FRONTEND_HOOK` (hook URLs of the two services above), as described in the previous section.
10. **Before running smoke:** open `https://casino-uat-frontend.onrender.com/` once in a browser. A free service sleeps after 15 minutes idle and takes about a minute to wake; the smoke row for `GET /` is not retried, so wake the frontend first, then dispatch the smoke workflow.

## Checks and what stops the run

| Check | Source | Failure |
| --- | --- | --- |
| `UAT_ENABLED`, `UAT_EXPIRES_ON`, `refs/heads/main` | `guard` from `uat-release.sh`, first in each job | refuses (kill switch, expired, other ref) |
| Digest shape | regex `sha256:<64 hex>`, two different values | refuses (a tag is never accepted) |
| Attestation | `gh attestation verify` per image | stops the job |
| Revision | `org.opencontainers.image.revision` from the image config under the attested digest, equal for both images | stops |
| Release run id | taken from the attestation certificate; equal for both; the frontend's baked `RELEASE_RUN_ID` (read from `build-info.json` with `docker create`, `docker cp` and `docker rm`: no image code runs, the container is always removed) must equal it | stops |
| Release manifest | downloaded from that attested run, compared only (digests, revision, run id, not a dry run); manifests are artifacts kept 90 days, so an older release cannot be deployed (fails closed) | stops on mismatch |
| Hooks | exact Render hook URL shape, both present before the first request | stops, names the secret, nothing sent |

Hook values never appear in argv, logs, summary or record (the URL goes to curl on stdin; curl errors and response bodies are withheld).

## Failure and teardown

Statuses of `record.json`: `verified` (dry run), `triggered` (both requests accepted), `partial` (backend accepted, frontend failed), `backend-unconfirmed`. `backend-unconfirmed` means the backend request was sent and its outcome is unknown (HTTP non-2xx or transport failure, both deploy ids null). Check the Render dashboard before re-running or rolling back: Render may have started the deploy. A missing hook writes no record (nothing was sent). `partial`: run again with the same digests, or roll back (separate workflow).

Concurrency: group `uat-hosted-ops` is serialized and never cancels a running deploy. A run waiting for approval on `uat` holds the group; a newer pending dispatch replaces an older pending one. Reject a waiting deploy before dispatching a rollback. Dry runs queue behind it too (kept at workflow level on purpose: one group for all hosted operations, ADR-008 7.1). Teardown follows ADR-008 7.3: with `UAT_ENABLED=false` the workflow refuses; cancel queued runs first.

## Limits (evidence)

Unavailable until the first real run: the exact `gh attestation verify --format json` fields, the `docker buildx imagetools inspect --format '{{json .Image}}'` shape for the index (both shapes are handled), Render accepting `imgURL` with a digest, and the deploy-id response shape (a missing id is recorded as `not-recorded`), and anonymous read of the public GHCR images (the helper never logs in, so the jobs hold no `packages` scope). GitHub Deployment records are not written yet (open question on the PR).
