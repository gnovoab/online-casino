# UAT provision

Applies to `.github/workflows/uat-provision.yml` (ai-task-board#240; contract: [ADR-008 section 7.4](https://github.com/gnovoab/online-casino/blob/main/casino/adr-008-hosted-uat-topology.md#74-api-provisioning-with-account-keys-owner-directive-of-22-december-2026-recorded-on-240)). It creates the hosted UAT by API so no one builds it by hand: one Neon project `casino-uat` (Postgres 16, `aws-eu-central-1`) and two Render free web services, `casino-uat-backend` and `casino-uat-frontend` (region `frankfurt`, one instance, image by digest, auto deploy off). It deploys the digests that `uat-release` published; `uat-deploy` and `uat-rollback` take over from there. Pinned decisions: UAT only, free tier, Frankfurt, expiry 5 January 2027, keys revoked the next morning.

**Status of the authority: recorded.** The owner directive of 22 December 2026 is recorded on ai-task-board#240 ([comment 7970850587](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7970850587)): the two account keys `NEON_API_KEY` and `RENDER_API_KEY` are held on environment `uat-provision`, the owner stays required reviewer on every `uat-*` environment, and forced rotation needs its own separate recorded decision. `devops-cicd` may dispatch this workflow under ADR-008 section 7.4 only once the guard allow entries are applied; until then the owner dispatches by clicking. The owner approval click is required on every run. Real runs also need the Principal Developer follow-up items listed in the PR #135 and PR #136 comments.

## Owner steps, in order

1. **Create the vendor accounts**, UAT-only, **no card on file** (so no paid resource can exist). Neon and Render, free plans. Render: the key must see ONE workspace only (the workflow refuses two).
2. **Create and protect the environment `uat-provision`** (Settings, Environments) before any secret: deployment branches `main` only, required reviewer the owner only, **prevent self-review off** (agents dispatch under the owner login), **admin bypass off**. Repository variables `UAT_ENABLED=true` and `UAT_EXPIRES_ON=2027-01-05` (the same guard as every `uat-*` workflow).
3. **Settings read-back by agents before the first secret.** An agent reads the `uat-provision` settings back by read-only API (reviewer exactly the owner, admin bypass off, branch rule `main` only) and the owner checks that report. No secret before it.
4. **Paste the two keys** as secrets of `uat-provision`: `NEON_API_KEY` and `RENDER_API_KEY` (never repository secrets, never on `uat`, so `uat-deploy`, `uat-rollback` and `uat-smoke` never see an account key).
5. **Approve the gate** when the provision run waits (a dry run waits too: it holds the keys). Dry run first.
6. **After provisioning, read the two Render deploy hooks** (one per service, dashboard) and paste them as secrets `UAT_RENDER_BACKEND_HOOK` and `UAT_RENDER_FRONTEND_HOOK` on environment `uat`. They serve later redeploys through `uat-deploy`; the built-in job token cannot write environment secrets.
7. **Revoke both keys and delete both `uat-provision` secrets by the next morning.** Hard backstop: 5 January 2027 or the first public exposure, whichever is earlier. Revoke checklist below.

**Runbook line: reject or cancel a pending provision run promptly.** A run waiting on the gate already holds the shared `uat-hosted-ops` concurrency group, so `uat-deploy`, `uat-rollback` and every other hosted operation queue behind it. If you do not mean to approve it, reject it or cancel the run at once.

The environment name is one constant in the workflow (`environment: uat-provision`), checked by `uat-provision-workflow.test.sh`.

## Run it

Actions, UAT Provision, Run workflow, branch `main`. Inputs: `backend_digest`, `frontend_digest` (from the `uat-release` run summary; form `sha256:<64 hex>`; nothing else is accepted), `dry_run` (default true), `force_rotate` (default false, see below). Every run waits for the owner's approval on `uat-provision`.

- `verify` job (no environment, no key): guard, digest shape, attestations, revision and run binding (the same `verify_release` as `uat-deploy`). Nothing is provisioned from an unattested digest.
- `provision` job: re-checks without keys, then one step holds only the two keys. The guard runs before the debug check.
- **Dry run (default):** GET requests only (Neon organisations and projects, Render owners, the two service lookups). It prints the plan in the log and the run summary; it creates and generates nothing. It proves that both keys work and that the field names the script reads are right (Proxy until this first dry run).
- **Real run (`dry_run=false`), in this order:** the Neon project (only if absent) and its direct (not pooled) connection; the generated secrets; the Render **backend created with non-secret environment variables only** (`PORT`, `SPRING_PROFILES_ACTIVE`, `DB_URL` without credentials, `DB_USER`, issuer, audience, origin; S14: no secret value in the create body); then, only because this run created the backend, the four secret keys one per allowlisted single-key PUT (`DB_PASSWORD`, `JWT_PRIVATE_KEY_PEM`, `JWT_PUBLIC_KEY_PEM`, `IDENTITY_HASH_PEPPER`); then **one deploy by digest** (`imageUrl`, Proxy; no tag fallback). The frontend is created (no secret) and deployed by digest the same way. The explicit deploy is the one waited on: a deploy that Render starts itself at create fails on the backend before its secrets exist and is ignored. When a deploy reports live, its image reference is compared with the digest if the API returns it (Proxy).
- **Idempotent:** an existing project or service is never recreated, and an existing backend never gets secrets written again. Service ids, the Neon project id and the Render owner are pinned to the ones resolved in the run: a service must be a free web service of the pinned owner with an explicit plan.
- **Neon organisation (Proxy):** a Neon account that belongs to an organisation needs `org_id` on every project call. The script discovers it by API and pins it for the run (like the Render owner): the single organisation the key sees, or, when there are several, the one that already holds `casino-uat` by exact name. Zero organisations, several with none holding the project, or several holding it stop the run with a message for the owner; nothing is guessed or created. Nobody needs to change anything in Neon.
- **Error text:** the response body is never printed. After a failed read-only GET (not `connection_uri`, never a write) the script prints the provider's `message` field only: only letters, digits, space and `.,;_()/=+-` are kept (no colon, hash or bracket, so no workflow command can form), at most 200 characters, withheld if it contains either account key, the first 8 characters of either key, any generated secret line, or any token of 16 or more letters, digits, `_`, `.` or `-`.
- **Other Neon projects are never touched.** Project calls are a list filtered by the name `casino-uat` inside the pinned organisation, then the endpoints and connection of the one project whose name is exactly `casino-uat`; the create posts only that name, only when it is absent. An existing project with another name (for example the owner's generated-name one) is never listed by id, read, renamed or deleted.
- **`force_rotate=true` re-reads and never resets:** it re-reads the Neon DB credentials and never resets the DB password (the script never calls Neon `reset_password`).
- **Deploy wait:** the workflow sets `WAIT_POLLS=120` (5 seconds apart, about 10 minutes per service); the `provision` job timeout is 45 minutes and the run holds the shared `uat-hosted-ops` group for that long at most.
- If the backend exists but the Neon project does not, the plan (dry and real) says `Neon absent but backend present: needs force_rotate=true (owner decision)` and nothing is created.

Dry-run plan text expected on a fresh account (digests and owner as dispatched):

```
- Neon project casino-uat (aws-eu-central-1, Postgres 16): absent, would create
- Render casino-uat-backend (free, frankfurt): absent, would create from ghcr.io/<owner>/casino-backend@sha256:<64 hex> with non-secret env only, then write generated secrets one key per call and deploy by digest
- Render casino-uat-frontend (free, frankfurt): absent, would create from ghcr.io/<owner>/casino-frontend@sha256:<64 hex>
- dry run: GET calls only, nothing created, no secret generated
```

## What it can and cannot do

Allowed calls (an allowlist of method and path in `uat-provision.sh`; anything else is refused before curl runs): Render: list services by the two exact names, list owners (read only, to pin the workspace id), create a web service under the pinned owner, set one env var from a fixed key list on the resolved backend only, trigger and read deploys of the two resolved services. Neon: list the key's organisations (`GET /users/me/organizations`, read only), list projects by name inside the one pinned organisation (`org_id`), create the project in it, read the endpoints and the direct connection URI of the resolved project id only. The DB password is re-read, never reset (no Neon `reset_password`). Never: any DELETE, suspend or scale, Render jobs, replace-all env-var PUT, reading env-var values back, plan or billing changes, owner changes, members, API keys, webhooks, Neon project, branch or role deletion or key calls. The base URLs are constants, curl is `--proto =https` without `-L` or `-v`, and the key goes to curl on stdin, never argv.

## Controlled exception to the runbook GAP-1 (generated secrets)

The runbook rule is that secret values do not pass through the workflow. This workflow is a controlled exception for exactly these values: the JWT key pair and the identity pepper (generated here) and the Neon database password (read here). **The exception is recorded** by the owner directive of 22 December 2026 ([#240 comment 7970850587](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7970850587); see the status above and ADR-008 section 7.4). The controls: every value is masked with `::add-mask::` at once, each line of a PEM and also the JSON-escaped form (the single line as it appears in a request body); written only to files in a private temp directory and sent to the Render API by file; never to `GITHUB_OUTPUT`, `GITHUB_ENV`, the step summary, an artifact, a cache or a job output, never to an argument list; the directory is deleted when the step ends, also on failure. Responses are written to files and never printed (only the HTTP status and named non-secret fields). The job refuses to run when `ACTIONS_STEP_DEBUG` or `RUNNER_DEBUG` is on. No third-party action is used. Masking is GitHub's best-effort filter.

## Failure and recovery

- **A failed run after the backend was created leaves its secrets unwritten (S15).** A re-run will not write them (fail-safe: a run never writes secrets of an existing backend). Recovery needs `force_rotate=true` **and a recorded owner decision before dispatch**. Warnings: all sessions end (new key pair), identity hashes break (new pepper; acceptable on synthetic data only). The failing run prints the same recovery text.
- **Case: secrets written, deploy failed or not live.** The run prints `backend secrets written, deploy by digest not confirmed: a re-run does not redeploy; redeploy through uat-deploy once the hooks are on uat`. The secrets are in place; a re-run (without `force_rotate`) writes nothing and does not redeploy. Read the deploy state in the Render dashboard, paste the two deploy hooks on `uat` (owner step 6), then redeploy the digest through `uat-deploy`.
- **`force_rotate=true` partial failure.** The six keys are written one per call, the private key before the public key. A failure between those two writes leaves a mismatched pair. The run prints `rotation incomplete: re-run with force_rotate=true`; recovery is that re-run (again with a recorded owner decision).
- **Name collision (the predicted URL differs, the name was taken on Render):** the run stops, nothing is deleted by the tool. **Suspend or delete the stray service in the Render dashboard immediately** (it is a free service you did not intend), then decide on a new name in a PR.
- A frontend without a backend, two services of one name, a service that is not free or not owned by the pinned owner, a pooled Neon host, or two Render workspaces stop the run before any write.
- A failure before the backend is created: re-run with the same digests; created pieces are found by name and skipped.
- Services created in the account stay until the owner deletes them in the dashboard (this tool never deletes). Teardown follows ADR-008 section 7.3.

## Revoke checklist (the morning after; hard backstop 5 January 2027 or first public exposure)

1. Delete the environment `uat-provision` (this deletes its secrets) or at least both secrets.
2. Revoke the Render API key (Account settings, API Keys) and the Neon API key (Account settings, API keys) in each provider.
3. Confirm `uat-deploy`, `uat-rollback` and `uat-smoke` still run: they hold no account key (the Render deploy hooks are separate secrets on `uat`).
4. Record the revocation time on the board issue.

## Limits (evidence)

**Verified by dry run 51204919195** (main `85d779d`, 23 December 2026): `GET /users/me/organizations`, `GET /projects?org_id=...`, Render `GET /owners` and `GET /services` answered 200 and parsed. Everything else below stays Proxy until the first real run. Render and Neon request and response field names are **Proxy**: written without a web tool from the public API, and the offline tests use a stub with the same names. Unavailable until the first real run: `org_id` in the create body, the Neon `connection_uri` and `endpoints` shapes, the Render owners shape (and `ownerId`/`plan` in the service list) and the create-service body (`image.imagePath`, `serviceDetails.runtime`), the deploy `imageUrl` request field and the deploy image reference field, the deploy status values, free-tier limits and whether Neon offers Frankfurt on the free plan.

`DB_URL` form (**Proxy**): the backend validator `UatStartupValidator` requires `sslmode=verify-full` and allows `sslfactory` `org.postgresql.ssl.DefaultJavaSSLFactory` or `org.postgresql.ssl.LibPQFactory`. With `verify-full` and the default factory the driver wants a `root.crt` that the image does not carry, so the script writes `?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory`, which verifies against the JDK truststore of the image. That the Neon certificate chain is in that truststore is not proven until the first backend start.

The offline tests (`uat-provision.test.sh`, `uat-provision-workflow.test.sh`) run in `casino-ci.yml`, in the same step as the sibling uat tests (authorised for this purpose only); the workflow itself has never run.
