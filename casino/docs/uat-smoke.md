# UAT smoke

Applies to `.github/workflows/uat-smoke.yml` (ai-task-board#240, #317; ADR-008 sections 4.4, 4.5, 5, 6). Read-mostly and credential-free: it sends no
secret, token, cookie or body, creates no account and changes no data. It depends only on the base URL of the hosted UAT frontend.
It never rolls back: a failed smoke reports, and the owner decides (ADR-008 section 6, #240 decision 2).

## Run it

GitHub repo, Actions, UAT Smoke, Run workflow (branch main). Inputs:

| Input | Meaning |
| --- | --- |
| `base_url` | `https://<service>.onrender.com`, the UAT **frontend** (see the allow-list below) |
| `dry_run` | `true` (default): checks the guard and the URL and runs the offline tests; nothing is probed. `false`: smokes the hosted UAT |
| `run_ip_probe` | `false` (default). `true` adds the optional probe P4 (below) |

Every job first runs the same fail-closed guard as `uat-release`: ref is `refs/heads/main`, `UAT_ENABLED` is exactly `true`,
`UAT_EXPIRES_ON` is a real, unexpired date. No job uses a GitHub environment: the smoke holds no secret and deploys nothing, and ADR-008
sections 7.1 and 10 keep it outside the protected environments, so nothing waits for an approval.

Open the run summary. It prints `DONE: smoke passed (see Not covered)`, or `WAITING ON YOU` with one table row per check. Nothing was rolled back in
either case; to roll back, the owner approves the rollback workflow separately.

## Host allow-list (the only accepted `base_url`)

`https://casino-uat-frontend.onrender.com`, or the same name with one lowercase alphanumeric suffix of up to 8 characters that Render adds
on a name clash (`casino-uat-frontend-ab12.onrender.com`). Exactly this pattern, nothing else: `^casino-uat-frontend(-[a-z0-9]{1,8})?\.onrender\.com$`.
Rejected: http, userinfo, port, path, query, fragment, uppercase, any other host, the backend service name, subdomains. If the owner
names the Render frontend service differently, the pattern in `casino/scripts/uat/uat-smoke.sh` (`HOST_PATTERN`) changes in a reviewed PR.
The input must also be plain printable ASCII (a trailing dot, a trailing newline, non-ASCII and a suffix longer than 8 characters are all rejected).

Optional exact pin (owner step, once the Render frontend service exists; nothing is blocked until then): set the repository variable
`UAT_FRONTEND_HOST` to the exact host, for example `casino-uat-frontend.onrender.com`. When it is set, the validated host must equal it exactly;
when it is empty or unset, the pattern alone applies.

## What the gate checks

| Check | Pass condition |
| --- | --- |
| Frontend liveness `/healthz` | HTTP 200, waits up to 120 s (wall-clock) for a cold start |
| SPA served | `/` is 200 and carries `casino-environment` = `uat` (the run-time marker, ADR-008 section 2) |
| Security headers on `/` and on `/v1/` | the seven edge headers present; nosniff, COOP `same-origin`, CSP with `object-src 'none'` and `frame-ancestors 'none'`, `X-Robots-Tag` noindex |
| Backend reachable | `GET /v1/lobby/games` is 200 JSON through the same-origin proxy, waits up to 300 s wall-clock (backend and Neon cold starts) |
| Auth enforced | `GET /v1/players/me` without a credential is 401 |
| Edge drops a foreign Origin | `GET /v1/lobby/games` with a foreign `Origin` is 403 at nginx |
| Actuator not exposed | `/actuator/health` through the frontend does not return health JSON |
| Rate limits | `POST /v1/auth/refresh` and `/logout` with no cookie return `RateLimit-Limit: 60` (ADR-008 section 4.4) |

Worst case is about 10 minutes (wake budgets are wall-clock, 15 s per request while waking, 20 s otherwise); the job limit is 20. Each check
streams to the job log and the step summary as it completes, so a timeout still shows the partial results. A row with `HTTP 000` also shows the
curl exit status (a number only). Do not run the smoke during a deploy: it uses its own concurrency group (`uat-smoke`) and is not serialised with
`uat-hosted-ops`, so a run during a rollout reads a half-deployed target and reports a false failure. Wait for the deploy to finish, then run it.

The two rate-limit calls draw one request each from the shared per-IP bucket (60 per minute). If the bucket is exhausted the row says so (429); re-run after the window.

Not covered (also printed in every report): register and login round trip (ADR-008 allows no synthetic smoke account, and per-IP login and
register limits are 5 and shared, so a round trip would lock testers out); `RateLimit-Limit` on login and register for the same reason;
the active Spring profile `uat` (not observable from outside, the deploy asserts it); deployed digest and revision (the owner reads the Render dashboard);
the backend direct URL (smoke needs the frontend URL only); probes P1 to P3 (workflow `UAT Probes`); authenticated journeys (Product QA).

## Optional probe P4 (never a gate)

`run_ip_probe = true` runs job `probe-p4` after the smoke job (even if the smoke failed, so the backend is awake and the calls do not overlap), marked
`continue-on-error`, so it never fails the run. It sends five `POST /v1/auth/refresh` calls with no
cookie (one baseline, four with a forged `X-Forwarded-For` from the documentation range 203.0.113.0/24) and requires `RateLimit-Remaining` to fall on
every call (ADR-008 section 4.5, P4). A window reset also looks like a failure: re-run once. A repeated same-bucket failure is a High limiter bypass (error annotation `P4 limiter bypass`) and UAT must not open.
A call that fails, or a baseline `RateLimit-Limit` other than 60, is reported as inconclusive (warning annotation), never as a bypass. Do not run P4
until the 60-per-minute limit from PR #107 is deployed.

First-deploy checklist: P4 must have run and passed, with its run id recorded, before UAT opens to testers. The run itself stays non-gating (the
workflow does not enforce it), so the owner checks the run id.
Five calls is the whole budget; do not loop it, the refresh bucket is shared by every tester.

P1, P2 and P3 run from GitHub-hosted runners in the separate workflow `UAT Probes` (next section). The manual procedure below remains the fallback when a runner run is inconclusive. It needs two networks (for example home and phone) and, for P1 and P2, the backend direct URL, from ADR-008 section 4.5, using only
`POST /v1/auth/refresh` with no cookie and reading `RateLimit-Remaining` (never login or register, whose buckets are 5 per minute and would lock real accounts):

```sh
curl -sS -D - -o /dev/null -X POST -H 'Origin: <frontend origin>' -H 'X-Casino-Client: web' -H 'Content-Length: 0' <url>/v1/auth/refresh | grep -i '^ratelimit'
```

P1 (direct URL, two networks): separate buckets, else STOP. P2 (direct URL, forged `X-Forwarded-For`): no new bucket, else High and UAT must not open.
P3 (frontend path, two networks): one shared bucket, else the open item in ADR-008 section 11. Keep the frontend-path calls few.

## When it fails

Read the failed rows. `HTTP 000` or 5xx after the wake budget: check the Render dashboard (free-tier suspension or overage is an accepted risk, #244). A header,
marker or limit row failing means the deployed artefact differs from the tested one: tell DevOps. Then decide rollback (owner approval only) or fix forward.
The window expiry or the kill switch (`UAT_ENABLED=false`) stops this workflow too, with a plain message.

## Tests

`bash casino/scripts/uat/uat-smoke.test.sh` runs offline with a stub `curl` (no network, no credential). The workflow's `plan` job runs it on every dispatch.
It is not yet in `casino-ci.yml` (that file is shared with the deploy PR; adding the line is a tracked board follow-up).
The tests assert, among others, that the workflow has no `environment:` key, that `dry_run` defaults to true and `run_ip_probe` to false, and that curl is only
called with an allow-list of flags.

## UAT Probes: P1 to P3 from GitHub-hosted runners (`.github/workflows/uat-probes.yml`)

Same pins as the smoke: dispatch only, no environment, no secret, read-only token, fail-closed guard in every job (main, `UAT_ENABLED`, `UAT_EXPIRES_ON`),
actions pinned by full SHA, `dry_run` default `true`, https and host allow-lists (frontend as above; backend `^casino-uat-backend(-[a-z0-9]{1,8})?\.onrender\.com$`,
optional exact pin in the repository variable `UAT_BACKEND_HOST`). Inputs: `base_url` (frontend), `backend_url` (backend direct URL), `dry_run`. It never rolls back.

| Job | What it does |
| --- | --- |
| `plan` | guard, validates both URLs, runs the offline tests, publishes a common start time 90 s ahead |
| `probe-a`, `probe-b` | two independent runners. Each reads its egress IP (https://api.ipify.org, `GITHUB_RUN_ID`-salted hash for comparison, masked to `a.b.c.x` in the log, never raw), waits for the start time, then makes 3 `POST /v1/auth/refresh` calls (no cookie) on the backend direct URL (P1) and 3 on the frontend path (P3) |
| `compare` | makes no request. P1: **fails only on a proven shared bucket**. P3: informational, never fails |
| `probe-p2` | after `compare`: 1 baseline and 4 calls with a forged `X-Forwarded-For` (203.0.113.0/24) on the backend direct URL. **Fails only on a proven bypass** (High, ADR-008 section 4.5). |

How P1 and P3 decide: both runners draw 3 each inside a window of at most 40 s. Total draws seen in the bucket (limit minus the lowest `RateLimit-Remaining`): 3 means separate buckets,
6 means one shared bucket. Anything else is INCONCLUSIVE.

What it can and cannot prove. It can prove a shared bucket (P1 fail) and a forged-header bypass (P2 fail) when the two runners have different egress IPs. It cannot prove
that two real customer networks get separate buckets in every case: runners sit in shared cloud ranges, and two jobs may leave through one egress IP. That, a failed or 429 call, a
window longer than 40 s, other traffic in the bucket or an unreadable egress IP are reported INCONCLUSIVE with a `::warning` annotation. **INCONCLUSIVE is not a pass**: re-run (new runners), or use the manual procedure above. A P1 pass
means two distinct cloud egress IPs got separate buckets, which is the property ADR-008 B relies on; it says nothing about the Render edge's view of a home or mobile network. P3 informs ADR-008 section 11 item 1 only. P2 does not
depend on the runner network. All probe calls draw on the shared refresh bucket (60 per minute): P1 and P3 use 6 each, P2 uses 5; do not loop the workflow.

Offline tests: `bash casino/scripts/uat/uat-probes.test.sh` (stub `curl`; also run in `casino-ci.yml`).
