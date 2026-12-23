# ADR-009: Hosted UAT Football Extension (Engine and Sportsbook on the ADR-008 Platform)

- **Status:** Proposed (pending Code Reviewer and Security Reviewer review on the same head SHA, and Code Owner sign-off; no approval is claimed in this document). Internal-wallet enablement under §7 additionally requires Architect, Security Reviewer and Principal Developer review on the same implementation head SHA and a recorded, scoped owner acceptance of risk R1 before it is switched on.
- **Date:** 23 December 2026.
- **Author Role:** Software Architect (`agents/02-design/architect.md`), working from the technical resolution record on `ai-task-board#435` and the ADR-008 baseline.
- **Work Item:** [ai-task-board#437](https://github.com/gnovoab/ai-task-board/issues/437) (owner decision and technical record: [#435](https://github.com/gnovoab/ai-task-board/issues/435), including the resolution comment [7994420898](https://github.com/gnovoab/ai-task-board/issues/435#issuecomment-7994420898)).
- **Supersedes / Extends:** Extends [`ADR-008`](adr-008-hosted-uat-topology.md) **by reference**. Supersedes nothing. This ADR does **not** edit `casino/adr-008-hosted-uat-topology.md` or its §12.
- **Scope:** Hosted UAT extension only: free-tier Render (Frankfurt) + Neon project `casino-uat`, a zero-spend Kafka trial, synthetic accounts, play money, owner-invited testers. Not a production architecture and not a change to production defaults.

Evidence labels follow `docs/metrics.md` in the framework repository and the convention already used by ADR-008: **Verified** (checked in this repository at PR base or recorded on the linked issue/PR), **Proxy** (indirect evidence, vendor documentation, or design not yet built), **Unavailable** (cannot be known until accounts, a hosted deploy or a probe exist). Statements about Render, Neon or Redpanda behaviour are Proxy or Unavailable until the first hosted deployment.

---

## 1. Context and Problem

### 1.1 Owner decision

On 23 December 2026 the Code Owner approved extending the existing hosted UAT environment to a **fully playable Football experience** (Engine, Sportsbook, frontend integration, synthetic betting, settlement, wallet reconciliation). The decision is recorded verbatim in the body of [ai-task-board#435](https://github.com/gnovoab/ai-task-board/issues/435). Its binding constraints:

- Retain Render and Neon as the hosting platform; **no additional expenditure** is authorised.
- Identify a viable Kafka solution within those funding constraints.
- Synthetic accounts and play money only.
- Internal wallet integration is approved **in principle**, subject to appropriate security controls and independent review. There is **no blanket approval** for public exposure of internal APIs, credential expansion or weakened security controls.
- Practical UAT-specific match durations are acceptable.
- Preserve existing merge, deployment and security governance.
- Coordinate ownership of shared UAT components with the existing CASINO and Slots delivery lanes.

The specialist technical resolution is recorded on #435 (comment [7994420898](https://github.com/gnovoab/ai-task-board/issues/435#issuecomment-7994420898), 13 items). This ADR turns that record into a reviewable architecture decision without reopening owner decisions. A coordination addendum from the coordinator reframes the document as a **Football-specific extension** (originally item 1 proposed a multi-product ADR with Annex F/Annex S), because the Slots lane already holds owner decisions D1–D4 on [#428](https://github.com/gnovoab/ai-task-board/issues/428) and an open ADR-008 §12 amendment for `slot-engine` in [online-casino PR #152](https://github.com/gnovoab/online-casino/pull/152). This ADR therefore does not edit ADR-008 or its §12 and leaves Slots authored by the Slots lane.

### 1.2 Relationship to ADR-008 and §12

One shared hosted UAT platform model continues to exist: one Render account/workspace, one Neon project `casino-uat`, one release/deploy/rollback governance path, and one `uat-hosted-ops` concurrency group. ADR-008 remains the platform baseline and its §1–§11 stay in force. The open §12 amendment in PR #152 remains the Slots lane's document; Football adds no competing ADR-008 rewrite and no conflict with that file.

### 1.3 What stays identical to ADR-008

All platform guardrails and governance in ADR-008 are unchanged and apply to every Football operation:

- **Fail-closed window guard:** repository variables `UAT_ENABLED` and `UAT_EXPIRES_ON`, the `refs/heads/main` check, and the expiry backstop, unchanged (ADR-008 §7.2). The initial `UAT_EXPIRES_ON` remains 2027-01-05; renewal is pull-based, with no new schedule or daemon.
- **Protected environments and owner approvals:** `uat`, `uat-data`, `uat-provision`, `uat-release`; the owner remains the required reviewer; agents never approve; admin bypass off; branch rules unchanged (ADR-008 §7.1, §7.1.1). No new GitHub environment is added.
- **Concurrency:** one shared `uat-hosted-ops` group (cancel-in-progress off) for deploy, rollback, seed/reset and provisioning, already verified in the workflow headers; journeys keep their own `uat-journeys` group; smoke keeps `uat-smoke`. No competing deployments.
- **Same-artefact promotion:** images built from `main`, pushed by digest to public GHCR, scanned, attested and verified before use by digest (ADR-008 §6, F4/F5 binding conditions). Tags remain convenience pointers only.
- **Synthetic-account rules:** ADR-008 §7.5 unchanged: `example.invalid` emails, generated fields, no real personal data, `casino-uat` target only, at most about 10 registrations per run, paced, accounts left in place until teardown, no secrets in workflow.
- **Smoke stays read-only:** existing smoke semantics unchanged; Football checks are added without mutating data.
- **Teardown:** owner-only, order from ADR-008 §7.3 extended for Football resources in §12 below.

---

## 2. Decision — Topology, Images, Release and Rollback

### 2.1 Render services and images

- Add two Render **free-plan Frankfurt** web services:
  - `football-uat-engine`
  - `football-uat-sportsbook`
- Each runs **one instance**, deployed **by digest** (`image@sha256:<digest>`), **auto-deploy off**, with Render health check path `/actuator/health`.
- Reuse `casino-uat-backend` and `casino-uat-frontend` on the same Render workspace with **new digests** (the backend gains the conditional UAT wallet changes in §7; the frontend gains the nginx Football routes in §6).
- New public GHCR packages: `ghcr.io/gnovoab/football-engine` and `ghcr.io/gnovoab/football-sportsbook` (visibility is an owner action, §14). Existing packages `casino-backend` and `casino-frontend` continue unchanged.
- The two Render services are created in the owner-manual runbook (§9.2); the existing `uat-provision` workflow is **not** expanded (no allowlist, API or credential expansion).

### 2.2 Release set and manifest v2

- A release is a single **four-image release set** built from one exact `main` SHA: `casino-backend`, `casino-frontend`, `football-engine`, `football-sportsbook`. All four images come from the same `uat-release` run, carry the `org.opencontainers.image.revision` label equal to that SHA, and have build-provenance attestations from `uat-release.yml` on `refs/heads/main`.
- The `uat-release` manifest becomes **schema v2**: additive, optional Football image entries under `images` alongside the existing `backend` and `frontend` entries. Existing two-image manifests remain valid and consumable by the platform; consumers that read the old fields keep working. A four-image deploy requires all four entries, all from the same release run and revision.
- Required CI gates for the Football images are the existing `football-ci.yml` jobs on the **exact same SHA** (`football-engine`, `football-sportsbook`, `football-contracts`, `football-security`), verified like the current `backend`, `frontend`, `security`, `frontend-image` checks. A failed or missing Football gate blocks the publish job.
- Football Dockerfiles pin every external `FROM` image by digest (JDK and JRE base images) and carry the OCI `revision`/`source` labels so F5 digest/revision/run binding works for the new images. Digest pins, labels and the release-script pin check are implementation work in the Football and shared-platform PRs.

### 2.3 Deploy and rollback order

- **Deploy order:** `casino-uat-backend` → `football-uat-engine` → `football-uat-sportsbook` → `casino-uat-frontend`.
  - Backend first so the wallet, JWKS and CORS settings exist before Football calls them.
  - Engine before Sportsbook so the feed topic is produced before the consumer starts.
  - Frontend last, and only after `FOOTBALL_BACKEND_HOST` is set on the frontend service (§6), so no UI route points at an absent Sportsbook.
- **Rollback order:** exact reverse: frontend → Sportsbook → Engine → backend. Rollback runs only after owner approval, never automatically (ADR-008 §6). Rollback still never reverts the schema (ADR-008 provisional rollback limit, §11 item 3).
- Partial failure during deploy records the partial state and stops; no automatic continuation or rollback. A failed smoke also requires owner approval to roll back.

### 2.4 Hooks, environments and workflows

- Two new Render deploy hook URLs, `UAT_RENDER_FOOTBALL_ENGINE_HOOK` and `UAT_RENDER_FOOTBALL_SPORTSBOOK_HOOK`, are owner-created secrets on the **existing protected environment `uat`** (no new environment). They are validated by shape before any trigger and never printed, same pattern as the existing backend/frontend hooks.
- **No new workflows, environments or schedules.** The existing `uat-release`, `uat-deploy`, `uat-rollback`, `uat-smoke`, `uat-journeys` and setup-check are generalised to a four-service catalogue (backward compatible with two-service configuration). Shared platform changes are owned by DevOps / CI-CD in one shared-platform item ([#438](https://github.com/gnovoab/ai-task-board/issues/438)).

### 2.5 Degradation summary (one line per dependency)

| Dependency | Slow | Down | Stale / error |
| --- | --- | --- | --- |
| `football-uat-engine` | Scheduler/relay lag; Sportsbook TTL blocks expired odds | No new fixtures/odds/results; Sportsbook read model fails closed on TTL; outbox backlog in Engine DB | Duplicate/out-of-order handled by `sequenceNumber` fencing (`REQ-FB-009`); snapshot recovery disabled (§5) |
| `football-uat-sportsbook` | Player reads/placement slow; UI waits/errors | No new bets or reads; existing bets and `settlement_outbox` stay durable in `football_sportsbook`; Kafka consumer catches up on restart from committed offsets | Placement returns fail-closed error; no fabricated `OPEN` state (`REQ-FB-017`) |
| Kafka (Redpanda trial) | Consumer lag; TTL expires stale odds; betting fails closed | Engine outbox backlog durable; Sportsbook consumer pauses/retries; existing bets unsettled until restored; no spend incurred | Dedup and fencing unchanged; trial expiry or outage blocks feed progression (fail closed) |
| `casino-uat-backend` | Wallet calls slow; bounded retries then `WAGER_UNKNOWN` / pending settlement | Placement/settlement fail closed or queue; `WAGER_UNKNOWN` reconciliation deferred; no fabricated balances | Ambiguous debit/credit reconciled read-only or retried with same idempotency key (ADR-006/007) |
| Neon `casino-uat` | Cold-start latency up to configured timeouts; pool pressure | Services fail closed; retry after warm-up | Flyway validate at start; no partial writes |
| Snapshot API (disabled) | Not called | Not called | Any sequence gap is fail-closed and needs operator recovery (§5) |

---

## 3. Database Decision

- **Project:** same Neon project `casino-uat`. No second project.
- **Databases:** add `football_engine` and `football_sportsbook`. The existing casino database is untouched. No cross-database grants, foreign keys or shared roles (ADR-FB-01).
- **Roles:** four new least-privilege Neon roles:
  - `football_engine_flyway` (owner/DDL for `football_engine`)
  - `football_engine_app` (runtime DML only)
  - `football_sportsbook_flyway` (owner/DDL for `football_sportsbook`)
  - `football_sportsbook_app` (runtime DML only)
- **Least-privilege grants** mirror `virtual-sports/football/db/init/01-roles-and-databases.sql`: revoke database/schema `PUBLIC` privileges; grant `CONNECT` only to the matching pair; Flyway role owns schema objects; runtime role gets `USAGE` on schema plus default `SELECT/INSERT/UPDATE/DELETE` on tables and `USAGE, SELECT` on sequences, with no DDL. The repository init script is for local Compose; the hosted SQL for Neon is executed once by the owner under the provisioning runbook in §9.2, with passwords generated and entered directly into Render service env vars (owner-only), never committed or logged.
- **Connection contract:** direct non-pooler Neon endpoint; JDBC URLs carry `sslmode=verify-full` and `sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory`; no `spring.flyway.url` (Flyway uses `spring.datasource.url` with `FLYWAY_USER`/`FLYWAY_PASSWORD`). The per-service UAT startup guard enforces direct host shape, allowed parameters and absence of unsupported DB keys (§8). `application-uat.yml` for each service sets Hikari cold-start timeouts analogous to the casino UAT profile (long initialisation/connection timeouts, small pool).
- **Teardown:** deleting Neon project `casino-uat` removes both databases and all four roles in addition to the casino data. No automated role/database delete call is added; teardown remains owner-only.

---

## 4. Kafka Architecture Decision

### 4.1 Kafka is required

Kafka is mandatory; no alternative transport is selected or permitted for the Football feed. Engine-to-Sportsbook ordering, outbox relay, per-`seriesId` partitioning, consumer dedup, quarantine buffer and DLQ semantics are defined by ADR-FB-03, ADR-FB-04 and ADR-FB-06 on Kafka topics. Removing Kafka would require a different architecture (rejected in §13).

### 4.2 Selected zero-spend candidate

- **Selected candidate:** **Redpanda Cloud Serverless** in AWS `eu-central-1` (Frankfurt), on the vendor's `$100` / 30-day trial credit, **no card on file**, strictly time-boxed to 30 days or the UAT window, whichever is shorter.
- **Vendor terms and account behaviour are Proxy/Unavailable** until the owner creates the account. If the trial terms do not match (card required, credit insufficient for the window, no Frankfurt region, or no qualifying zero-cost broker), implementation stops and the coordinator escalates to the Code Owner as an **expenditure decision**; the team does not purchase and does not switch to a paid plan.
- If the trial window is shorter than the required UAT window (initial expiry 2027-01-05, or a renewal), the owner is asked to approve an expenditure decision or accept an early end to Football feed operation; the plan never silently incurs charges.

### 4.3 Topics, partitions and retention (ADR-FB-04)

| Topic | Key | Partitions | Cleanup / retention | Producers / consumers |
| --- | --- | --- | --- | --- |
| `vs.soccer.match-events.v1` | `seriesId` | 6 | `delete`, 7 days (`604800000` ms) | Producer: Engine outbox relay. Consumer: Sportsbook group `virtual-football-sportsbook-v1` |
| `vs.soccer.control.v1` | `competitionId` | 3 | `compact` | Reserved for Slice 2 (`REQ-FB-103`); no Slice 1 producer or consumer |
| `vs.soccer.sportsbook.dlq.v1` | `seriesId` | 6 | `delete`, 7 days (`604800000` ms) | Producer: Sportsbook DLQ relay only; ops tooling, no Sportsbook consumer in Slice 1 |

- Topics are **pre-created by the owner** in the Redpanda console during provisioning (or by an owner-run SQL/CLI step documented in the runbook).
- Auto-creation is **off** at every layer: `KAFKA_ADMIN_AUTO_CREATE=false`, `KAFKA_TOPICS_AUTO_CREATE=false`, `football.kafka.topics.auto-create=false`, and vendor-side `auto_create_topics_enable` stays disabled. A missing topic fails closed, never silently creates.
- Schema compatibility remains `BACKWARD_TRANSITIVE` in Football CI (`football-contracts`); hosted UAT does not relax it.

### 4.4 Security transport and credentials

- **TLS + SASL SCRAM-SHA-256**, per-service credentials: distinct Engine and Sportsbook credentials and ACLs, so one service's credential cannot produce or consume the other's topic set.
  - Engine: produce (and describe) on `vs.soccer.match-events.v1` only; no consumer permissions; no control-topic permission until Slice 2.
  - Sportsbook: consume on `vs.soccer.match-events.v1` for group `virtual-football-sportsbook-v1`; produce on `vs.soccer.sportsbook.dlq.v1`; no write on `match-events`.
  - Vendor ACLs are created by the owner; application-level auto-create remains off.
- Credentials and bootstrap endpoint are supplied only as Render environment variables on `football-uat-sportsbook` / `football-uat-engine` (owner-only; never in GitHub secrets, repository files, workflow logs, evidence artifacts or application logs).
- The services bind Spring Kafka SASL/TLS settings from environment placeholders (`KAFKA_BOOTSTRAP_SERVERS`; security protocol `SASL_SSL`; mechanism `SCRAM-SHA-256`; JAAS/username+password per service; hostname verification enabled) via new `application-uat.yml` configuration. An `ApplicationContextRunner` binding test proves the placeholders bind to Spring Kafka properties and that the UAT guard rejects an empty credential, a plaintext protocol, or a disabled hostname check (implementation in the Football PR).
- **Rotation/revocation:** owner revokes and re-creates the affected Redpanda credential and updates the Render env var; no automatic key management.

---

## 5. Snapshot Recovery Decision (Disabled for First Playable UAT)

- For the first playable UAT, snapshot recovery is **off** on both sides:
  - Engine: `ENGINE_SNAPSHOT_ENABLED=false` (all Snapshot routes deny-all when false, ADR-FB-05).
  - Sportsbook: `ENGINE_SNAPSHOT_CLIENT_ENABLED=false` (`football.feed.snapshot-enabled=false`).
- `ENGINE_SNAPSHOT_BASE_URL` is still set to an **https** Engine URL (for example `https://football-uat-engine.onrender.com`) because the configuration invariant rejects a non-https outbound URL outside `dev` even when the client is disabled; `football.security.allow-insecure-http=false` so no plain-http opt-out exists.
- A **static reader token cannot satisfy the Engine verifier**: ADR-FB-05 requires a per-consumer RS256 Service JWT (`iss=sub=virtual-football-sportsbook`, `aud=virtual-football-engine-snapshot`, valid `iat`/`exp`/`nbf`, `jti` UUID, bounded TTL, known `kid`); a configured static bearer string has none of these and is rejected `401`. Therefore snapshot client and Engine snapshot endpoint remain disabled together.

Consequences:

1. **Bootstrap from Kafka earliest.** A fresh Sportsbook DB (or a Sportsbook restart after downtime within retention) bootstraps by consuming `vs.soccer.match-events.v1` from the earliest retained offset (`auto-offset-reset=earliest`, group `virtual-football-sportsbook-v1`), applying snapshot-equivalent `FIXTURE`/`ODDS`/`RESULT` events in `sequenceNumber` order. Topic retention is 7 days; UAT matches are 5 minutes and the feed is synthetic, so all events in the first UAT window are expected to fit within retention. If the consumer starts after the topic has been trimmed before a match's `FIXTURE` (retention-vs-gap), the first observed sequence number for that match is greater than the local `last_applied_sequence + 1`.
2. **Sequence gap is fail-closed.** Per ADR-FB-05 / architecture §5.5 and §6.1, when the consumer sees `sequenceNumber > last_applied_sequence + 1` it does not apply out of order and does not commit the gap offset; the partition pauses and raises an alert. With snapshot recovery disabled there is **no automatic gap-closing path**. Recovery requires an operator action (documented runbook: diagnose retention/cause; either wait/restart with a fresh synthetic read model or clear the affected synthetic Sportsbook read-model state under owner/DevOps change control, never edit `bets`/`selection_results`/money rows). This limitation is accepted for the first playable UAT with synthetic data and recorded as residual risk in §12.
3. **Not enabled:** reader Service JWT minting (Engine reader public key, Sportsbook private key/kid, per-request short-TTL JWT, rotation and config) is deferred follow-up work. Static token support is not added.

---

## 6. Routing and UI Integration Decision

- **Same-origin nginx proxy** in the existing frontend image; no cross-origin Sportsbook calls from browsers. This preserves ADR-005 host-only `SameSite=Strict` cookies, CSP `connect-src 'self'` and the existing edge header/origin controls.
- Add one runtime variable **`FOOTBALL_BACKEND_HOST`** to the frontend image (single Render host label, for example `football-uat-sportsbook.onrender.com`). It joins the explicit envsubst filter list alongside `BACKEND_HOST`, `CASINO_ALLOWED_ORIGIN` and `NGINX_LOCAL_RESOLVERS`; the image start guard validates its shape (lowercase `*.onrender.com` host, same rule as `BACKEND_HOST`), the post-render verify script checks the rendered config, and unit/container tests cover good and bad values. It is **required** for the Football routes to render; the image fails closed if missing or malformed when the template references it.
- **Exact routes to Sportsbook:**
  - `location = /v1/matches` → Sportsbook (query strings retained).
  - `location = /v1/bets` and `location ^~ /v1/bets/` (subpaths such as `/v1/bets/{betId}`) → Sportsbook.
  - No other Sportsbook route is exposed through the frontend. Engine routes (including `/v1/matches/active` and `/v1/matches/{seriesId}/snapshot`) are **not** proxied through the frontend.
  - An explicit **`/v1/internal/**` deny** (for example `location ^~ /v1/internal/ { return 403; }` or equivalent deny) is added at the edge before the generic `/v1/` proxy, so internal wallet paths are never proxied from the browser edge even if backend settings change.
- **Proxy controls mirror the existing `/v1/` block:**
  - Origin gate: the existing `$casino_origin_ok` map returns `403` for a foreign `Origin` on the Football routes.
  - Header stripping: clear `X-Forwarded-For`, `X-Real-IP`, `Forwarded`, `X-Forwarded-Host`, `X-Forwarded-Proto`, `X-Forwarded-Port`, `X-Forwarded-Prefix`, `X-Forwarded-Ssl`; set `Host $football_backend_host`; no client `X-Forwarded-*` injected; HTTP/1.1 with `Connection ""`.
  - TLS verification to the Sportsbook Render upstream: `proxy_ssl_server_name on`, `proxy_ssl_name $football_backend_host`, `proxy_ssl_verify on`, `proxy_ssl_verify_depth 3`, CA bundle `/etc/ssl/certs/ca-certificates.crt`, TLS 1.2/1.3; no `proxy_ssl_verify off`.
  - Security headers: hide the backend copies and include the shared `security-headers.conf` snippet with `always`; bounded body size; no proxy cache; existing 502/504 JSON error page.
- **No CORS change and no CSP change:** routes are same-origin; `connect-src 'self'` already allows them; no frontend origin is added to casino CORS.
- **No React change:** the existing Football page already calls relative `/v1/matches` and `/v1/bets` paths (routed at `/football` and `/virtual-sports/football`). Backend, frontend and contract code remain unchanged for routing; only the nginx config/template, startup guard, verify script, Dockerfile filter and their tests change, producing a **new frontend digest**.
- Because `FOOTBALL_BACKEND_HOST` is an image start-up requirement, the owner sets it on `casino-uat-frontend` **before** triggering the deploy of the new frontend digest (documented in the runbook and checked by the deploy preflight/runbook). The deploy order in §2.3 already places frontend last.

---

## 7. Internal Wallet Integration in UAT (Conditional)

### 7.1 Gate before enablement (all must hold)

`casino.security.internal-services.enabled` stays **`false`** in `application-uat.yml` until every condition below is met and recorded:

1. **Explicit, scoped owner acceptance of residual risk R1** (public Render backend URL reachability of the JWT-protected internal wallet API, §12) is recorded through the coordinator/task-coordinator. It is **pending** and not assumed in this ADR.
2. **Security controls implemented and tested** as specified in §7.2–§7.4.
3. **Independent review on the same head SHA:** Architect, Security Reviewer and Principal Developer (Tier 2 auth/secrets path) approve the implementation; Code Reviewer review also applies; the owner merges. No approval is claimed here.

If R1 is not accepted or any review fails, the conditional enablement is not merged/enabled and Football remains unrunnable end-to-end for money movement in UAT; the rest of the ADR stands.

### 7.2 Configuration when enabled

In `casino`'s `application-uat.yml` only:

- `casino.security.internal-services.enabled=true`.
- Introduce a **per-client `enabled` flag** in `InternalSecurityProperties.ClientConfig` with default `true` (existing clients stay enabled unless disabled). In UAT, configure exactly:
  - `clients.virtual-football.enabled=true` with:
    - RS256 public key map containing only the **UAT-only** key `kid: virtual-football-2026-01` (public key only; modulus distinct from casino's player JWT key; ≥2048-bit RSA);
    - `allowed-game-ids: [virtual-football]` only;
    - explicit `max-wager-amount` and `max-payout-amount` at or below the global `casino.wallet` ceilings (`application.yml` defaults 10000.00 / 1000000.00; exact synthetic UAT values approved in the security review and startup-validated against global ceilings, never omitted);
  - `clients.slot-engine.enabled=false` explicitly (no Slots credential, topic or wallet permission is enabled by this ADR).
- Keep `require-configured-clients=true`.
- Keep per-operation budgets and bulkhead unchanged: wager/payout/refund/lookup **600 req/min** each (existing defaults), body limit and `bulkhead-max-pool-ratio=0.60`.
- Service JWT private key is supplied only to `football-uat-sportsbook` via `FOOTBALL_SERVICE_JWT_PRIVATE_KEY` (kid `virtual-football-2026-01`), generated by the owner during manual provisioning; the corresponding public key is supplied only to `casino-uat-backend` as an environment variable in the internal-services client config. Neither key is committed, placed in workflow secrets, or printed.

### 7.3 Strict conditional `UatStartupValidator` rule

- Replace the unconditional rejection of enabled internal services in `uat` with a **strict conditional allow rule**; every other `UatStartupValidator` rule remains unchanged and no rule is weakened:
  - If `casino.security.internal-services.enabled=false`, startup passes as today.
  - If enabled in `uat`, startup passes **only if**: exactly one client is configured and enabled; that client id is exactly `virtual-football`; every other configured client (including `slot-engine` if present) is explicitly disabled; `virtual-football` has `allowed-game-ids` exactly `[virtual-football]`; keys contain only `virtual-football-2026-01` and no other kid; both caps are present and ≤ global ceilings; `require-configured-clients=true`; the internal-services audience remains `casino-wallet-internal` (distinct from player audience); UAT-specific JWT issuer/audience rules still hold; rate limits are positive; no unresolved placeholder values remain.
  - Any other combination (unknown client, two enabled clients, `slot-engine` enabled, missing/wrong game id, missing cap, cap above ceiling, `require-configured-clients=false`, missing/malformed key, personal-player key reuse) **fails startup closed** with property-only messages.
- Add positive and negative startup/wiring tests for each case; no exclusion or bypass (`@Profile`, skipping rule) is added.
- The nginx edge `/v1/internal/**` deny (§6) **remains**; it is not removed when internal services are enabled.

### 7.4 Operations, security review and teardown

- **Threat boundary:** direct calls to `https://casino-uat-backend.onrender.com/v1/internal/**` bypass the frontend edge (no Origin/edge deny there). Protection is: RS256 Service JWT with short TTL, exact single-client allowlist, exact `allowed-game-ids`, caps, 600/min per-service rate limits, 60% HikariCP bulkhead, `Cache-Control: no-store`, CORS not allowing browser origins on internal routes, synthetic data only, and a short UAT window. Residual risk R1 is stated in §12 and requires owner acceptance.
- **Kill switch:** set `UAT_ENABLED=false` (blocks all guarded ops), and/or owner sets `casino.security.internal-services.enabled=false` and redeploys the backend (instant deny-all on `/v1/internal/**` through existing `SecurityConfig`), and/or owner deletes the Render services during teardown. Revoking the key pair is done by deleting the Render service env vars / generating a replacement pair through the owner runbook.
- **Testing:** exact-allowlist positive/negative validator and filter tests; integration test proving only `virtual-football` Service JWT on its game id is accepted and all other clients/games/keys are rejected; smoke negative control that the frontend path returns 403 for `/v1/internal/**` and direct internal call without a Service JWT returns 401 (once enabled; while disabled direct call remains 401/403 deny-all).

---

## 8. Football Runtime Configuration Decision

### 8.1 Common UAT profile requirements (Engine and Sportsbook)

- New `application-uat.yml` for each service, plus a **fail-closed UAT startup guard** (shared small class in the Football build or duplicated identically per service) registered before bean creation. It has **no dependency on `com.gnovoab.casino.*`** (ADR-FB-01 operator-agnostic boundary) and passes the existing ArchUnit rules.
- Guard rules (fail closed, property names only in errors):
  - `uat` profile cannot be combined with `dev`;
  - management exposure is **health only** (`management.endpoints.web.exposure.include=health`, details never); Springdoc/OpenAPI and Swagger UI off;
  - `server.port` binds Render's `PORT` (for example `${PORT:8081}` Engine, `${PORT:8082}` Sportsbook);
  - datasource URL is a direct (non-pooler) Neon host with `sslmode=verify-full` and allowed sslfactory; `spring.flyway.url`/Flyway URL overrides, Hikari `data-source-properties` and forbidden keys are rejected;
  - all outbound URLs (`football.auth.jwks-uri`, `football.wallet.base-url`, `football.feed.snapshot-base-url`) are `https://`; `football.security.allow-insecure-http=false`; redirects are not followed;
  - `football.auth.audience` and `issuer` are UAT-specific values (not production defaults) and match the casino UAT values;
  - Sportsbook Service JWT private key is non-blank and valid, kid set, and `football.wallet.service-jwt.*` fixed claims remain `virtual-football` / `casino-wallet-internal`;
  - Kafka bootstrap and SASL/TLS settings are present and not plaintext (security protocol `SASL_SSL`, SCRAM mechanism, credentials bound from env; binding test in Football PR);
  - snapshot flags are false for first playable UAT (§5);
  - wallet pacing values are positive and ≤ 600/min each.
- Config docs and `docs/config-matrix.md` are updated with UAT values, invariants and binding tests; `./gradlew :engine:check :sportsbook:check` and Pitest remain green.

### 8.2 Pinned UAT values

| Setting | UAT value | Note |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `uat` | Both services |
| `server.port` | `${PORT:8081}` / `${PORT:8082}` | Render `PORT` binding |
| `ENGINE_SCHEDULER_ENABLED`, `ENGINE_RELAY_ENABLED` | `true`, `true` | Single Engine instance runs scheduler and ordered relay |
| `ENGINE_MATCH_DURATION_MINUTES` | `5` | UAT-only override of production default 90 (`REQ-FB-005`) |
| `ENGINE_FIXTURE_LEAD_MINUTES` | `5` | Must be ≤ match duration (passes existing invariant); UAT-only |
| `ENGINE_ODDS_REFRESH_SECONDS` | `10` | UAT-only |
| `ENGINE_ODDS_VALIDITY_SECONDS` | `30` | Explicit `validUntil`, > refresh interval |
| `ENGINE_REPLICA_ID` | `engine-uat-1` | Single-writer lease owner id |
| `ENGINE_SCHEDULER_CLAIM_BATCH_SIZE` | `5` | UAT scheduling cadence |
| `ENGINE_SNAPSHOT_ENABLED` | `false` | §5 |
| `ENGINE_SNAPSHOT_CLIENT_ENABLED` | `false` | §5 |
| `ENGINE_SNAPSHOT_BASE_URL` | `https://football-uat-engine.onrender.com` | Must be https even when disabled |
| `CASINO_JWKS_URI` | `https://casino-uat-backend.onrender.com/.well-known/jwks.json` | HTTPS |
| `CASINO_JWT_ISSUER` | `casino-uat` | Matches casino UAT issuer |
| `CASINO_JWT_AUDIENCE` | `casino-uat-api` | Requires `football.auth.audience` env override in Sportsbook |
| `CASINO_INTERNAL_BASE_URL` | `https://casino-uat-backend.onrender.com` | HTTPS |
| `FOOTBALL_SERVICE_JWT_KID` | `virtual-football-2026-01` | UAT-only kid |
| `FOOTBALL_SERVICE_JWT_PRIVATE_KEY` | owner-supplied secret | Sportsbook Render env only |
| `FOOTBALL_WALLET_*_RATE_PER_MINUTE` | `480` each | 80% of casino 600/min budgets (`REQ-FB-022`) |
| `football.security.allow-insecure-http` | `false` | No plain-http opt-out |

- **Audience override:** the current Sportsbook `application.yml` hardcodes `football.auth.audience: casino-api`; the implementation changes it to `${CASINO_JWT_AUDIENCE:casino-api}` so `casino-uat-api` is bound in UAT without changing the default for other profiles, with a binding test (Verified current hardcoding; change is design).
- **UAT-specific match durations** are permitted by the owner decision. The 90-minute single-league schedule and single-writer lease requirement (`REQ-FB-005`, ADR-FB-02) remain the production/default behaviour and are covered by Football CI tests (deterministic golden replay and scheduler/lease tests), **not** by hosted UAT. No production default is changed by this ADR.
- **Dockerfiles:** both Football Dockerfiles pin their JDK/JRE base images by digest (tag informational), run non-root, add OCI `revision`/`source` labels from the build SHA, and are built/pushed by digest through the generalised release path. `check_pins` in the release script must verify them.

---

## 9. Pipeline and Provisioning Decision

### 9.1 Four-service catalogue (DevOps / CI-CD, #438)

- Generalise the UAT scripts, workflows, and their tests to a **declarative four-service catalogue** covering release, deploy, rollback, smoke, journeys, and provisioning documentation. The catalogue is backward compatible with the existing two-service (`backend`, `frontend`) configuration and additive for `football-engine`, `football-sportsbook`.
- `uat-release` builds all four images from the exact `main` SHA after verifying the exact-SHA CI gates (`football-engine`, `football-sportsbook`, `football-contracts`, `football-security` plus existing casino checks), pushes by digest, scans and attests all four, and writes manifest v2 (§2.2). Dry-run builds locally without push/attestation, consistent with existing behaviour.
- `uat-deploy` verifies all four attestations, revision labels and run binding, checks all required hooks exist before triggering anything, triggers in the order backend → engine → Sportsbook → frontend, and records all deploy ids and partial failure state. `uat-rollback` reverses the order on the target release set.
- `uat-smoke` stays read-only and adds Football checks: health of the two services, unauthenticated `/v1/matches` and `/v1/bets` return 401, foreign Origin on a Football route returns 403 at the edge, `/v1/internal/**` through the frontend returns 403, Engine snapshot route denies all, docs/OpenAPI and non-health actuator endpoints are not exposed, and rate-limit headers match existing tables where applicable.
- `uat-journeys` extends with a **synthetic Football journey** bound to all four image digests: create/use a synthetic `example.invalid` account (≤ ~10 registrations/run across the run, paced under shared per-IP limits, stop on first 429, no retry), deposit play money, wait for a fixture and odds snapshot within the 5-minute UAT cadence, place a single bet via `/v1/bets`, wait for a `RESULT` settlement cycle, verify the settled bet (`WON`/`LOST`/`VOID`) and reconcile the casino wallet ledger with the bet outcome; evidence artifacts contain digests and run identifiers only, never tokens, cookies, bodies or PII; a run that cannot name all four digests is reported unbound, not pass.
- Existing guards, protected environments, owner approvals, expiry and concurrency (`uat-hosted-ops`), and no-new-schedules rules are unchanged. The ADR-008 §11 item 4 weekly schedule remains open and is not added here.

### 9.2 Owner-manual one-off provisioning runbook (first deploy)

Because no additional spend and no credential expansion are authorised, the first Football deployment is provisioned **manually by the owner** using a documented runbook produced in the implementation work (not by expanding `uat-provision`):

1. Owner creates the Redpanda Cloud Serverless account/cluster (Frankfurt, trial, no card), pre-creates the three topics with exact partitions/retention/cleanup, creates two SCRAM credentials and ACLs, and records the bootstrap endpoint and credentials directly in Render env vars.
2. Owner creates the two Neon databases and four roles in `casino-uat` using the provided SQL (mirroring `db/init/01-roles-and-databases.sql`), sets passwords, and enters connection URLs/usernames/passwords directly into Render.
3. Owner creates the two Render free Frankfurt web services from the first attested GHCR digests (auto-deploy off, health `/actuator/health`), sets their env vars, `/actuator/health`, and sets `FOOTBALL_BACKEND_HOST` on `casino-uat-frontend` before deploying the new frontend digest.
4. Owner generates the UAT-only Service JWT key pair, places the private key in the Sportsbook Render env and the public key in the casino backend UAT client configuration (only when §7 gate is met).
5. Owner sets the two GHCR packages public, creates the two Render deploy hooks, and stores them as secrets on protected environment `uat`.
6. Owner updates the existing service env vars/digests for `casino-uat-backend` and `casino-uat-frontend` through governed deploy flows.
- The existing `uat-provision` API workflow and its allowlist/keys are **not** extended; the owner's Render/Neon account keys are not added to any new environment; `uat-provision` remains scoped to the original two casino services and its documented key-lifetime rules.
- The runbook includes a dry-run/checklist step, least-privilege verification of roles/ACLs, and a teardown checklist extension (§12).

---

## 10. Ownership and Coordination

| Area | Files / artefacts | Owner | Coordination |
| --- | --- | --- | --- |
| This ADR | `casino/adr-009-hosted-uat-football-extension.md` | Software Architect | Reviewed by Code Reviewer + Security Reviewer; owner merges. ADR-008 and its §12 are not edited |
| Shared UAT platform | `.github/workflows/uat-*.yml`, `casino/scripts/uat/*`, shared release/deploy/rollback/smoke/journeys/provision docs and tests, manifest v2 catalogue | DevOps / CI-CD | One shared-platform item ([#438](https://github.com/gnovoab/ai-task-board/issues/438)); one platform change at a time; sequence after current shared claims (e.g. #334 / PR #125 and respect the active claim, e.g. #427) |
| CASINO backend UAT | `application-uat.yml`, `UatStartupValidator`, `InternalSecurityProperties`, `SecurityConfig`, related tests | CASINO backend developer | Only the conditional change in §7; no unrelated backend changes |
| CASINO frontend UAT | `casino/frontend/nginx/*`, `Dockerfile`, frontend image tests | CASINO frontend developer | Only the nginx/guard/verify/test changes in §6; no React change |
| Football runtime | `virtual-sports/football/**` `application-uat.yml`, UAT guard, config docs/matrix, Dockerfiles, binding tests | Football backend developer | No shared UAT or casino files edited; follows ADR-FB-01/04/05/10 |
| Slots lane | ADR-008 §12 amendment in [PR #152](https://github.com/gnovoab/online-casino/pull/152); future catalogue entry | Slots lane | Its §12 is not modified here; shared catalogue must remain extensible for `slot-engine` without conflicting edits |
| Governance / board | Issues, board fields, verdict publication | `task-coordinator` / Project Coordinator | Agents do not write the board directly |

- No concurrent edits to shared files across the CASINO, Slots and Football lanes; no competing deployments. The shared `uat-hosted-ops` group serialises all deploy, rollback and provisioning work.
- The Slots PR #152 already touches `casino/adr-008-hosted-uat-topology.md`; this ADR deliberately avoids that file so the CASINO lane's ownership and Slots' amendment do not collide.
- Football work items create or modify only `virtual-sports/football/**` and this ADR. They do not edit shared UAT files (`.github/workflows/uat-*.yml`, `casino/scripts/uat/*`, shared runbooks) or CASINO backend/frontend files.

---

## 11. Estimation Challenge and Deferred Scope

### 11.1 Bottom-up estimate (Proxy: engineering judgement, not measured)

The owner asked to challenge the proposed 7–17 engineer-day estimate and find the simplest sustainable path reusing existing CASINO UAT capabilities.

| Workstream | Estimate (engineer-days) |
| --- | --- |
| Shared platform: generalise scripts/workflows/tests to four-service catalogue, manifest v2, hooks, rollback/smoke/journeys catalogue | 2.0–3.0 |
| Casino backend: conditional UAT internal-wallet config, per-client enabled flag, strict `UatStartupValidator`, caps/keys tests, smoke direct/edge checks | 1.0–1.5 |
| Casino frontend: nginx Football locations, `FOOTBALL_BACKEND_HOST` guard/verify/tests, edge internal deny | 0.75–1.25 |
| Football: UAT profile + fail-closed guard, config docs/matrix, binding tests, digest-pinned Dockerfiles with labels | 1.5–2.5 |
| Provisioning: Neon SQL/roles, Redpanda topics/ACLs/creds, owner runbook, env wiring | 1.0–1.5 |
| Verification: Football journey, smoke extensions, rollback dry run, teardown checklist | 1.25–2.75 |
| **Total standalone** | **7.5–12.5** |

- **Minimum viable playable path:** approximately **8–10 engineer-days**, concentrating on the shared catalogue, Football UAT profile, minimal journey and manual provisioning.
- **Marginal cost with shared multi-service UAT platform reused (CASINO and Slots platform work included elsewhere):** approximately **4–7 engineer-days**.
- The earlier 17-day upper figure is optional-scope inflation; nothing above requires it to prove the playable experience.

### 11.2 Deferred optional scope

Snapshot reader Service JWT minting and snapshot bootstrap/gap recovery; `uat-provision` API extension and allowlist/key expansion; automated seed/reset; backoffice control plane or replay endpoint; live in-play odds (Slice 2); extra React UI work beyond existing Football page; per-product workflows/environments/schedules; weekly journey schedule; mTLS; automated key rotation.

---

## 12. Security Boundaries, Residual Risks and Teardown Additions

| Risk / item | Posture / mitigation | Label | Acceptance / owner |
| --- | --- | --- | --- |
| Public reachability of `football-uat-engine` and `football-uat-sportsbook` Render URLs | Direct `*.onrender.com` URLs are internet-reachable (Render edge), bypassing nginx edge. Engine: only `/actuator/health` and disabled snapshot routes (deny-all) exposed; docs/metrics off. Sportsbook: player APIs require valid player JWT (RS256 verified against casino JWKS), player-keyed rate limits, fail-closed validation, synthetic data only; no internal wallet paths on Sportsbook | Proxy (design); Unavailable until hosted probes | Covered by ADR-008 direct-path posture and owner decision #435; no public exposure of internal APIs authorised beyond R1 |
| **R1 — public Render backend URL reachability of internal wallet `/v1/internal/**`** when enabled | Direct backend URL bypasses nginx edge `/v1/internal/**` deny and Origin gate. Protected by Service JWT RS256, exact `virtual-football` client allowlist, `allowed-game-ids: [virtual-football]`, explicit caps, 600/min per-service budgets, 60% bulkhead, 401/403 deny-all, `Cache-Control: no-store`, synthetic data, short window. Security Reviewer assesses **Medium** | Proxy (design); Unavailable until enabled probe | **Explicit scoped owner acceptance pending**; recorded before enablement; until then internal services stay disabled |
| Kafka vendor trust, availability and trial | Redpanda Cloud Serverless, AWS eu-central-1, `$100`/30-day trial credit, no card, 30-day time-box; per-service SCRAM credentials + ACLs; synthetic data only | Proxy / Unavailable until account | Owner creates account; if trial terms differ or window insufficient, escalate expenditure decision; never purchase |
| Free-tier limits, cold starts, instance-hours | Now four Render free web services share the account's free instance-hour pool; cold starts on idle; exhaustion can suspend services including casino; best-effort UAT | Proxy (vendor docs, not tested) | Owner notified if free limits insufficient; no paid upgrade |
| No snapshot recovery | Sequence gaps fail closed and need operator recovery; retention 7 d vs gap; no reader JWT | Verified (design/config); Proxy (Kafka retention); Unavailable (hosted gap) | Recorded limitation for first playable UAT |
| Shared per-IP buckets | ADR-008 §4.3 unchanged: frontend path per-IP limits are global across testers; journeys paced, stop on 429; Football placement/read limits are player-keyed | Verified (ADR-008); Unavailable (probes) | Accepted R-UAT-RL1 in #244 |
| Secrets handling | Render env vars owner-set; Football DB/Kafka/Service JWT secrets only in Render env; casino public key only in casino env; two Render deploy hook URLs as secrets on existing `uat` env; no account-wide keys copied; no secrets in repo/logs/artifacts | Verified (design); Unavailable until provisioned | Owner controls creation, rotation, revocation; no credential expansion of `uat-provision` |
| UAT window expiry 2027-01-05 | Existing `UAT_ENABLED`/`UAT_EXPIRES_ON` guard and backstop 2027-01-31 unchanged; Redpanda trial may expire independently; pull-based renewal; no schedule | Verified (guard policy) / Unavailable (trial date) | Owner renews in writing or lets expire; coordinator raises at ≤5 days |
| **Teardown additions** | In addition to ADR-008 §7.3: delete 2 new Render services; delete Neon project (which removes `football_engine`, `football_sportsbook` and 4 roles); delete Redpanda cluster/account/topics; delete 2 deploy hooks and related env values; owner may delete/hide GHCR `football-engine`/`football-sportsbook` packages and their attestations; Sigstore transparency-log attestations are permanent and cannot be deleted | Proxy (runbook) / Verified (attestation permanence, ADR-008 §7.3) | Owner-only teardown; checklist extended in implementation runbook |
| Shared UAT component collision with Slots/CASINO | One shared platform change at a time; ADR-008 untouched by this ADR; Slots §12 remains in PR #152 | Verified (PR metadata) | DevOps/CI-CD owns shared files; coordinator sequences |

---

## 13. Evidence Ledger and Alternatives

### 13.1 Evidence ledger

| Claim | Label | Source |
| --- | --- | --- |
| Owner decision of 2026-12-23 and constraints | Verified (recorded) | [ai-task-board#435 body](https://github.com/gnovoab/ai-task-board/issues/435) |
| 13-item technical resolution (topology, DB, Kafka, snapshot, routing, internal wallet, runtime, provisioning, ownership, verification, estimate) | Verified (recorded) | [#435 comment 7994420898](https://github.com/gnovoab/ai-task-board/issues/435#issuecomment-7994420898) |
| ADR-008 platform, guards, approvals, expiry, teardown, synthetic accounts | Verified | [`casino/adr-008-hosted-uat-topology.md`](adr-008-hosted-uat-topology.md) |
| Slots lane owner decisions D1–D4 and open ADR-008 §12 amendment in PR #152 | Verified (PR metadata and body; not merged) | [ai-task-board#428](https://github.com/gnovoab/ai-task-board/issues/428), [online-casino PR #152](https://github.com/gnovoab/online-casino/pull/152) |
| Football service boundaries, separate DBs/roles, 90-minute schedule, deterministic clock | Verified | [`virtual-sports/football/architecture.md`](../virtual-sports/football/architecture.md) (§2, §3, §5.1, §5.6; ADR-FB-01/02/10) |
| Kafka topics, partitions, retention, auto-create defaults, outbox/relay design | Verified (config/docs) / Proxy (vendor limits) | [`virtual-sports/football/configuration.md`](../virtual-sports/football/configuration.md), [`docs/config-matrix.md`](../virtual-sports/football/docs/config-matrix.md) |
| Snapshot API auth requirements and disabled deny-all behaviour | Verified (design/config) | architecture §5.5 (ADR-FB-05), Engine `SnapshotProperties` |
| Current `application-uat.yml` has `internal-services.enabled: false`; current `UatStartupValidator` rejects enabled=true; no per-client `enabled` flag exists yet | Verified | `casino/backend/src/main/resources/application-uat.yml`, `casino/backend/src/main/java/com/gnovoab/casino/shared/security/UatStartupValidator.java`, `InternalSecurityProperties.java` |
| Current frontend nginx `/v1/` has Origin gate, TLS verify, header stripping, shared headers; no Football route; no explicit `/v1/internal/**` edge deny; `FOOTBALL_BACKEND_HOST` does not exist | Verified | `casino/frontend/nginx/casino.conf.template`, `05-casino-guard.sh`, `25-casino-verify.sh`, `Dockerfile` |
| Current `football.auth.audience` is hardcoded `casino-api`; wallet pacing defaults 480/min; snapshot base URL requires https outside `dev` | Verified | Football `sportsbook` `application.yml`, `configuration.md`, `config-matrix.md` |
| Current `uat-release`/deploy are two-image, fixed to backend/frontend only | Verified | `casino/scripts/uat/uat-release.sh`, `uat-deploy.sh`, `.github/workflows/uat-*.yml` |
| Current Football Dockerfiles do not pin base images by digest and have no OCI revision labels | Verified | `virtual-sports/football/*/backend/Dockerfile` |
| Render free-tier cold starts/limits; Neon endpoint shape; Redpanda trial terms and `$100`/30-day credit; Render/Neon vendor behaviour | Proxy / Unavailable until account and hosted probe | Vendor documentation (not tested on project accounts) |
| Internal wallet R1 severity Medium | Verified (recorded as Security Reviewer assessment) | #435 technical record; to be re-confirmed by Security Reviewer on the enabling PR |
| Engineer-day estimates | Proxy | Engineering judgement, not measured |

### 13.2 Alternatives considered and rejected

| Option | Why rejected |
| --- | --- |
| Amend ADR-008 directly with a Football annex | Conflicts with the Slots lane's open ADR-008 §12 amendment in PR #152 and violates single-owner coordination for the shared file; a reference extension (this ADR) keeps ADR-008 stable and avoids conflicting edits |
| Separate per-product release/deploy/rollback workflows or environments | Duplicates guard logic and protected environments, multiplies owner approvals, risks concurrent deployments of shared services; generalising the existing catalogue reuses tested controls and the `uat-hosted-ops` group |
| Self-host Kafka on Render/Neon | No free managed Kafka; self-hosting needs a Render service/instances and storage, risking spend and operational burden; no extra expenditure authorised; Redpanda serverless trial is the zero-spend candidate |
| Kafka-less transport or embedded broker/DB polling | Violates ADR-FB-03/04/06 ordering, outbox relay, partition and quarantine/DLQ semantics; Kafka is required |
| Enable snapshot recovery in first playable UAT | Requires reader Service JWT minting that is not built; a static bearer token cannot pass ADR-FB-05 verification; adds key management and secrets; disabled with a documented fail-closed limitation |
| Cross-origin browser calls to Sportsbook Render URL | Breaks ADR-005 same-origin cookie design, needs CORS and CSP changes, exposes another public origin and an extra edge path; same-origin nginx proxy reuses the existing security snippet |
| Separate Neon project for Football | Adds project/free-tier and operational overhead, another credential/endpoint and teardown step; same `casino-uat` project with separate databases and least-privilege roles already isolates services per ADR-FB-01 |
| Expand `uat-provision` API allowlist/keys for Football | No credential expansion is authorised; owner-manual one-off runbook preserves least privilege and existing key-lifetime rules |
| Enable internal wallet for `slot-engine` or multiple clients in UAT | Not authorised by owner decision or Slots D1–D4; per-client `enabled` flag with `slot-engine` disabled and strict validator keeps the allowlist to `virtual-football` only |

---

## 14. Open Conditions and Owner-Only Actions

None of the following is decided or claimed complete by this ADR:

1. **R1 scoped owner acceptance is pending.** The Code Owner must explicitly accept the residual risk of the public Render backend URL reachability of `/v1/internal/**` once internal services are enabled. Until recorded, `casino.security.internal-services.enabled` remains `false` in UAT.
2. **Redpanda Cloud signup and terms.** Owner creates the account/cluster/topics/credentials/ACLs; confirms Frankfurt region, trial credit, no-card and 30-day window; if the window is too short or no zero-cost qualifying broker exists, the coordinator escalates as an expenditure decision; no purchase.
3. **Render and Neon setup.** Owner creates the two Render services, the two Neon databases and four roles, sets all Render service env vars (including `FOOTBALL_BACKEND_HOST` before frontend deploy), and generates/places the UAT-only Service JWT key pair if/when §7 is enabled.
4. **GitHub secrets and hooks.** Owner creates the two Render deploy hooks and stores `UAT_RENDER_FOOTBALL_ENGINE_HOOK` and `UAT_RENDER_FOOTBALL_SPORTSBOOK_HOOK` as secrets on environment `uat`; no new environment or account key.
5. **GHCR visibility.** Owner sets `football-engine` and `football-sportsbook` packages public after first publish.
6. **UAT expiry renewal.** Initial `UAT_EXPIRES_ON=2027-01-05` applies to all Football operations; if the first deploy slips or Football needs longer, the owner renews in writing (backstop 2027-01-31); no scheduled reminder workflow is added (pull-based check remains).
7. **Approvals and merges.** Every protected-environment approval (deploy, rollback, release, journeys where applicable) and every merge is an owner-only action; agents never approve or merge. The ADR itself needs Code Reviewer + Security Reviewer review and Code Owner sign-off; no approval is claimed.
8. **No individual owner approval for D1–D14.** Technical choices in this ADR are delegated under the 23 December 2026 decision; only business decisions, additional expenditure, material residual security risk (R1) and mandatory owner-only actions are escalated.
9. **Slots coordination.** PR #152 (§12) remains the Slots lane's amendment; the shared four-service catalogue must be generalised without editing that file; owner merges each in its own lane.
10. **Deferred scope** in §11.2 is not approved by this ADR and would require separate tasks/decisions.
11. **Existing open ADR-008 items** (P3 probe outcome, rollback-limit wording, weekly journey schedule) are unaffected and remain for the Code Owner; no schedule is introduced here.

---

## 15. Supersession

- **Supersedes:** none.
- **Superseded by:** none.
- **Extends:** [`ADR-008`](adr-008-hosted-uat-topology.md) by reference only. ADR-008 is not edited by this ADR; its §12 amendment, if merged from PR #152, remains separately owned by the Slots lane.
- **Related ADRs and contracts:** ADR-FB-01/03/04/05/06/07/08/10/11 in [`virtual-sports/football/architecture.md`](../virtual-sports/football/architecture.md); `REQ-FB-004`, `REQ-FB-005`, `REQ-FB-009`, `REQ-FB-011`, `REQ-FB-016`, `REQ-FB-022`, `REQ-FB-029`, `REQ-FB-030` in [`virtual-sports/football/requirements-phase-1.md`](../virtual-sports/football/requirements-phase-1.md).
