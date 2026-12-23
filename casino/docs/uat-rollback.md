# UAT rollback

Applies to `.github/workflows/uat-rollback.yml` (ai-task-board#240 step 3, #317; ADR-008 s6 and s7.3; multi-service catalogue #438/#435). It puts the hosted UAT back on an EARLIER attested digest set: the two-image baseline (backend, frontend) or all four catalogue images (adding football engine and football sportsbook). It never builds, never selects by tag, and never touches the database. It reuses `casino/scripts/uat/uat-deploy.sh` (guard, attestation and revision binding, hook check, Render trigger) and the shared `uat-release.sh` service catalogue.

## When

A failed smoke rolls back only after the owner approves (#240 decision 2, ADR-008 s6); nothing rolls back automatically. The owner dispatches the workflow, then approves the `rollback` job on environment `uat`. Reject a deploy that is still waiting for approval before dispatching a rollback (one serialized group, `uat-hosted-ops`, never cancelled).

## Run it

Actions, UAT Rollback, Run workflow, branch `main`. Choose ONE way to name the target (giving both is refused):

- `from_deploy_run_id`: the run number of an earlier UAT Deploy. Its `uat-deploy-record` artifact (kept 90 days) must be complete: kind `uat-deploy-record`, status `triggered`, not a dry run, run id equal to the input. A four-image record supplies all four digests; a two-image record supplies only the two-image target. The record only supplies the digests; they are then proven from the attestations like any other input. **A two-image record is never silently used for a four-image deployment**: to roll back a four-image deployment give all four explicit digests (mixing `from_deploy_run_id` with digests is refused).
- `backend_digest` and `frontend_digest` (required together): explicit `sha256:<64 hex>` digests, for example from the `uat-release` run summary.
- `football_engine_digest` and `football_sportsbook_digest` (optional): explicit four-image target; give both or neither, distinct from each other and the base pair.

`dry_run` (default true) is read-only: no environment, no secret, no Render. It checks the kill switch, window and `main`, selects the target, verifies every active attestation (signer workflow `uat-release.yml`, source ref `refs/heads/main`, no self-hosted runners, exact `buildSignerURI`), binds digest, revision and release run (F5, all active images must agree), cross-checks the release manifest (schema `1.0` or `2.0`, every active digest), prints the plan and uploads `uat-rollback-plan` (7 days). `dry_run=false` repeats all checks after the owner's approval in a step that holds no hook secret; a second step (guard, hooks check, triggers) holds only the hook secrets. Record: `uat-rollback-record` (90 days), kind `uat-rollback-record`, with per-service Render deploy ids (`backend_deploy_id`, `frontend_deploy_id`, `football_engine_deploy_id`, `football_sportsbook_deploy_id`; absent images are null).

## Choosing the target (smoke linkage is not built yet)

ADR-008 s6 says the target is the last deploy whose smoke passed. `uat-smoke` writes no record yet, so the workflow cannot find that deploy by itself: the owner picks it, from the run history (the deploy run whose smoke passed) as `from_deploy_run_id`, or as explicit digests. Linking smoke results to the deploy record (the record's `smoke` and `rollback_target` fields stay null today) is a board follow-up. The workflow does not check that the target differs from what is deployed now.

## Order and why

Frontend, then football sportsbook, football engine, then backend: the reverse of deploy (backend, football engine, football sportsbook, frontend; the two-image path is frontend then backend). Rolling back the set passes through the same intermediate combinations a deploy does, so no new combination is created. Under the expand/contract rule (s6) the older release must run on the current schema.

## Limit: the database is not rolled back

Flyway is forward-only; a rollback never reverts the schema (ADR-008 s6, provisional until the owner confirms it, open item 3). If the target backend cannot start on the current schema, rollback is not available: stop and the owner decides. Nothing here runs a migration or touches Neon.

## Statuses

`verified` (dry run), `triggered` (all active requests accepted), `partial` (a later request failed after at least one accepted: earlier ids recorded, failed/untriggered ids null; run again with the same target), `frontend-unconfirmed` (the first frontend request was sent and its outcome is unknown, all deploy ids null: check the Render dashboard before re-running). A missing hook writes no record (nothing was sent). A trigger is not a finished deploy: the owner reads the digests on the Render dashboard and smoke decides.

## Owner prerequisites

Same as `uat-deploy` (`docs/uat-deploy.md`): environment `uat` with the hook secrets for the active images (`UAT_RENDER_BACKEND_HOOK`, `UAT_RENDER_FRONTEND_HOOK`, and `UAT_RENDER_FOOTBALL_ENGINE_HOOK`, `UAT_RENDER_FOOTBALL_SPORTSBOOK_HOOK` for a four-image set), repository variables `UAT_ENABLED` and `UAT_EXPIRES_ON`. Nothing is needed to merge.

## Limits (evidence)

Unavailable until the first real run: the exact `gh attestation verify --format json` fields, the `docker buildx imagetools inspect` shape, Render accepting `imgURL` with a digest and its deploy-id response shape, `gh run download` of a previous run's artifact with the read-only token, and anonymous read of the public GHCR images. The workflow has never run.
