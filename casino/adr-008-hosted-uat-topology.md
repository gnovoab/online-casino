# ADR-008: Hosted UAT Topology, Trust Boundaries, Client-IP Contract, Expand/Contract Rule, Expiry and Teardown

- **Status:** Proposed (pending Code Owner sign-off). The decisions recorded here were made by the Code Owner on 21 December 2026 (sources in §9); this ADR records them, it does not make new ones. §11 item 2 (`uat-release` environment) was **resolved by owner decision on 22 December 2026** (§7.1.1); synthetic journey accounts were **approved by owner decision on 23 December 2026** (§7.5); adding `slot-engine` was **approved by owner decision on 23 December 2026** (D1 to D4, §12.1; the design in §12 is proposed and not built); the items still **OPEN** are listed in §11 and §12.12 for the Code Owner. Items marked "design revision 2 input" come from the DevOps / CI-CD design revision 2 on #240 and its approvals (§9), not from a separate owner decision.
- **Date:** 21 December 2026, last amended 23 December 2026.
- **Changelog:** 23 December 2026: new §12, Slots in hosted UAT (owner decisions D1 to D4); open owner items are in §12.12. 23 December 2026: new §7.5 synthetic journey accounts (owner decision); §11 item 4 (weekly schedule) opened. 22 December 2026: §11 item 2 resolved (§7.1.1); setup-check wording corrected (Security L7); R3 agent dispatch (§6); new §7.4 API provisioning (directive recorded on #240 comment 7970850587); revisions 1 to 3 per the Security Reviewer and Code Reviewer findings on online-casino PR #134.
- **Author Role:** Software Architect (`agents/02-design/architect.md`), with the DevOps / CI-CD design revision 2 (`agents/03-build/devops-cicd.md`) as input
- **Work Item:** [ai-task-board#279](https://github.com/gnovoab/ai-task-board/issues/279) (design: [#240](https://github.com/gnovoab/ai-task-board/issues/240))
- **Supersedes / Extends:** Extends `ADR-005` in [`architecture-phase-1.md`](architecture-phase-1.md) (same-site cookie constraint, Slice 1.4 edge controls). Supersedes nothing. §12.3 proposes a UAT-only waiver of `TM-M1` in [`adr-006-wallet-game-contract.md`](adr-006-wallet-game-contract.md); the owner has not confirmed it (§12.12, S8).
- **Scope:** Hosted UAT only (free-tier Render + Neon, synthetic data, play money, single instance, owner-invited testers). Not a production architecture.

Evidence labels follow `docs/metrics.md` in the framework repository: **Verified** (checked in this repository or by a test), **Proxy** (indirect evidence, or design not yet built), **Unavailable** (cannot be known until Render/Neon exist or a hosted probe runs). Statements about Render or Neon behaviour are Proxy or Unavailable until the first hosted deploy.

---

## 1. Context and Problem

UAT needs the casino frontend and backend on public free-tier hosting for a short, owner-controlled window, built from the same artefacts that passed CI. Four forces shape the topology:

1. **Same-site cookies (ADR-005).** The refresh cookie `__Secure-casino_rt` is host-only and `SameSite=Strict`. Frontend and API must be same-origin or share one registrable domain. `onrender.com` is on the Public Suffix List, so two `*.onrender.com` services are different sites; a cross-service setup breaks refresh and logout. (Proxy: taken from the public list at <https://publicsuffix.org/list/public_suffix_list.dat>, not checked in this repository.)
2. **Same artefact.** The promoted frontend must be the tested artefact, by digest (not waivable, #240). The UAT marker (`casino-environment=uat`) and the security headers must therefore be added at run time, not by a rebuild.
3. **Edge controls (ADR-005 Slice 1.4).** CSP without `unsafe-inline`/`unsafe-eval`, HSTS, COOP and the other headers in #269 must be set at the edge, once.
4. **Client IP.** `RateLimitFilter` keys per-IP limits on `request.getRemoteAddr()` after Tomcat RemoteIp resolution. Any proxy between the browser and the backend changes what the backend sees.

## 2. Decision

**Topology (a)** (§12 proposes a third service, `slot-engine`; not built): two Render web services, each running one container image from GHCR, deployed by digest.

- **Frontend service:** an nginx container (base image pinned by digest, owner decision; the node build stage is digest-pinned too, design revision 2 input) serves the built SPA and proxies `/v1/` only, same-origin, to the backend's public HTTPS URL. nginx sets every security header from one shared snippet, and rewrites `index.html` once at container start to inject the marker (allowlist `{uat, empty}`, fail closed on any other value or marker count). nginx verifies the backend TLS certificate and host (#269).
- **Backend service:** the Spring Boot image running the `uat` profile (`SPRING_PROFILES_ACTIVE=uat`, `UatStartupValidator`).
- **Database:** one Neon project (direct endpoint, not the pooler).
- **Region:** Frankfurt for Render and Neon if the free tier offers it; otherwise reported to the owner. (Unavailable until the accounts exist.)
- **Backend direct URL:** the backend's own `*.onrender.com` URL stays publicly reachable. This is an owner-accepted risk (#244), compensated by auth, rate limits, CORS pinned to the frontend origin and synthetic data only.

```mermaid
flowchart LR
  B[Browser] -->|HTTPS| RE1[Render edge]
  RE1 --> N[nginx frontend container]
  N -->|"/v1/ only, TLS verified"| RE2[Render edge]
  RE2 --> J[Spring Boot backend, uat profile]
  T[Direct caller: smoke, Product QA, anyone] -->|HTTPS| RE2
  J --> DB[(Neon, direct endpoint)]
```

## 3. Alternatives Considered

| Option | Why rejected |
| --- | --- |
| **(b) Render static site** with a rewrite of `/v1/*` to the backend | Built from source by Render, so the served artefact is not the tested digest; the marker needs a rebuild. Rewrite to an external URL with cookie pass-through, and header control, were unverified on Render. No fail-closed start check is possible. |
| **(c) Backend serves the SPA, or a backend edge filter sets headers and marker** | Couples the two release units: every frontend change rebuilds the backend image, and edge concerns move into application code on UAT-owned paths. The owner chose no backend change for UAT edge work. |
| **(d) One Render service running nginx and the JVM** | Two processes in one container need a supervisor and share one free-tier instance; one failure domain; one digest for two artefacts, so a frontend-only rollback is impossible; health checks cover only one process. |

(a) is the smallest option that keeps same-origin cookies, same-digest promotion and one place for edge controls.

## 4. Trust Boundaries and the Client-IP Contract

This section records owner decision **B** (21 December 2026) and is **superseded by the edge hop (A) when [#277](https://github.com/gnovoab/ai-task-board/issues/277) lands**.

### 4.1 The two paths

- **Direct path:** client → Render edge → backend.
- **Frontend path:** client → Render edge → nginx → backend public URL → Render edge → backend.

### 4.2 What the backend trusts (Verified in `application.yml`)

- `server.forward-headers-strategy: native`, so Tomcat `RemoteIpValve` resolves the client address.
- `server.tomcat.remoteip.internal-proxies` is the RFC 1918 ranges only (`10/8`, `172.16/12`, `192.168/16`). Forwarding headers are trusted only when the immediate peer matches. `RateLimitFilter` never reads `X-Forwarded-For` itself.
- **Rule:** this regex is not widened without a Security Reviewer sign-off and an owner decision.

### 4.3 What each path resolves to

| Path | Client IP seen by the backend | Label |
| --- | --- | --- |
| Direct | The real caller IP, if the Render edge peer is inside `internal-proxies` | Proxy until probe P1/P2 |
| Frontend | nginx's Render egress IP, for every browser user | Proxy until probe P3/P4 |

- nginx sends **no** client `X-Forwarded-For` and no `X-Real-IP`: it clears both and creates neither. The Render edge in front of the backend therefore sees only nginx egress.
- Render egress IPs may be shared beyond our nginx (other Render tenants). Traffic from them shares the same bucket. (Unavailable.)
- **Consequence:** on the frontend path the per-IP limits are in effect **global per route** for all testers. Account and player limits are identity-keyed and identical on both paths.

### 4.4 Pinned UAT limit values

| Route / key | UAT limit (per 60 s window) | Keyed by |
| --- | --- | --- |
| `POST /v1/auth/login` | 5 | IP |
| `POST /v1/auth/login` | 5 | account |
| `POST /v1/auth/register` | 5 | IP |
| `POST /v1/auth/refresh` | **60** (default 20, `application.yml`) | IP |
| `POST /v1/auth/logout` | **60** (default 20, `application.yml`) | IP |
| Wallet deposits/withdrawals | 30 | player |
| `POST /v1/players/me/self-exclusions` | 5 | player |

Only refresh and logout are raised, in `application-uat.yml` (owner decision of 21 December 2026, §9); login, register and the per-account limit are unchanged. `AC-NFR-1` lists no refresh or logout limit, so 20 is the `application.yml` default, not a spec value. The config change is the separate PR tracked by [#282](https://github.com/gnovoab/ai-task-board/issues/282); at this ADR's base commit (`21c424f`) `application-uat.yml` still inherits 20 from `application.yml`. The per-IP JWKS limit (`GET /.well-known/jwks.json`, 120 per minute, `RateLimitFilter.JWKS_LIMIT_PER_MINUTE`) is unchanged and is not on the nginx `/v1/` path, so it is reached on the direct path only. The smoke job asserts that `RateLimit-Limit` on each limited route equals this table. Until #281 lands, per-IP values are never raised through environment settings (a process rule, not enforced today). `casino.rate-limit.enabled` must be true (validator enforcement is #281).

### 4.5 Client-IP probe: pass conditions written before the first hosted deploy

Run at the first hosted deploy, from two networks (owner home connection and owner phone), using `POST /v1/auth/refresh` with **no cookie** (the per-IP limit is check step 1 of ADR-005, so no session is touched) and reading `RateLimit-Remaining`. Keep the frontend-path calls few, since they draw on the shared bucket.

| Probe | Pass condition | On failure |
| --- | --- | --- |
| **P1** direct URL, two networks | Separate buckets (each `Remaining` falls independently) | One shared bucket means the premise of B is false: **STOP**, back to the owner |
| **P2** direct URL, forged `X-Forwarded-For` | No new bucket per forged value | **High** limiter bypass: UAT must not open (source: Security Reviewer B verdict, probe C2, §9) |
| **P3** frontend path, two networks | One shared bucket, as modelled | **OPEN** (§11, item 1): separate buckets are not decided here; report to the owner |
| **P4** frontend path, forged `X-Forwarded-For` | No new bucket per forged value | **High** limiter bypass: UAT must not open (source: Security Reviewer B verdict, probe C2, §9) |

The P2/P4 stop rule is the Security Reviewer's severity and recommendation in the B verdict ([comment 7922149608](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922149608)); it is not presented as an owner pin.

### 4.6 What (A) will add (#277, mandatory before any public exposure)

nginx sets `X-Casino-Client-Ip` and a shared-secret `X-Casino-Edge`; a uat-only backend filter ordered **before** `RateLimitFilter` trusts the client IP only when the secret matches. Mandatory triggers: the URL is published or listed, or the banner/noindex/robots is removed; real personal data or a real-money flow; any non-UAT environment; more than one instance; testers outside the owner-invited group (public exposure = any user who is not a named UAT tester, or any non-synthetic data). No client-IP backend change is made under B.

## 5. Edge Controls (ADR-005 Slice 1.4)

nginx is the edge for the frontend path. One headers snippet is included on every location with `always`; backend duplicates are hidden with `proxy_hide_header`, except `Cache-Control` on `/v1/`, which passes through. Header set and acceptance criteria are in #269 (CSP with `connect-src 'self'`, `object-src 'none'`, `base-uri 'none'`, `frame-ancestors 'none'`, `form-action 'self'`; HSTS; `Cross-Origin-Opener-Policy: same-origin`; nosniff; Referrer-Policy; Permissions-Policy; `X-Robots-Tag: noindex`). The backend's own headers cover the direct path. The served `index.html` is the one controlled difference from the attested image (Proxy).

## 6. Promotion, Attestation, Ledger and Rollback

- **Build once, promote by digest:** `uat-release` (main only) builds both images, pushes to public GHCR by digest, scans the digest and publishes a build-provenance attestation (public attestation record accepted by the owner). Deploy and rollback verify the attestation before use (#240 Sec-H3).
- **Deploy ledger:** a manifest published as a prerelease asset plus GitHub Deployment records are the durable audit trail. The rollback target is the last deploy whose smoke passed; rollback runs in the reverse of the deploy order.
- **Manifest as built today:** the step 2 workflow keeps the manifest as a workflow artifact with 90-day retention (`uat-release.yml` lines 250-251), not as a prerelease asset.
- **Backend digest proof:** the owner reads the digest on the Render dashboard after each deploy. No backend change. (Proxy.)
- **Failed smoke:** rollback runs **only after owner approval**; nothing rolls back automatically.
- **Expand/contract rule (Flyway):** while release N-1 is the rollback target, migrations are additive only: new columns nullable or with a default; drops, renames and new `NOT NULL` constraints wait for a later release. `ignoreMigrationPatterns("*:future")` is pinned explicitly (#278) so N-1 can start on a schema that has newer migrations.
- **Step 3 binding conditions (deploy and rollback):** carried from the step 2 Security Reviewer verdict (F4, F5, §9); not yet built, and the step 3 PR is not complete until each is met and tested, except the dispatch-identity condition, which gates the first agent-dispatched deploy:
  - **Deploy by digest only (F4).** Deploy and rollback reference `image@sha256:<digest>`, never a tag. The `:<sha>` tag is a convenience pointer and tags are mutable, so a tag is never the source of truth.
  - **Verify the attestation before use (F4).** `gh attestation verify oci://<image>@<digest>` with `--signer-workflow gnovoab/online-casino/.github/workflows/uat-release.yml`, `--source-ref refs/heads/main`, `--deny-self-hosted-runners` and an exact match on the certificate's `buildSignerURI` (`https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main`); any failure stops the job.
  - **Bind digest, revision and run (F5).** Read `org.opencontainers.image.revision` from the image config under the attested digest (the pushed digest is an OCI index: read the platform manifest's config, not the index), and take the release run id from the verified attestation (the signing certificate's run-invocation URI or the provenance `invocationId`), never from the manifest; require both to equal the manifest's values. The backend image carries no run-id label (only `revision` and `source`, `uat-release.sh` line 103); the frontend also bakes `RELEASE_RUN_ID` in as a build argument. The provenance source commit is the workflow commit (`github.sha`), not the built `git_sha`, so the `revision` label is the field that carries the built sha. The manifest is an index, not a trust root: it points at digests, it does not vouch for them.
  - **Agent dispatch under the owner login (R3).** Owner decision R3 of 22 December 2026 ([#240 comment 7964477064](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7964477064)) lets agents dispatch `uat-release`, `uat-deploy`, `uat-smoke` and `uat-rollback` and read their runs and logs under the owner's GitHub login, with no other `gh` write permission. The owner approves every environment gate in the browser; agents never approve and never use the owner's approval. R3 supersedes the earlier condition that the #276 identity exist before the first agent-dispatched deploy (online-casino PRs [#121](https://github.com/gnovoab/online-casino/pull/121) and [#122](https://github.com/gnovoab/online-casino/pull/122)). Its conditions are as recorded on #240: guard allow entries limited to the exact dispatch and read forms (prepared by DevOps, reviewed by Security, applied by the owner); approval, run deletion, rerun, cancel, secret and variable writes stay denied; until the entries are applied the owner dispatches by clicking. #276 stays open as the technical-control path. The owner directive of 22 December 2026 adds one workflow, `uat-provision` (§7.4), to be dispatched by `devops-cicd` only. The directive is recorded on ai-task-board [#240 comment 7970850587](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7970850587): keys on `uat-provision`, the owner stays required reviewer on every `uat-*` environment, forced rotation needs its own separate recorded decision. `devops-cicd` may dispatch `uat-provision` once the guard allow entries are applied; real runs also need the Principal Developer follow-up items listed in the PR #135 and PR #136 comments.
    - **Scope.** `uat-seed-reset` (environment `uat-data`) is not covered and stays owner-dispatched. `uat-setup-check` is not named in the R3 record (owner to confirm).
    - **This is a process rule, not a technical control.** Agent sessions authenticate with the owner credential, so GitHub cannot tell an agent's dispatch or approval from the owner's. The Bash guard's dispatch gate (pinned forms, `devops-cicd` only; proposed, not yet applied) and the runtime denies for the `pending_deployments` POST, run approval and API dispatch ([#330](https://github.com/gnovoab/ai-task-board/issues/330)) are partial limits that can be bypassed, not an enforcement boundary. See §7.1.1.
- **Rollback limit (PROVISIONAL, §11 item 3):** a rollback never reverts the schema. If N-1 cannot run against the current schema, rollback is not available and the owner decides. This wording is derived from the expand/contract rule, not an explicit owner decision; the owner confirms it at sign-off.

## 7. Environments, Approvals, Expiry and Teardown

### 7.1 Guarded jobs and who approves

Six `workflow_dispatch` jobs: `uat-release`, `uat-deploy`, `uat-smoke`, `uat-rollback`, `uat-seed-reset`, and `uat-provision` (§7.4). Hosted operations run only through these jobs (agents hold no Render or Neon key; the two account keys live only in environment `uat-provision` for the window in §7.4).

- Protected GitHub environments `uat` (deploy, rollback), `uat-data` (seed/reset) and `uat-provision` (provisioning, §7.4): the owner is the required reviewer, admin bypass off, `main` only; prevent-self-review on for `uat` and `uat-data` once the separate agent dispatch identity exists (#276; proposed, owner decision pending, §7.1.1), never on `uat-provision`. Smoke runs outside the protected environments. The first `uat-release` publish job (`push`) runs in its own protected environment `uat-release`; `scan`, `attest` and `tag-and-manifest` depend on it, so no publish write happens before the owner approves. The default dry run uses no environment and pushes and attests nothing; it only uploads a manifest artifact kept 7 days (§7.1.1, owner decision of 22 December 2026).
- One shared concurrency group across deploy, rollback and seed/reset, with cancel-in-progress off (design revision 2 input).
- **Agents may dispatch; agents never approve.** The agent identity (#276) gets only Actions read/write and Contents read: it cannot change variables, secrets or environment protection (permissions: design revision 2 input; identity: owner decision, #276). A settings identity with Administration write was considered and **rejected** (owner decision of 22 December 2026): Administration write cannot be scoped to environments and also covers branch protection, rulesets, collaborators and repository deletion. #276 stays limited to Actions read/write and Contents read.

### 7.1.1 The `uat-release` environment (owner decision of 22 December 2026, resolves §11 item 2)

Configured settings (Verified by read-only API on 22 December 2026):

| Setting | Value |
| --- | --- |
| Secrets | none (the publish jobs use only the built-in token) |
| Required reviewer | the owner (`gnovoab`, user id 6390215), the only reviewer |
| Prevent self-review | **off**: the owner dispatches the run and approves it; on would block the owner's own runs |
| Admin bypass | **off** |
| Deployment branches | `protected_branches` |

- **`protected_branches` is accepted for UAT while `main` is protected.** It is equivalent to "`main` only" only while `main` is the ONLY protected branch (true on 22 December 2026; not checked by the setup check). Protecting another branch would widen it silently. The setup check below reports the rule as the accepted setting `protected_branches` on every run, but it does not read the list of protected branches, so it cannot detect that widening. Confirming that `main` is the only protected branch is proposed as W1b ([#331](https://github.com/gnovoab/ai-task-board/issues/331); proposed, not started) and awaits the owner go-ahead. Only repository admins (today the owner alone) can protect a branch. A run dispatched from another protected branch executes that branch's own copy of the workflow and script, so the `GITHUB_REF == refs/heads/main` guard is not an independent control there. The remaining controls are the owner's approval (only if that copy still declares `environment: uat-release`) and, at step 3, F4's `--source-ref refs/heads/main` plus `--signer-workflow` (§6). Whether branches targeted only by a ruleset count as protected for this rule is Unavailable; the setup check reads the repository rulesets and reports any ruleset as a failing row (expected: none), but it does not list ruleset targets or bypass details.
- **Prevent self-review per environment (R3):** it stays **off** on `uat-release`, `uat`, `uat-data` and `uat-provision`. The owner is the sole required reviewer and approves runs that agents dispatched under the same login; turning it on would block the only reviewer. It is switched **on** for `uat` and `uat-data` only when the #276 identity replaces the owner login for agent dispatch. `uat-provision` keeps it **off** for its whole life: its keys are revoked before #276 lands (§7.4), so it is never switched on there. The dispatch identity is never an approver.
- **When "agents never approve" becomes a technical control.** Only when both hold: (a) agent sessions authenticate solely as the #276 identity and hold no owner credential able to approve environments, and (b) prevent-self-review is on for `uat` and `uat-data`. Prevent-self-review alone does not do it: while agents act under the owner credential, an approval by an agent is an approval by the owner account. Until (a) and (b) hold, "agents never approve" is a process rule (§6) backed by a partial, bypassable runtime limit (the guard's dispatch gate and the [#330](https://github.com/gnovoab/ai-task-board/issues/330) denies).
- **Owner-initiated rollback or seed-reset once prevent-self-review is on (open, for the #276 proposal).** The #276 proposal must state how such a run is approved: for example, the identity dispatches and the owner approves, or the owner temporarily turns the setting off. This ADR does not decide it.
- **The environment is not a precondition for the workflow to run.** GitHub creates a missing environment on first use, unprotected. What blocks a run is the fail-closed guard: the repository variables `UAT_ENABLED` and `UAT_EXPIRES_ON` (repository variables, not environment variables) and the `refs/heads/main` check, re-run at the start of every publish job (§7.2). The environment adds the owner's approval before any write; it does not replace the guard. The workflow comment on the `push` job (`uat-release.yml` lines 108-109) states the related facts: approval before any write needs required reviewers on `uat-release`, and a missing environment is auto-created unprotected.
- **Credential-free setup check.** A read-only workflow, the credential-free setup check (W1, `uat-setup-check.yml`, [#324](https://github.com/gnovoab/ai-task-board/issues/324); built by DevOps / CI-CD in [online-casino PR #118](https://github.com/gnovoab/online-casino/pull/118)), uses only the built-in read-only job token and the `vars` context. It reads the `uat-release` environment (that it exists; the required reviewer is exactly the owner; admin bypass is off; the deployment branch policy, reported on every run as the accepted setting `protected_branches`; prevent self-review off, reported as an accepted setting; the check's wording ties this to #276, which the proposal above would no longer require for `uat-release`) and the repository rulesets (expected: none), plus the two repository variables `UAT_ENABLED` and `UAT_EXPIRES_ON` and the expiry window. It reports "correct" for the checked settings or exactly which checked setting differs; a reply it cannot read fails the run closed, never as correct. It reports a `UAT_EXPIRES_ON` later than the 2027-01-31 backstop as wrong (the guard itself does not cap the date). It does **not** read the list of protected branches, branch protection details, secrets or environment-scoped variables; every report lists these as "Not checked". The "Secrets: none" row of the table above is therefore not verified by the check. It holds no stored credential and changes nothing. Follow-ups to the check as built (wording and leftovers) are tracked in [#329](https://github.com/gnovoab/ai-task-board/issues/329).
- **First publish is not held for the check.** The first real publish runs on the settings above. Only for later publishes does the check become a prerequisite of the publish job (W2, [#325](https://github.com/gnovoab/ai-task-board/issues/325)), and that change needs Principal Developer sign-off.

### 7.2 Expiry and kill switch

- `UAT_EXPIRES_ON` gate: guarded jobs fail closed after the expiry date. The window is 14 days, renewable by the owner in writing, with a backstop of 2027-01-31 (owner decisions: #249 [comment 7895867908](https://github.com/gnovoab/ai-task-board/issues/249#issuecomment-7895867908) and #244; carried into design revision 2). The window runs 14 days from the first hosted deploy. `UAT_EXPIRES_ON` is a repository variable in `YYYY-MM-DD` form (UTC; a real calendar date, the guard rejects anything else), set on 22 December 2026, before any deploy, to the initial date `2027-01-05`; if the first deploy slips, the owner renews it.
- `UAT_ENABLED` kill switch: `false` stops every guarded job. Incident response (suspend the services) stays with the owner (#244).
- **Renewal is pull-based (owner decision of 22 December 2026).** The setup check (§7.1.1) will print the days remaining and warn at 5 days or fewer (the 5-day threshold is the DevOps design default). At 5 days or fewer the project coordinator raises an owner decision (renew to a date no later than the backstop, or let it expire). A dated board issue ([#327](https://github.com/gnovoab/ai-task-board/issues/327)) is the backup reminder. **No scheduled workflow** is added: the framework allows no scheduler or daemon. Only the owner changes the variables.

### 7.3 Teardown (owner)

The order matters:

1. Set `UAT_ENABLED=false` and cancel any queued, waiting and in-progress `uat-*` workflow runs ([#330](https://github.com/gnovoab/ai-task-board/issues/330)).
2. Delete the two Render services (three once §12 is deployed) and the Neon project (in the vendor consoles; the provisioning job never deletes, §7.4).
3. Delete the environments `uat`, `uat-data`, `uat-provision` (with their secrets) and `uat-release`; revoke any Neon or Render API key that still exists.
4. Keep or delete the GHCR packages. GHCR package and attestation teardown stays owner-only.
5. Delete the repository variables `UAT_ENABLED` and `UAT_EXPIRES_ON` last. A missing variable fails the guard closed (`window()`, `uat-release.sh` lines 21-26). Deleting the environments while the variables still allow runs would let a dispatch from `main` auto-create `uat-release` unprotected and publish without approval.

- The attestations are also recorded in the public Sigstore transparency log, which cannot be deleted.

The `uat` profile and `UatStartupValidator` stay in the code and are inert unless the profile is activated. The evidenced checklist is #244. Synthetic journey accounts (§7.5) are not removed separately: step 2 (deleting the Neon project) removes them.

### 7.4 API provisioning with account keys (owner directive of 22 December 2026, recorded on #240)

Agents create the two Render services and the Neon project by API, so the owner does not build them by hand. The `uat-provision` workflow (`.github/workflows/uat-provision.yml`, DevOps / CI-CD) implements this section. Vendor behaviour below is Proxy or Unavailable until the first run.

**Environment `uat-provision`** (created and protected before any secret is added; a dispatch to a missing environment auto-creates it unprotected, §7.1.1):

| Setting | Value |
| --- | --- |
| Secrets | `NEON_API_KEY` and `RENDER_API_KEY` only; never in `uat` or `uat-data`, never repository secrets |
| Required reviewer | the owner, the only reviewer |
| Prevent self-review | **off** (agents dispatch under the owner login, §6; never switched on, §7.1.1) |
| Admin bypass | **off** |
| Deployment branches | selected branch `main` only |

- **Settings read-back before the first secret.** Before the owner adds the first secret, an agent reads the `uat-provision` settings back by read-only API (required reviewer exactly the owner, admin bypass off, branch rule `main` only) and the owner checks that report. The setup check (§7.1.1) does not read `uat-provision` today; extending it to do so is a later follow-up (not built).
- **Named deviation: keys in `uat-provision`, not `uat`.** The directive as first paraphrased placed the two account keys on environment `uat`. This ADR holds them in a separate environment `uat-provision` so that no `uat` deploy, rollback or smoke path can read account-level keys. Resolved: keys held in `uat-provision`, per owner setup of 22 December 2026 (confirmed in the recorded directive).
- **No reviewer removal.** Security requirement; **confirmed by the owner directive** (the owner stays required reviewer on every `uat-*` environment). The owner is not removed as required reviewer from any `uat-*` environment, including overnight. Removing the owner as required reviewer on `uat-provision` would itself be a **High** finding (account keys with no gate).

**Owner steps (two, by hand).** (1) Before provisioning: paste the two account keys `NEON_API_KEY` and `RENDER_API_KEY` as secrets of `uat-provision`. (2) After provisioning: read the two deploy hook URLs from the Render dashboard and paste them as secrets of environment `uat`. The hooks are needed only for later redeploys through `uat-deploy`; provisioning itself is the first deploy. The built-in job token cannot write environment secrets (Proxy), so step 2 stays with the owner.

**Key scope.** Both keys are account-level (Proxy: a Render API key acts for every workspace of its user; a Neon personal key for every project of its account). Therefore both vendor accounts are UAT-only, with no card on file, so no paid resource can be created (Proxy: vendor claim, not tested). For Neon a project-scoped key is used if the plan offers one (Unavailable until the account exists).

**Job start, before any secret is read.** The first step of `uat-provision` runs the same fail-closed guard as every guarded job: `UAT_ENABLED`, `UAT_EXPIRES_ON` and `GITHUB_REF == refs/heads/main` (§7.1.1, §7.2). No step that reads a secret runs before it passes.

**Digest verification before any create or deploy (F4, F5).** Provisioning deploys a GHCR digest, so before it creates a service from, or deploys, any digest it runs the same checks as `uat-deploy` (§6): `gh attestation verify oci://<image>@<digest>` with `--signer-workflow gnovoab/online-casino/.github/workflows/uat-release.yml`, `--source-ref refs/heads/main`, `--deny-self-hosted-runners` and an exact match on the certificate's `buildSignerURI` (`https://github.com/gnovoab/online-casino/.github/workflows/uat-release.yml@refs/heads/main`); then the F5 binding of the `revision` label and the release run id to the manifest. Any failure stops the job before any create or deploy.

**Allowlisted calls.** The script sends only these and fails before sending anything else:
- Render: list owners; list and read services by name; create a free-plan Frankfurt web service from an existing image `ghcr.io/gnovoab/casino-*@sha256:<digest>`; set environment variables of `casino-uat-backend` and `casino-uat-frontend` **one key per call** (`PUT /services/{id}/env-vars/{key}`), only for a named allowlist of keys fixed in the script; trigger and read deploys of those two services.
- Neon: list and read projects; create project `casino-uat` in AWS Frankfurt; read its branches, endpoints, databases and roles; read the direct (non-pooler) connection details; read the role password through the connection URI; the script never calls the password reset.
- **NEVER:** any `DELETE`, including Neon project, branch and role delete; Render service suspend and resume; one-off jobs (`/jobs`); bulk env-var replace (the replace-all `PUT /services/{id}/env-vars`); reading env-var values; Render registry credentials and secret files; Neon `api_keys` and any API key create, list or revoke; billing, plan or payment; members, invitations, teams, organisation, project sharing or transfer; custom domains; any resource other than the three named above. Teardown stays with the owner (§7.3). §12.6 proposes amended wording for Slots; until the PR that implements it merges, this list applies unchanged.

**Controlled exception for secrets.** This replaces the go-live runbook rule that the owner generates the JWT key pair and pepper and pastes them and the DB password into Render by hand. Inside the provisioning step only, the JWT RSA key pair and the identity pepper are generated on the runner and the DB password is fetched from Neon. Each value is masked line by line (`::add-mask::` per line; a multi-line PEM is not masked as one value) and also in its JSON-escaped form (the PEM with `\n` escapes, as sent in a request body), sent straight to Render as an environment variable of `casino-uat-backend`, and never leaves the step: no output, artifact, summary, cache, log or file outside the step's temporary directory, which is deleted at step end. `JWT_PUBLIC_KEY_PEM` is the only non-secret value.
- **Idempotency never reads a value.** The secrets (JWT key pair, pepper, DB password) are written only when this run created `casino-uat-backend`, or when `force_rotate=true`; on any other run they are left untouched.
- **`force_rotate=true`** re-reads the DB credentials and never resets the DB password. It needs a recorded owner decision before dispatch, not only the gate click (a new key pair ends all sessions; a new pepper breaks existing identity hashes, acceptable on synthetic data only).
- **Workflow rules.** No `set -x` or other shell tracing; secrets reach `curl` by stdin or by a file in the step's temporary directory, never on the command line; response bodies of env-var and password calls are never printed (status code only); a `trap` deletes the temporary directory on failure as well as on success.

**Key lifetime.** The owner revokes both keys in the vendor consoles and deletes both secrets no later than the morning after the first provisioning run, and in any case by 5 January 2027 or the first public exposure (§4.6), whichever is earlier, and before #276 lands. Later deploys return to the deploy hooks (`uat-deploy`, §6). Re-provisioning needs new keys and a new owner decision.

**Authority.** The owner keeps every merge and every approval click; agents never approve. R3 stays as recorded (four workflows, §6). The extension of agent dispatch to `uat-provision`, for `devops-cicd` only and through the same reviewed guard change, rests on the owner directive of 22 December 2026 and is recorded on [#240 comment 7970850587](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7970850587): the two account keys are held on environment `uat-provision`, the owner stays required reviewer on every `uat-*` environment, and forced rotation needs its own separate recorded decision (`force_rotate=true` is not covered). `uat-setup-check` is not named in the record (owner to confirm). Real runs also need the Principal Developer follow-up items listed in the PR #135 and PR #136 comments. No delegated merge.

**Reviews.** Every PR that adds or changes the provisioning workflow or script: Code Reviewer, Principal Developer (Tier 2: secrets and deployment path) and Security Reviewer (frontier tier), on the same head SHA; the owner merges.

**Acceptance criteria for the provisioning workflow PR** (the Security Reviewer checks each):
- **S8 Inputs.** Every `workflow_dispatch` input is validated: digest `^sha256:[0-9a-f]{64}$`, run id numeric, `force_rotate` strictly `true` or `false`. Inputs reach scripts through `env:`; `${{ }}` is never interpolated in `run:`.
- **S9 No tag fallback.** If Render rejects `image@sha256:<digest>`, the job stops; it never falls back to a tag.
- **S10 Owner pin.** The Render owner (workspace) id is pinned after the owners lookup; a create under any other owner is refused.
- **S11 Concurrency.** `uat-provision` joins the shared concurrency group with deploy, rollback and seed-reset, cancel-in-progress off.
- **S12 Least privilege.** Minimal job permissions (no `id-token: write`, no `packages: write`, no `contents: write`); third-party actions pinned by SHA; GitHub-hosted runners only.
- **S13 Connection URL.** If the Neon connection URL embeds the password, the whole URL is treated as a secret; user and password as separate keys are preferred.
- **S14 Create body.** The Render create call carries no secret values in its `envVars` body.
- **S15 Partial failure.** If a run creates `casino-uat-backend` and fails before writing its secrets, a re-run does not write them (fail-safe). Recovery needs `force_rotate=true` and a recorded owner decision; the runbook documents this.

**Residual risks (stated; owner acceptance pending; not covered by the #240 directive record):**
- Shared owner login: an agent could in principle approve the `uat-provision` gate. "Agents never approve" is a process rule, not a technical control (§6, §7.1.1).
- Any workflow merged to `main` that declares `environment: uat-provision` can read both keys after one owner approval of its gate.
- While the keys exist, a bad change on `main` or a wrong call could act on the whole vendor account. The allowlist is in our code, not a vendor-side limit; UAT-only, card-free accounts and the short key lifetime bound the damage.
- Generated secrets pass through a GitHub-hosted runner, and log masking is GitHub's best-effort filter.
- Revocation by the morning is an owner action; nothing checks it (the setup check reads no secrets, §7.1.1).

### 7.5 Synthetic journey accounts (owner decision of 23 December 2026)

Owner decision, verbatim: "Approved: synthetic test accounts with example.invalid emails, created by automated UAT journey runs against casino-uat only, never production, containing no real personal data, left in place, at most about 10 registrations per run."

- **Smoke stays read-only.** `uat-smoke` still creates no account and changes no data (`docs/uat-smoke.md`). A separate journey workflow (not built; Product QA journeys) is the only place where synthetic accounts are created.
- **Data.** Emails use only the reserved `example.invalid` domain; names and other fields are generated and hold no real personal data.
- **Target.** `casino-uat` only, through the host allow-list used by the smoke; never production or any non-UAT environment (a non-UAT target is a §4.6 trigger).
- **Lifetime.** Accounts stay in place: no reset and no delete path. They are removed only by the owner's teardown (§7.3 step 2, Neon project delete).
- **Volume and pacing.** At most about 10 registrations per run, paced under the shared per-IP limits of §4.4 (register and login 5 per 60 s, shared by every tester on the frontend path, §4.3). The run stops on the first 429 and never retries it. One concurrency group, cancel-in-progress off; the run never overlaps a deploy, rollback or provisioning run.
- **Credentials.** No GitHub environment, no secret and no Render or Neon key in the workflow; the only credentials are the synthetic accounts it creates, kept in memory for the run.
- **Evidence.** One artifact per run, bound to the frontend and backend image digests under test; a run that cannot name both is reported as unbound, not as a pass. Evidence never contains request or response bodies, tokens or cookies.
- **Triggers.** Manual dispatch; `workflow_run` after a successful `uat-deploy`; weekly schedule (the schedule is OPEN, §11 item 4). Every job first runs the fail-closed guard: `refs/heads/main`, `UAT_ENABLED` exactly `true`, `UAT_EXPIRES_ON` a real, unexpired date (§7.2).
- **Neon role waiver and expiry.** Registrations write through the single DB role waived by [#245](https://github.com/gnovoab/ai-task-board/issues/245) (expires at the first hosted deploy, backstop 2027-01-31, renewal in writing: [comment 7918448094](https://github.com/gnovoab/ai-task-board/issues/245#issuecomment-7918448094)); they need no new privilege, and journey runs need that waiver in force or separate roles. By those terms the waiver has lapsed, because the first hosted deploy has happened; owner renewal is pending (§12.4, §12.12 S1). The guard stops every run after `UAT_EXPIRES_ON` (initially 5 January 2027); accounts created before then stay until teardown.
- **Authority.** Product QA evidence is never a merge gate. The workflow PR needs Code Reviewer and Security Reviewer on the same head SHA; the owner merges.

## 8. Consequences

**Positive:** same-origin cookies work as in ADR-005; the deployed bytes are the attested, scanned digests; edge controls live in one file; every publish, deploy, rollback, seed/reset and provisioning run needs the owner account's approval (under R3 agents dispatch under the same account and never approve, so this is not a technical separation until #276, §6 and §7.1.1; the exception is `uat-smoke`, which runs outside the protected environments; a `uat-release` publish waits for approval in the protected `uat-release` environment, §7.1.1); expiry and teardown are explicit.

**Negative, recorded debts:**

- No per-client limiting on the frontend path: one client can exhaust the login, register, refresh or logout bucket for every tester (owner-accepted R-UAT-RL1, #244; fixed by #277).
- `AC-NFR-1` per-IP limits are **not met** for browser traffic. (Evidence: Unavailable by design. Cite the accepted risk; it is not a pass.)
- UAT refresh and logout limits (60) differ from the default 20 in `application.yml` (`AC-NFR-1` sets no refresh or logout limit).
- Client IP in backend logs is nginx's egress IP on the frontend path.
- `UatStartupValidator` does not yet require rate limiting to be enabled or cap per-IP values (#281).
- The backend public URL is reachable without nginx (owner-accepted risk, #244); the direct path relies on the backend's own headers, CORS and auth.
- Free-tier cold starts and overage suspension make UAT best-effort (#244).

**Evidence status:**

| Claim | Label |
| --- | --- |
| Per-account and per-player limits are identity-keyed on both paths | Verified (code and tests) |
| `internal-proxies` is RFC 1918 only; `forward-headers-strategy: native` | Verified (`application.yml`) |
| Per-IP limits per client on the frontend path | Unavailable by design |
| Client IP the backend sees on each path | Unavailable until probes P1-P4 run |
| Render egress sharing, Render edge peer range, Frankfurt free tier, Neon direct-host format | Unavailable until the accounts exist |
| Served `index.html` differs from the attested image only in the marker | Proxy (container tests) |

**Reversibility:** high. Removing the hosted services and setting `UAT_ENABLED=false` returns the system to the pre-UAT state; the only code left is the inert `uat` profile.

## 9. Links (sources, not decisions)

- Design and decisions: [#240](https://github.com/gnovoab/ai-task-board/issues/240): topology decision [comment 7921733513](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7921733513), decision B [comment 7922063083](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922063083), B verdicts [7922149608](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922149608) and [7922151754](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922151754), design rev 2 reviews [Architect 7922176731](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922176731) and [Security 7922184200](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922184200) (source of the design revision 2 inputs: digest-pinned node stage, shared concurrency group, agent identity permissions), refresh and logout to 60 [comment 7922723411](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7922723411)
- Expiry window and backstop: [#249 comment 7895867908](https://github.com/gnovoab/ai-task-board/issues/249#issuecomment-7895867908), [#244](https://github.com/gnovoab/ai-task-board/issues/244)
- Step 2 release reviews: Security Reviewer F3 (dedicated `uat-release` environment) and F4/F5 (step 3 binding conditions) in [online-casino PR #112 comment 7929824984](https://github.com/gnovoab/online-casino/pull/112#issuecomment-7929824984); conditions before the first publish in [comment 7930189598](https://github.com/gnovoab/online-casino/pull/112#issuecomment-7930189598)
- `uat-release` environment, rejected settings identity, credential-free setup check, pull-based renewal: owner decision of 22 December 2026, decisions record on epic #240 [comment 7952612337](https://github.com/gnovoab/ai-task-board/issues/240#issuecomment-7952612337); setup check W1 [#324](https://github.com/gnovoab/ai-task-board/issues/324), check as publish prerequisite W2 [#325](https://github.com/gnovoab/ai-task-board/issues/325), this amendment W3 [#326](https://github.com/gnovoab/ai-task-board/issues/326), renewal reminder [#327](https://github.com/gnovoab/ai-task-board/issues/327); settings-identity note on #276 [comment 7952613676](https://github.com/gnovoab/ai-task-board/issues/276#issuecomment-7952613676)
- UAT refresh/logout config PR: [#282](https://github.com/gnovoab/ai-task-board/issues/282)
- Exposure record and accepted risks: [#244](https://github.com/gnovoab/ai-task-board/issues/244)
- Frontend image (headers, marker): [#269](https://github.com/gnovoab/ai-task-board/issues/269), [#270](https://github.com/gnovoab/ai-task-board/issues/270)
- Agent dispatch identity: [#276](https://github.com/gnovoab/ai-task-board/issues/276); edge hop (A): [#277](https://github.com/gnovoab/ai-task-board/issues/277); Flyway pin: [#278](https://github.com/gnovoab/ai-task-board/issues/278); this ADR: [#279](https://github.com/gnovoab/ai-task-board/issues/279); Low/Info follow-ups: [#280](https://github.com/gnovoab/ai-task-board/issues/280); validator gap: [#281](https://github.com/gnovoab/ai-task-board/issues/281)
- Slots decisions D1 to D4: [ai-task-board#428 comment 7993549153](https://github.com/gnovoab/ai-task-board/issues/428#issuecomment-7993549153); the design is §12
- Related ADRs: `ADR-006` in [`adr-006-wallet-game-contract.md`](adr-006-wallet-game-contract.md) (`TM-M1`, §12.3); `ADR-005` in [`architecture-phase-1.md`](architecture-phase-1.md); `AC-NFR-1` in [`specs/cross-cutting-nfr.md`](specs/cross-cutting-nfr.md)

## 10. Supersession

- Supersedes: none.
- Superseded by: none. §4 is superseded by the edge hop design when #277 lands. **#277 must amend this ADR's status or add a successor ADR**; it is not complete until one of the two is merged.

## 11. Open Items for the Code Owner

Items 1, 3 and 4 are **OPEN** and undecided. The open items for Slots are in §12.12. This ADR does not decide them; the Code Owner does, at or before sign-off. Item 2 is resolved.

1. **OPEN: probe P3 outcome.** If the frontend path shows separate buckets instead of one shared bucket (§4.5), no rule exists. The owner needs to choose one.
2. **RESOLVED by owner decision on 22 December 2026: `uat-release` environment.** The `uat-release` publish path is gated by its own protected environment `uat-release` (on the `push` job): no secrets, the owner as the only required reviewer, prevent self-review off, admin bypass off, deployment branches `protected_branches` (equivalent to `main` only while `main` is the ONLY protected branch; not checked by the setup check, proposed W1b [#331](https://github.com/gnovoab/ai-task-board/issues/331)). The environment is not what blocks a run; the fail-closed repository-variable guard is. A credential-free read-only setup check reports the checked settings and lists what it does not check, and renewal is pull-based. Details and record: §7.1.1, §7.2, §9.
3. **OPEN: rollback-limit wording.** "A rollback never reverts the schema; if N-1 cannot run on the current schema no rollback is possible and the owner decides" (§6) is derived from the expand/contract rule, not an explicit owner decision. It is PROVISIONAL until the owner confirms it at sign-off.
4. **OPEN: weekly journey schedule.** §7.5 lists a weekly schedule trigger, which the 23 December 2026 decision does not name. §7.2 says no scheduled workflow is added (the framework allows no scheduler or daemon). Until the owner decides, the journey workflow runs on manual dispatch and `workflow_run` only.

## 12. Slots in Hosted UAT (amendment of 23 December 2026)

**Status: Proposed. Nothing in this section is built or deployed.** Sections 1 to 11 describe the two-service UAT as it runs today and stay in force. Where this section changes one of them, the change applies only once the PR that implements it is merged. Work items: [#345](https://github.com/gnovoab/ai-task-board/issues/345) (design), [#428](https://github.com/gnovoab/ai-task-board/issues/428) (deploy prep).

### 12.1 What the Code Owner decided

On 23 December 2026 the owner answered "yes, approved" to the coordinator's recommendations D1 to D4. Board record: [ai-task-board#428 comment 7993549153](https://github.com/gnovoab/ai-task-board/issues/428#issuecomment-7993549153). The wording below is the coordinator's summary, not owner text.

| Id | Decision |
| --- | --- |
| **D1** | Add Slots to this ADR. This opens casino's internal wallet API on a public URL protected only by a service token, for UAT with synthetic data. |
| **D2** | One database role for the Slots database in UAT, extending the casino waiver [#245](https://github.com/gnovoab/ai-task-board/issues/245). |
| **D3** | Fix [#163](https://github.com/gnovoab/ai-task-board/issues/163) before the Slots wallet client is enabled. |
| **D4** | Build the spin screen. |

Merges and `uat-*` environment approvals stay with the owner. Everything else in this section is a design proposal for review; choices that need the owner are in §12.12, and nothing there is decided.

### 12.2 Problem and topology

`slot-engine` is a separate Spring Boot service with its own database. It verifies player tokens against casino's JWKS and moves money only through casino's `/v1/internal/wallets/**`. UAT has neither the service nor an open internal API: `application-uat.yml` sets `internal-services.enabled: false` and `UatStartupValidator` refuses to start with `true`.

**Proposal:** a third Render web service, `casino-uat-slot-engine` (free plan, Frankfurt, one instance, image by digest, auto deploy off, health check `/actuator/health`), and a second database, `slot_engine`, in the existing Neon project `casino-uat`.

```mermaid
flowchart LR
  B[Browser] -->|HTTPS| N[nginx frontend]
  N -->|"/v1/slots/"| S[slot-engine, uat profile]
  N -->|"other /v1/, except /v1/internal"| J[casino backend, uat profile]
  S -->|"JWKS; /v1/internal/wallets/** with service token, public URL"| J
  T[Any direct caller] -->|HTTPS| J
  T -->|HTTPS| S
  J --> D1[(Neon: neondb)]
  S --> D2[(Neon: slot_engine)]
```

| Alternative | Why not proposed |
| --- | --- |
| Render private network between the services | Free web services cannot receive private network traffic (Proxy: Render docs). Needs a paid plan; UAT accounts are card-free (§7.4). |
| Run slot-engine inside the casino container | One failure domain and one digest for two artefacts, as rejected in §3 (d). |
| Slots tables in the casino database | Rejected by ADR-SL-01 (`casino-games/slot-engine/architecture.md` §5). |
| A second Neon project for Slots | Better isolation and its own compute allowance, but the approved scope is the same project. Kept as the fallback if §12.4 isolation is refused. |

### 12.3 Trust boundaries: the internal wallet API becomes public (D1)

- **nginx denies it.** Locations for `/v1/internal` and `/v1/internal/` return 404 at the edge and never reach an upstream. nginx matches the normalised path but forwards the raw one, so tests must cover encoded letters, `%2F`, `..`, double slashes, `;` parameters and double encoding.
- **The edge deny is not a boundary.** The API stays reachable by anyone on the backend's direct `*.onrender.com` URL. There, only the application's own controls protect it.
- **Controls that already exist (Verified in code):** RS256 service token with issuer, audience `casino-wallet-internal`, `kid`, UUID `jti` and a lifetime limit; per-service rate limit and bulkhead; 8 KB body cap; `allowed-game-ids` limited to `classic-3reel`; wager cap 1,000.00 and payout cap 250,000.00.
- §4.2 is unchanged: neither service widens `internal-proxies`.

**UAT-only waiver of ADR-006 `TM-M1` (proposed; owner confirmation pending, S8).** ADR-006 requires public ingress to block `/v1/internal/**` completely, so that it is reachable only over a private service network, in every non-local environment. D1 accepts a public URL for UAT, but the question put to the owner did not name this rule. The internal API is not opened in UAT until the owner confirms the departure.

- **Waived:** only the private-network requirement, only for the backend's direct URL, only in `casino-uat`. The other `TM-M1` controls (rate limits, bulkhead, body cap) still apply.
- **Not waived:** the rule itself. ADR-006 stays as written for every other environment, and ADR-007 inherits it for refunds.
- **Compensating controls:** the nginx deny; the service token; the validator pins, lower limits and route allow-list below; synthetic data and play money; an owner-only suspend in the Render dashboard.
- **Ends at the earliest of:** teardown; `UAT_EXPIRES_ON` (backstop 2027-01-31); any §4.6 trigger; a private path between the services becoming available; the owner withdrawing it. When it ends, the internal API is closed.

**Route allow-list.** In `uat` the backend permits only the three routes Slots uses: `POST .../wagers`, `POST .../payouts` and `GET .../ledger-entries`, all under `/v1/internal/wallets/{playerId}`. Everything else under `/v1/internal/**`, including `refunds`, is denied even with a valid service token. Today the switch opens every internal route (Verified), so this is a code change. A negative test sends a valid token to `refunds` and to an unknown internal route and expects a denial with no wallet change.

**Validator change, not removal.** `UatStartupValidator` accepts `internal-services.enabled=true` only when all of these hold; a missing value refuses startup, and every other uat rule stays:

| Setting | Required in `uat` |
| --- | --- |
| Clients | exactly one, `slot-engine`; `require-configured-clients=true` |
| Keys | exactly one `kid`, with a non-blank key |
| Allowed games | exactly `classic-3reel` |
| Wager and payout caps | both present, at most 1,000.00 and 250,000.00. If absent, the code falls back to the global 10,000.00 and 1,000,000.00 (Verified) |
| Audience | exactly `casino-wallet-internal` |
| Token lifetime | at most 60 s (the base profile allows 300) |
| Clock skew | at most 30 s |
| Body cap | at most 8,192 bytes |
| Rate limits | wagers, payouts and lookups each at most the UAT limit below |

**UAT rate limits (proposed): 60 per minute per route, instead of 600.** Each is one bucket for the whole service, so all testers share it. A wager refused with 429 fails before any debit; a refused payout stays pending and is retried.

**On/off switch.** The setting lives in the committed `uat` profile, not in a Render variable. It stays `false` until the wallet-on release (§12.11, step 7); no earlier release opens the API, even if its validator would allow it. Closing it is a deploy or rollback by digest, with no account key needed, after the suspend step in §12.8.

**Residual risks** (for the Security Reviewer and exposure record [#244](https://github.com/gnovoab/ai-task-board/issues/244)):

- **Stolen Slots signing key.** The holder can debit or credit any UAT player whose id they know. At 60 per minute the ceiling is 60,000.00 debited and 15,000,000.00 credited per minute (at 600: ten times that); the counter is a fixed window, so a burst across its boundary can reach double. Each payout needs an earlier wager with the same reference and game. The money is play money.
- **Service-token replay.** `jti` is checked for shape only; no replay store was found. A captured token can be reused for its lifetime plus clock skew, limited by TLS and wallet idempotency.
- **Player-token replay.** Players send Slots the same access token casino accepts. A compromised slot-engine could replay a captured token against casino's player API until it expires (900 s, Verified in `application.yml`).
- **Unauthenticated load.** Requests with bad tokens are rejected before the per-service limiter, so no per-IP limit applies to them. The Slots direct URL is public too: only health is open and `/v1/slots/**` needs a player token, but its limit is per player, so unauthenticated calls have none.

**Containment if the key or slot-engine is compromised, in this order:**

1. The owner suspends `casino-uat-slot-engine`. This stops a compromised service and protects pending payouts (§12.8).
2. Close the API by deploying a wallet-off backend digest. Suspending Slots does not stop someone who holds the key, so if abuse is active the owner suspends `casino-uat-backend` at once, which takes UAT down.
3. Do not set `UAT_ENABLED=false` before that deploy finishes: it stops deploy and rollback too (§7.2).
4. Replace the Slots key pair (§12.6). The old public key is removed, not kept beside the new one.
5. Review the ledger for `classic-3reel` entries, then reopen with a reviewed release.

### 12.4 Database (D2)

- Same project and direct endpoint, separate database `slot_engine`, separate Flyway history. Slots never receives the casino database name or password.
- **Migration blocker (Verified):** `V1__create_game_rounds.sql` ends with `GRANT ... TO slot_engine_app`, so it fails if that role does not exist. The app also requires `FLYWAY_DB_USER` and `FLYWAY_DB_PASSWORD`.
- **Single role:** it is named `slot_engine_app`, owns `slot_engine`, and fills both the runtime and Flyway settings. No applied migration is edited.
- The expand/contract rule (§6) applies to each database separately. Slots must pin `ignoreMigrationPatterns("*:future")` as casino does (#278).
- **What D2 gives up:** a Slots compromise can alter the Slots schema, as #245 already accepts for casino.
- **The role is created by SQL, never through the Neon API.** An API-created role joins `neon_superuser`, which can read and write all data (Proxy: Neon docs), so a Slots compromise could reach casino's database. The SQL step extends §7.4 and needs the owner's yes (S2). Without it, Slots is not provisioned.
- **Waiver #245 has lapsed.** Its recorded terms end it at the first hosted deploy, backstop 2027-01-31 ([comment 7918448094](https://github.com/gnovoab/ai-task-board/issues/245#issuecomment-7918448094)). That deploy has happened: the hosted smoke passed on 23 December 2026 (run 51299532785). No renewal is recorded. D2 extends the scope to Slots but gives no new date, so neither casino's single role nor the Slots one is covered until the owner renews it in writing (S1).

**Conditions for the SQL step:**

1. The role is created as `LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS`. It is a member of no role and owns only the database `slot_engine` and what is in it.
2. `REVOKE CONNECT ON DATABASE neondb FROM PUBLIC` is an explicit statement; without it any login role can connect to casino's database. casino's role should keep its access as the owner of `neondb` (Proxy); the job confirms that it can still connect. `PUBLIC` also loses all rights on `slot_engine`.
3. The statements live in one fixed, reviewed SQL file with no input-built SQL. It runs as `neondb_owner` over the direct endpoint with `verify-full`, using the connection §7.4 already reads.
4. The password is random, generated on the runner, masked, and passed on stdin; never on a command line, in the file or in a log.
5. **Isolation check, fail closed, before any secret goes to Render.** It confirms the attributes, memberships and ownership above. Then, logged in as `slot_engine_app`, it confirms that `slot_engine` opens and that `neondb` is refused for lack of privilege; a network or password error does not count as a refusal. It lists any other database the role can open. Any mismatch stops the job.
6. After a partial failure, the recovery run may change the password of `slot_engine_app` and of no other role (§12.6).

Postgres 16 (the pinned version) may need a grant of `slot_engine_app` to `neondb_owner` before it can create a database owned by that role. That does not make the Slots role a member of anything. The isolation is one-way: casino's role can still reach the Slots database.

### 12.5 Auth, JWKS and service keys

| Setting (slot-engine) | UAT value | Kind |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE`, `PORT` | `uat`, `8080` | plain |
| `SLOT_AUTH_ISSUER`, `SLOT_AUTH_AUDIENCE` | `casino-uat`, `casino-uat-api` (must equal casino's) | plain |
| `SLOT_JWKS_URL` | `https://casino-uat-backend.onrender.com/.well-known/jwks.json` | plain |
| `SLOT_WALLET_BASE_URL` | `https://casino-uat-backend.onrender.com` | plain |
| `DB_URL`, `DB_USER`, `FLYWAY_DB_USER` | direct endpoint, `sslmode=verify-full`; `slot_engine_app` | plain |
| `DB_PASSWORD`, `FLYWAY_DB_PASSWORD` | password of `slot_engine_app`, generated on the runner (§12.4) | **secret** |
| `SLOT_WALLET_SIGNING_PRIVATE_KEY_PEM` | RSA key generated in provisioning | **secret** |
| `SLOT_WALLET_SIGNING_PUBLIC_KEY_PEM` | its public half | public |

- casino's backend gets one new variable, `SLOT_ENGINE_PUBLIC_KEY_PEM` (public). The Slots key pair is separate from the player JWT pair and used nowhere else.
- Slots needs its own `uat` profile and fail-closed startup validator, matching casino's rules: no `dev` profile, no default issuer or audience, HTTPS JWKS and wallet URLs on the exact casino UAT host, a direct Neon host with `verify-full`, and the wallet and sweeper flags equal.
- **D3 gate:** `slot.wallet.enabled` and `slot.sweeper.enabled` stay `false` in the `uat` profile until the #163 fix is merged. They are turned on together in a later release. The 18 December 2026 owner direction on #163 asks for the same order.

### 12.6 Provisioning allow-list changes (extends §7.4)

Everything in §7.4 stays: owner gate, `uat-provision` keys, GET-only dry run, pinned ids, one key per PUT, no secret in a create body and masking. The **NEVER** list stays except for the wording amended below. The additions are exact:

- **Render:** the service name `casino-uat-slot-engine` in the lookup, create and deploy calls; image `ghcr.io/gnovoab/casino-slot-engine@sha256:<digest>` only.
- **Render variables, pinned per service** (today one shared key list applies to the backend only): the §12.5 keys on slot-engine; `SLOT_ENGINE_PUBLIC_KEY_PEM` on the backend; `SLOT_BACKEND_HOST` on the frontend. No other key on an existing service.
- **Neon:** no new API call. The role and database come from the fixed SQL file (§12.4), which is the only SQL the job may run, apart from the isolation check and the recovery password change.
- **Amended NEVER wording.** In §7.4, "any resource other than the three named above" becomes: "any resource other than the Render services `casino-uat-backend`, `casino-uat-frontend` and `casino-uat-slot-engine`, the Neon project `casino-uat`, and in that project the database `slot_engine` and the role `slot_engine_app`, both created only by the fixed SQL file". Added to the list: creating a role or database through the Neon API; any SQL outside that file, the isolation check and the recovery password change; `DROP` of anything; changing any role other than `slot_engine_app`. Every other entry is unchanged, including deletes, password reset through the API, and suspend and resume.
- **Order.** SQL step, isolation check, service create, secrets, deploy.
- **Idempotency.** Secrets are written only when the run creates slot-engine. The casino JWT pair, pepper and database password are never touched, so adding Slots ends no session.
- **Partial failure.** Recovery is a separate `rotate_slot_secrets` input that rewrites only the Slots key pair and the `slot_engine_app` password. Like `force_rotate`, it needs its own recorded owner decision. If a run stops between writing the private and the public key, the pair does not match and casino answers 401. With the wallet on, that halts pending payouts (§12.8), so the owner suspends slot-engine before any rotation.
- **Keys.** The 23 December directive on [#374](https://github.com/gnovoab/ai-task-board/issues/374) is to revoke the account keys once smoke passes, and it has passed. Under §7.4 re-provisioning needs new keys and a new owner decision (§12.12).
- **Owner step after provisioning:** paste the third deploy hook as `UAT_RENDER_SLOT_HOOK` on environment `uat`, unless [#393](https://github.com/gnovoab/ai-task-board/issues/393) automates hooks first.

### 12.7 Images, scan and attestation (extends §6)

- `uat-release` builds, scans, attests and tags **three** images from one commit in one run: `casino-backend`, `casino-frontend`, `casino-slot-engine`. The CRITICAL/HIGH scan stays blocking for each, with no ignore list.
- `slot-engine` joins the required CI checks for the released commit. Its job always runs in full on pushes to `main` (Verified: `detect-slot-engine-changes.sh`).
- **Blockers today (Verified):** the Slots `Dockerfile` base images are not pinned by digest, so the release pin check would refuse it; CI neither builds nor scans a Slots image; Tomcat 11.0.27 carries CVE-2026-118028 until [PR #150](https://github.com/gnovoab/online-casino/pull/150) merges.
- F4 and F5 apply to all three digests: valid attestation, same release run, same revision, all different, and an exact match with the manifest.

### 12.8 Deploy and rollback with three digests

- `uat-deploy` takes three digests and requires all three hooks before it triggers anything. A dry run stays the default.
- **Deploy order:** backend, slot-engine, frontend. **Rollback order:** frontend, slot-engine, backend. Callers are therefore never newer than the API they call.
- Hooks trigger deploys but do not wait for them, so order alone does not prevent a short overlap. Every release must work with the previous version of its neighbours.
- Records gain a slot-engine digest and deploy id under a new schema version. A partial failure records which services were triggered.
- **Suspend slot-engine before the rollback, not after.** This applies whenever the target backend has the internal API closed: a release from before Slots, or a three-service release with the wallet off. While such a backend runs, it refuses slot-engine's calls with 403 (Verified: `InternalSecurityDisabledIntegrationTest`), and:
  - pending payouts go to `RECONCILIATION_REQUIRED` on the next attempt. They are not retried and the code has no automatic way back, so the player is debited and the win is not credited;
  - rounds in `WAGER_UNKNOWN` stay there and reach the same state 20 h after creation;
  - new wagers fail before any debit.
- **Who and how.** The owner suspends `casino-uat-slot-engine` in the Render dashboard, because no job may suspend a service. The rollback job asks for explicit confirmation of this before it triggers any hook. Whether a hook works on a suspended service is Unavailable.
- **Resume** only when the running backend has the internal API open again. Suspension keeps payouts pending, but the 20 h limit counts from round creation, so rounds older than that go to `RECONCILIATION_REQUIRED` after the resume.
- **Rolling back to a release from before Slots** (two digests) must be an explicit choice, never inferred. The old frontend has no Slots route, and slot-engine stays suspended.
- Smoke failure still triggers nothing automatically (§6). The dispatch forms allowed for agents change with the new inputs and need the same Security review as before (R3, §6).

### 12.9 Edge routing (extends §5)

- `location ^~ /v1/slots/` proxies to `SLOT_BACKEND_HOST` with the same TLS verification, Origin check, body limit, cleared forwarding headers and security headers as `/v1/`. It also drops the `Cookie` header; Slots uses only the bearer token.
- The container guard validates `SLOT_BACKEND_HOST` like `BACKEND_HOST` and refuses to start without it. The variable must therefore exist before the new frontend is deployed.
- The spin screen (D4) is part of the casino frontend, on the same origin. The CSP is not relaxed; the Slots bridge contract already requires this.
- The lobby offers the game only through a same-origin `launchPath` ([PR #91](https://github.com/gnovoab/online-casino/pull/91), open).

### 12.10 Free-tier limits and failure behaviour

Vendor figures come from public documentation read on 23 December 2026; none was tested on our accounts.

| Limit or behaviour | Effect with Slots | Label |
| --- | --- | --- |
| Render: 750 free instance hours per workspace per month; all free services are suspended when they run out | Three services share the hours, about 250 each. Exhausting them takes casino down too | Proxy |
| Render: sleeps after 15 idle minutes, about one minute to wake | Up to three cold starts plus Neon before the first spin | Proxy |
| Neon Free: 100 compute hours per project per month, sleeps after 5 idle minutes | Both databases share the allowance. The sweeper polls every 30 s, so Neon stays awake while Slots runs | Proxy |
| Slots memory use and start time on the free plan | Not measured | Unavailable |
| Real hours left this month; Render egress shared with other tenants | Read on the dashboard; not observable | Unavailable |

| Failure | Behaviour |
| --- | --- |
| casino asleep, no cached JWKS key | Slots answers 503 (JWKS read timeout 2 s) until casino wakes; never skips verification |
| casino asleep during a wager | The 3 s timeout is ambiguous: the round becomes `WAGER_UNKNOWN`, no spin, resolved later by ledger lookup |
| Slots asleep with a pending payout | The sweeper does not run. The payout waits for the next wake; after 20 h it halts as `RECONCILIATION_REQUIRED` (Proxy) |
| Slots running while casino's internal API is closed | Pending payouts go to `RECONCILIATION_REQUIRED` and are not retried (§12.8) |
| Slots down | `/v1/slots/` returns 502 from nginx; login, wallet and lobby keep working |

Hikari `minimum-idle: 0` and the 90 s first-connection wait are carried over from casino's `uat` profile. No keep-alive ping is added.

### 12.11 Smoke, teardown and delivery order

**Smoke additions** (still no credential, no account, no write):

1. slot-engine wakes within its own time budget; the job timeout grows to fit.
2. `GET /v1/slots/classic-3reel/config` through the frontend returns 401, with proof that slot-engine answered. casino can also return 401, so the status alone is not enough.
3. `/v1/internal/` through the frontend returns the edge 404, plain and encoded.
4. On the exact pinned backend host, an internal route without a token returns the one status expected for the release under test: 403 while the internal API is closed (steps 1 to 6 below), 401 once it is open (step 7). The other value fails the smoke, so an API opened too early is caught. The check says nothing about valid tokens. It is the smoke's first direct backend call, so the Security Reviewer must accept the extra host.
5. The §5 security headers are present on `/v1/slots/`.

A real spin is Product QA evidence, not smoke. §7.5 approves synthetic accounts, not wagers. The proposal is at most 5 minimum-stake spins per run by synthetic accounts; it needs the owner's yes (S5).

**Teardown (§7.3):** step 2 deletes **three** Render services; deleting the Neon project removes both databases and the role. Step 3 also removes the third hook with environment `uat`. Step 4 covers the third GHCR package. The order does not change, and `UAT_EXPIRES_ON` covers Slots with no separate window.

**Delivery order** (each a separate reviewed PR; no step weakens a gate):

1. PR #150 (Tomcat and lockfile scan); pin the Slots base images; build and scan the Slots image in CI.
2. Slots `uat` profile and validator, wallet off; the #163 fix.
3. casino validator change and route allow-list (§12.3), with nginx routing and the internal deny. The `uat` profile keeps `internal-services.enabled: false`.
4. Release, provision, deploy, rollback, smoke and setup-check scripts for three services, with their offline tests.
5. Provision, once S1, S2 and S3 are answered, and before deploying the new images: the new frontend refuses to start without the Slots host. The backend needs the Slots public key only from step 7.
6. Deploy with the wallet off, then smoke.
7. Wallet-on release, once #163 is merged and S8 is confirmed: `internal-services.enabled: true` in casino and both wallet flags in Slots. Then the lobby entry, the spin screen and Product QA evidence.

### 12.12 Open items for the Code Owner

None of these is decided. The recommendation is the Architect's.

| Id | Question | Recommendation |
| --- | --- | --- |
| **S1** | Renew waiver #245, which has lapsed, and extend it to Slots, with a new expiry (§12.4) | Renew to `UAT_EXPIRES_ON`, no later than 2027-01-31 |
| **S2** | Extend §7.4 so provisioning may run one fixed SQL file that creates the isolated Slots role and database (§12.4) | Yes, under the §12.4 conditions |
| **S3** | New or kept Render and Neon keys for one more provisioning run (§12.6) | New keys for one run, revoked the next morning |
| **S5** | May Product QA journeys place wagers with synthetic accounts | Yes, at most 5 minimum-stake spins per run |
| **S7** | `classic-3reel` domain checkpoint ([#150](https://github.com/gnovoab/ai-task-board/issues/150), draft [PR #116](https://github.com/gnovoab/online-casino/pull/116)): required before UAT play or not | Decide before step 7 |
| **S8** | Confirm the UAT-only departure from ADR-006 `TM-M1`: the internal wallet API is reachable on a public URL (§12.3) | Yes, with the compensating controls and end conditions in §12.3 |

S4 and S6 are no longer owner questions; they are design rules for review. S4: `refunds` stays closed in UAT (§12.3). S6: slot-engine is suspended before a rollback (§12.8).
