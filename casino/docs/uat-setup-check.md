# UAT setup check

Applies to `.github/workflows/uat-setup-check.yml` (ai-task-board#240, #317). Read-only: it changes nothing and needs no secret.

## Run it

GitHub repo, Actions, UAT Setup Check, Run workflow (branch main). Open the run summary. It prints either
`DONE: UAT setup is correct`, or `WAITING ON YOU` with one table row per setting: setting, expected, actual, what to change.
A failing run means at least one row is wrong or the replies could not be read (`BLOCKED`, fails closed). A warning
(5 days or fewer left on `UAT_EXPIRES_ON`) is a row but does not fail the run.

## What it checks

Environment `uat-release` exists; the only required reviewer is `gnovoab` (id 6390215); administrators cannot bypass;
Prevent self-review is off (until the agent dispatch identity #276 exists); deployment branches are
`protected_branches`; `UAT_ENABLED` is `true` (otherwise it reports the kill switch); `UAT_EXPIRES_ON` is a real
`YYYY-MM-DD` UTC date, not past, not after the backstop 2027-01-31, with the days remaining printed; no repository rulesets.

`protected_branches` is an accepted setting, reported every run: equivalent to main only only while main is protected;
branch protection details are not checked. Also not checked: branch protection details (strict, enforce_admins, required
checks), secrets, rulesets bypass details.

## Limits

It is not a prerequisite of the `uat-release` publish job. It reads only what the public API shows without a credential,
so it cannot read variable values directly; it sees them through the workflow's `vars` context.
