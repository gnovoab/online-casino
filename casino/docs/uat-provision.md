# UAT provision

Applies to `.github/workflows/uat-provision.yml` (ai-task-board#240; ADR-008 s7.4 and s7.4.1). It creates, if missing, the Neon project `casino-uat` and the Render services `casino-uat-backend` and `casino-uat-frontend`, through the providers' public APIs (curl; no downloaded CLI). It never deletes, suspends, changes a plan or reads a secret value.

## Run it

Actions, UAT Provision, Run workflow, branch `main`. The workflow has two jobs. `verify` runs first with no environment and no provider key: guard, input shape, the protection check of environment `uat-provision` (below), and, when digests are given, the attestation, revision and run checks of `uat-deploy`. Only then does `provision` wait for the owner's approval on environment `uat-provision` (identity-bound gate; an agent can dispatch, only the owner approves). After the approval everything is checked again.

| `action` | What it does | Writes |
| --- | --- | --- |
| `verify` (default) | Prints which secret names are present (names only), the environments of the repository, and which of the three resources exist (names, ids, region, plan) | none |
| `plan` | Reads the same and prints what `apply` would create | none (a write call is refused in code) |
| `apply` | Reads and validates everything first, then creates what is missing; leaves what exists untouched | create only |

Optional inputs `backend_digest` and `frontend_digest` (`sha256:<64 hex>`, from the `uat-release` run) are needed only to create the Render services. Without them the Neon project can be created and the Render services are reported as missing and not created.

## Concurrency and waiting runs

Only `apply` joins the shared group `uat-hosted-ops` (with deploy, rollback and seed/reset); `plan` and `verify` get a group of their own per run, so they never wait behind or block a deploy. A running job is never cancelled.

**A run that waits for the owner's approval still holds its group.** A waiting `apply` blocks deploy, rollback and seed/reset until it is approved or rejected, and GitHub keeps only one pending run per group (a newer waiting run replaces an older pending one). If you no longer want a waiting `apply`, reject it in the Actions run (Review deployments, Reject) rather than leaving it; do not leave several waiting.

## Environment protection check (fail closed)

Before the owner is asked to approve anything, and again after the approval, the job reads the settings of `uat-provision` with the job token and stops unless all of these hold: exactly one required-reviewers rule, naming only the repository owner (a user, no team); admin bypass off; a deployment branch policy set. `protected_branches` is accepted while `main` is the only protected branch (ADR-008 s7.1.1); the job does not read the branch names. If the job token cannot read the settings, the run stops with a message that says so: the check is never reduced to a report. The job token's right to read this endpoint (Actions read) is Unproven until the first run; if the first run stops there, the owner or the project coordinator checks the environment by hand and the check is adjusted in a reviewed change, not skipped.

## What the first `verify` run proves

- Whether `NEON_API_KEY` and `RENDER_API_KEY` are visible to a job bound to `uat-provision` (names only). The job cannot tell an environment secret from a repository secret of the same name; the owner's agent lists the secret names per scope by API instead (read on 22 December 2026: both keys are secrets of `uat-provision`; none in `uat`, none at repository level).
- That the protection check above passes or stops with its reason. The listing of all environments (`environments present: ...`) is best effort and may be reported as not readable (Unavailable); that does not stop the run.
- That both keys are accepted by the providers, that the Render key sees exactly one workspace, and which of the three resources already exist.

## What stops the run

| Check | Failure |
| --- | --- |
| `UAT_ENABLED`, `UAT_EXPIRES_ON`, `refs/heads/main` (guard, each step) | refuses |
| Environment `uat-provision` not protected as above, or not readable | stops before the approval |
| `action` not `plan`, `verify` or `apply`; a digest that is not `sha256:<64 hex>`; only one digest | refuses |
| A key missing or malformed (including a quote, space or newline in it) | names the secret, sends nothing |
| Method or path outside the allowlist (any `DELETE`, suspend, env-var read, `api_keys`, jobs, billing) | refuses before sending |
| Render key sees more or fewer than one workspace | stops (owner pin) |
| An existing or newly created Render service is not on the no-cost plan; a provider answers 402 | stops with "RESTRICTION for the owner" |
| A provider answers 403 | prints the short vendor message; a message about plan, quota or payment is a restriction for the owner |
| 401, 429, 5xx, a curl timeout | stops; nothing is retried (a create is never repeated automatically); check, then re-run |
| More than one resource of the same name; a Neon project in another region; an answer of an unexpected shape | stops (the job deletes nothing) |
| A list answer at its page limit | stops (pagination is not followed) |

`apply` has a read phase and a write phase: every list, the owner pin, the plan checks and the image references are read and validated before the first create, so a refusal found there creates nothing. A failure after a create (for example Neon created, then a Render error) leaves what was created; a re-run reads again and creates only what is still missing.

## Limits to know

- **Pagination is not followed.** Lists are read with a limit (Neon 100, Render owners 100, services 20); an answer at the limit stops the job. A resource beyond the first page would otherwise hide a duplicate.
- **Neon organisation.** If the Neon account works through an organisation, the create call may require an `org_id` that this job does not send; it then stops with the vendor message, and the owner decides.
- **Render image access.** The job sends no `registryCredentialId`. Render can pull `ghcr.io/gnovoab/casino-*` only if those GHCR packages are public; otherwise the owner supplies a registry credential in the Render dashboard (a separate, reviewed change would be needed to automate it).
- **Initial deploy.** Render starts a first deploy when a service is created. It fails (no environment variables, see below) and is not retried by this job. That is expected; the services do not run until the follow-up exists.
- **Error messages.** The vendor `message` of a failed call (200 characters, printable only) is the only part of a response ever printed. It carries no secret by the vendors' behaviour (Proxy).
- **Residual notes (Security L4, L5).** The check of the owner as sole reviewer relies on the environment settings being right at run time; the shared owner login means "agents never approve" stays a process rule (ADR-008 s6, s7.1.1). Masking is GitHub's best-effort filter.

## Not done by this job

Environment variables and secrets of the services (JWT key pair, pepper, database credentials) and the deploy hooks. The services created here do not start until those exist. See ADR-008 s7.4.1.

**Neon role password.** When this job creates the Neon project, the answer carries a role password and connection URI. The job masks every such field and discards the answer; it does not keep or forward them. The later step that builds `DATABASE_URL` for the Render backend must therefore reveal the role password (or reset it) through the Neon API; that step is not built and needs its own reviewed change.

## Key handling

Keys reach `curl` on stdin only, are masked at the start of the keyed step, and are referenced in that step only (a repository-wide test fails if any other workflow names them, expands all secrets, or uses environment `uat-provision`). Response bodies are never printed; the one with credentials (Neon create) is masked field by field (connection URI, its password, the role passwords), read for the id, and deleted. The temporary directory is removed by an EXIT trap on every way out, `die` included. Revoke both keys and delete both secrets by the dates in ADR-008 s7.4 (key lifetime).

## Follow-up (board, not in this PR)

An agent-runtime deny for approving pending deployments (`pending_deployments`) so that "agents never approve" becomes a technical control for the agent runtime; the DATABASE_URL and service-secrets step; reading `uat-provision` in the setup check.
