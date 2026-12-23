# UAT journeys

Applies to `.github/workflows/uat-journeys.yml` (Product QA catalogue J1 to J10; ADR-008 sections 4.4, 6, 7.1). It runs customer journeys against the hosted UAT frontend and, through its same-origin `/v1/`, the backend.

**Owner directive (2026-12-23, recorded):** synthetic test accounts with `example.invalid` emails, created by automated UAT journey runs against casino-uat only, never production, containing no real personal data, left in place, at most about 10 registrations per run (this run makes 7 requests and keeps 2 accounts).

No secret, no GitHub environment, no vendor key. Passwords are generated in the run, masked and never printed, never in argv (curl reads headers from stdin and bodies from private files) and never in the evidence. Pure bash and curl (jq for JSON): `casino/scripts/uat/uat-journeys.sh`, tested offline by `uat-journeys.test.sh` (stub curl and sleep, in the CI shell-test step).

## Run it

Actions, UAT Journeys, Run workflow (branch main). Inputs: `base_url` (same allow-list as the smoke), `backend_digest`, `frontend_digest`, `digest_provenance` (where the digests came from), `dry_run` (default `true`). `dry_run=true` runs the guard, validation and offline tests and prints the plan; it sends **no request at all**. Do not run it while testers use the UAT: register and login are 5 per minute per IP, shared by everyone (ADR-008 section 4.4).

Trigger that needs no input: a run after a successful **UAT Deploy on main** (`workflow_run`: only that workflow, only conclusion `success`, only this repository). It fires only from the workflow file on the default branch (merging it arms it), needs the repository variable `UAT_FRONTEND_HOST` (post-deploy runs only), and waits 240 s for Render to finish. **There is no schedule trigger**: ADR-008 section 7.2 says no scheduled workflow, and a weekly schedule is an open owner decision (ADR-008 section 11 item 4); adding one is a separate change after that decision.

**workflow_run safety, and the one trade-off for the reviewers to decide.** The run checks out its own commit (`github.sha`, the default branch), never the triggering run's code, and executes nothing from it. Job permissions are `contents: read` plus `actions: read`. `actions: read` exists for one reason: to download the `uat-deploy-record` artifact of the triggering deploy so the two image digests are bound to what was deployed. That is a download from the triggering run, kept deliberately: it is data only (one JSON file, never executed, parsed strictly by `jq` and the digest validators, and refused unless it is a real, triggered, non-dry-run record). If the reviewers prefer no download at all, remove that step: post-deploy runs then skip (or need the digests as manual inputs) and `actions: read` goes away. Manual runs download nothing (digests are inputs).

Every run starts with the fail-closed guard (main ref, `UAT_ENABLED`, `UAT_EXPIRES_ON`). The concurrency group is its own, `uat-journeys` (non-cancelling), **not** `uat-hosted-ops`: a journey run lasts up to about 28 minutes and must not hold up a rollback, and a newly queued run in a shared group would cancel a pending rollback or deploy (GitHub keeps one pending run per group). Trade-off: it is not serialised with deploy, rollback, provision or the smoke (the smoke is unchanged). The post-deploy run starts after the deploy ended; for manual runs, not running during a deploy is a process rule, not a control. A journey run that overlaps a rollout can only produce a false failure.

## Pacing

At most 3 calls per bucket (register, login) per window (security criterion M1, the limit is 5 per minute per IP), then a 65 s sleep: 7 registrations and 4 logins take three pauses. Sequential. Any 429 aborts the run at once, with no retry; the partial evidence is kept and uploaded. A run may briefly use the shared bucket together with testers: this is accepted risk R-UAT-RL1 (#244). The quiet window (do not run while testers use the UAT) is a process rule, not a control.

## Journeys

J1 lobby; J2 register (valid, under 18, duplicate email, duplicate username, bad postcode, gamstop-excluded prefix, throwaway account); J3 login with cookie flags (`__Secure-` prefix, Secure, HttpOnly), wrong password, refresh, logout, refresh refused; J4 wallet view; J5 deposits 1.00 and 10000.00, replay does not double-credit, same key with another amount is 409, bounds 0.99 and 10000.01 are 400, balance equals 10001.00; J6 withdrawals, over-withdraw is 422 with the balance unchanged, ledger sum equals the balance; J7 self-exclusion (six months) only on the throwaway account created in the same run (skipped if its registration did not return 201; never on any other account), then login and wallet are refused; J10 hardening paths (`/v1/v3/api-docs`, `/v1/swagger-ui/index.html`, `/v1/actuator/health` are 401, 403 or 404; the same paths on the frontend are the SPA or an error, never API docs or health JSON). Usernames and emails are `pqa<run id>x<attempt><role>` at `example.invalid`, unique per run and attempt.

## Evidence

Artifact `uat-journey-evidence` (90 days): a markdown and a JSON file, one row per step (journey, step, call, HTTP status, expected, result, `RateLimit-Remaining`, UTC time). Never a body, token or cookie. Generated passwords are masked in the log, `set -x` and verbose curl are never used, and no response body is written to a step log. The header carries the run id, the main SHA, the frontend URL, both image digests and their provenance.

**Digest binding is Proxy.** Without a vendor key the digest of the running service cannot be observed. The digests are recorded inputs (manual run) or the digests the UAT Deploy record says were triggered; a triggered deploy is not proof of what runs (the owner reads the Render dashboard). Also Proxy until the first real run: the exact status codes of the J10 backend paths, and `SameSite`/cookie behaviour through the proxy.

**Run limit (24 hours).** Before a real run (post-deploy or manual with `dry_run=false`) the plan step counts the real runs of this workflow on main created in the last 24 hours (Actions runs API, `actions: read`) and refuses when 3 or more exist. The limit is the constant `RUNS_MAX_24H` in `uat-journeys.sh`, not an input, and it applies even when the dispatch helper is bypassed. Real means any run whose name does not end in `(dry)`: `run-name` marks a manual dry run `(dry)` and everything else `(real)`; skipped runs and the current run are not counted. Only attempt 1 may start real journeys: a re-run (attempt 2 or later, or a missing or non-numeric attempt) keeps the run id and creation time, would not count itself, and is refused: start a new dispatch instead. A dry-run plan re-run is not blocked (it sends nothing). An API error, an unreadable answer or more than one page refuses (fail closed). Reason: up to 400 to 550 leftover synthetic accounts a day if dispatched repeatedly (ai-task-board #412).

**The two kept accounts.** Each real run keeps two synthetic accounts, `pqa<run id>x<attempt>a` and `pqa<run id>x<attempt>b` (both `@example.invalid`): account A (the main journey account) and account B (the throwaway used for self-exclusion in J7). Both are left in place by owner directive.

Not covered: J8 and J9, UI rendering, email verification, real GAMSTOP (simulated adapter).
