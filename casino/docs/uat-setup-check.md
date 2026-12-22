# UAT setup check

Applies to `.github/workflows/uat-setup-check.yml` (ai-task-board#240, #317). Read-only: it changes nothing. It uses only the built-in read-only job token (`contents: read`); no secret, PAT or App.

## Run it

GitHub repo, Actions, UAT Setup Check, Run workflow (branch main). Open the run summary. It prints either
`DONE: the checked UAT settings are correct (see Not checked)`, or `WAITING ON YOU` with one table row per setting: setting, expected, actual, what to change.
A failing run means at least one row is wrong or the replies could not be read (`BLOCKED`, fails closed). A warning
(5 days or fewer left on `UAT_EXPIRES_ON`) is a row and a fixed `::warning::UAT window ends soon` line, but does not fail the run.

On `BLOCKED`: nothing for you to clear. Re-run once; if it repeats, DevOps looks. The report shows the HTTP status or first line of the error as the cause. If the built-in token cannot read the environments endpoint, the first run is `BLOCKED` and the owner decides about `actions: read`.

Renewal is pull-based: when the check warns or reports an expired date, set a later `UAT_EXPIRES_ON` (dated board issue #327 is the backup reminder).

## What it checks

Environment `uat-release` exists; the only required reviewer is `gnovoab` (id 6390215); administrators cannot bypass;
Prevent self-review is off (until the agent dispatch identity #276 exists); deployment branches are
`protected_branches`; `UAT_ENABLED` is exactly `true` (otherwise a failing row); `UAT_EXPIRES_ON` is a real
`YYYY-MM-DD` UTC date, not past, not after the backstop 2027-01-31, with the days remaining printed; no repository rulesets.

`protected_branches` is an accepted setting, reported every run: equivalent to main only, and only while main is protected;
branch protection details are not checked. Also not checked: branch protection details (strict, enforce_admins, required
checks), secrets, rulesets bypass details, environment-scoped variables (would override for the publish job), and main being the only protected branch (a scope extension awaiting an owner decision). The report also always prints the accepted setting prevent self-review = off until #276 exists, and the run's ref and sha (printed only, not enforced).

Both variables must be set as repository variables only, never as environment-scoped variables.

## Limits

It is not a prerequisite of the `uat-release` publish job. It reads only what the public API shows without a credential,
so it cannot read variable values directly; it sees them through the workflow's `vars` context.

The run summary is public in this public repository (kill-switch state and end date).

A caller (W2) must not pass `secrets: inherit` and must not use `always()` or `!cancelled()` on the `needs`.
