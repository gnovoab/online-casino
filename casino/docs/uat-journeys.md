# UAT journeys

Applies to `.github/workflows/uat-journeys.yml` (Product QA catalogue J1 to J10; ADR-008 sections 4.4, 6, 7.1). It runs customer journeys against the hosted UAT frontend and, through its same-origin `/v1/`, the backend.

**Owner directive (2026-12-23, recorded):** synthetic test accounts with `example.invalid` emails, created by automated UAT journey runs against casino-uat only, never production, containing no real personal data, left in place, at most about 10 registrations per run (this run makes 7 requests and keeps 2 accounts).

No secret, no GitHub environment, no vendor key. Passwords are generated in the run, masked and never printed, never in argv (curl reads headers from stdin and bodies from private files) and never in the evidence. Pure bash and curl (jq for JSON): `casino/scripts/uat/uat-journeys.sh`, tested offline by `uat-journeys.test.sh` (stub curl and sleep, in the CI shell-test step).

## Run it

Actions, UAT Journeys, Run workflow (branch main). Inputs: `base_url` (same allow-list as the smoke), `backend_digest`, `frontend_digest`, `digest_provenance` (where the digests came from), `dry_run` (default `true`). `dry_run=true` runs the guard, validation and offline tests and prints the plan; it sends **no request at all**. Do not run it while testers use the UAT: register and login are 5 per minute per IP, shared by everyone (ADR-008 section 4.4).

Triggers that need no input: a weekly schedule and a run after a successful **UAT Deploy**. Both fire only from the workflow file on the default branch (merging it arms them), need the repository variable `UAT_FRONTEND_HOST`, and read the digests from the `uat-deploy-record` artifact of a real deploy (dry-run deploys have none, so the run is skipped). After a deploy the run first waits 240 s for Render to finish.

Every run starts with the fail-closed guard (main ref, `UAT_ENABLED`, `UAT_EXPIRES_ON`). The concurrency group is `uat-hosted-ops`, shared with deploy, rollback, provision and the smoke (the smoke moved into it in the same PR), so none of them overlap.

## Pacing

At most 4 calls per bucket (register, login) per window, then a 65 s sleep. Sequential. Any 429 aborts the run at once, with no retry; the partial evidence is kept and uploaded.

## Journeys

J1 lobby; J2 register (valid, under 18, duplicate email, duplicate username, bad postcode, gamstop-excluded prefix, throwaway account); J3 login with cookie flags (`__Secure-` prefix, Secure, HttpOnly), wrong password, refresh, logout, refresh refused; J4 wallet view; J5 deposits 1.00 and 10000.00, replay does not double-credit, same key with another amount is 409, bounds 0.99 and 10000.01 are 400, balance equals 10001.00; J6 withdrawals, over-withdraw is 422 with the balance unchanged, ledger sum equals the balance; J7 self-exclusion (six months) on the throwaway account, then login and wallet are refused; J10 hardening paths (`/v1/v3/api-docs`, `/v1/swagger-ui/index.html`, `/v1/actuator/health` are 401, 403 or 404; the same paths on the frontend are the SPA or an error, never API docs or health JSON). Usernames and emails are `pqa<run id><attempt><role>` at `example.invalid`, unique per run and attempt.

## Evidence

Artifact `uat-journey-evidence` (90 days): a markdown and a JSON file, one row per step (journey, step, call, HTTP status, expected, result, `RateLimit-Remaining`, UTC time). Never a body, token or cookie. The header carries the run id, the main SHA, the frontend URL, both image digests and their provenance.

**Digest binding is Proxy.** Without a vendor key the digest of the running service cannot be observed. The digests are recorded inputs (manual run) or the digests the UAT Deploy record says were triggered; a triggered deploy is not proof of what runs (the owner reads the Render dashboard). Also Proxy until the first real run: the exact status codes of the J10 backend paths, and `SameSite`/cookie behaviour through the proxy.

Not covered: J8 and J9, UI rendering, email verification, real GAMSTOP (simulated adapter).
