# UAT provision

Applies to `.github/workflows/uat-provision.yml` (ai-task-board#240; ADR-008 s7.4 and s7.4.1). It creates, if missing, the Neon project `casino-uat` and the Render services `casino-uat-backend` and `casino-uat-frontend`, through the providers' public APIs (curl; no downloaded CLI). It never deletes, suspends, changes a plan or reads a secret value.

## Run it

Actions, UAT Provision, Run workflow, branch `main`. Every run waits for the owner's approval on environment `uat` (identity-bound gate; an agent can dispatch, only the owner approves).

| `action` | What it does | Writes |
| --- | --- | --- |
| `verify` (default) | Prints which secret names are present (names only), the environments of the repository and the settings of `uat`, and which of the three resources exist (names, ids, region, plan) | none |
| `plan` | Reads the same and prints what `apply` would create | none (a write call is refused in code) |
| `apply` | Creates what is missing; leaves what exists untouched | create only |

Optional inputs `backend_digest` and `frontend_digest` (`sha256:<64 hex>`, from the `uat-release` run) are needed only to create the Render services. With them the job runs the attestation, revision and run checks of `uat-deploy` first. Without them the Neon project can be created and the Render services are reported as missing and not created.

## What the first `verify` run proves

- Whether `NEON_API_KEY` and `RENDER_API_KEY` are visible to a job bound to `uat` (names only). The job cannot tell an environment secret from a repository secret of the same name; the owner's "environment secrets" statement is therefore proven only for visibility, not for scope.
- Which environments exist and what `uat` is set to (required reviewers, admin bypass, deployment branch policy), read with the job token. If the job started without an approval prompt, `uat` is unprotected: stop.
- That both keys are accepted by the providers, that the Render key sees exactly one workspace, and which of the three resources already exist.

## What stops the run

| Check | Failure |
| --- | --- |
| `UAT_ENABLED`, `UAT_EXPIRES_ON`, `refs/heads/main` (guard, each step) | refuses |
| `action` not `plan`, `verify` or `apply`; a digest that is not `sha256:<64 hex>`; only one digest | refuses |
| A key missing or malformed | names the secret, sends nothing |
| Method or path outside the allowlist (any `DELETE`, suspend, env-var read, `api_keys`, jobs, billing) | refuses before sending |
| Render key sees more or fewer than one workspace | stops (owner pin) |
| An existing or newly created Render service is not on the no-cost plan; a provider answers 402 | stops with "RESTRICTION for the owner" |
| More than one resource of the same name | stops (the job deletes nothing) |

## Not done by this job

Environment variables and secrets of the services (JWT key pair, pepper, database credentials) and the deploy hooks. The services created here do not start until those exist. See ADR-008 s7.4.1.

## Key handling

Keys reach `curl` on stdin only, are masked at the start of the keyed step, and are referenced in that step only. Response bodies are never printed; the one with credentials (Neon create) is masked, read for the id, and deleted. The temporary directory is removed by a trap. Revoke both keys and delete both secrets by the dates in ADR-008 s7.4 (key lifetime).
