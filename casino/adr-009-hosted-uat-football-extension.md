# ADR-009: Hosted UAT Football Extension (Engine and Sportsbook on the ADR-008 Platform)

- **Status:** Proposed (revised for cross-lane compatibility under the 23 December 2026 Owner directive "Shared CASINO UAT integration" and the agreed `#451` Slots/Football clarifications; pending Code Reviewer, Security Reviewer and Code Owner review on the same head SHA, and Architect/Security/Principal review of any wallet implementation. No approval is claimed). Internal-wallet enablement under §7 remains conditional and requires the consolidated owner acceptance in §7.1 before it is switched on.
- **Date:** 23 December 2026.
- **Author Role:** Software Architect (`agents/02-design/architect.md`), working from the technical resolution on `ai-task-board#435`, the cross-lane agreement and `#451` clarifications recorded on `#240/#435/#451`, and the ADR-008 baseline.
- **Work Item:** [ai-task-board#437](https://github.com/gnovoab/ai-task-board/issues/437); owner decision and technical record: [#435](https://github.com/gnovoab/ai-task-board/issues/435), including [comment 7994420898](https://github.com/gnovoab/ai-task-board/issues/435#issuecomment-7994420898); shared contract: `#240/#435/#451`; ADR-008 §12 in [online-casino PR #152](https://github.com/gnovoab/online-casino/pull/152) requires re-alignment to `#451` before being cited as the revised contract (see §1.2).
- **Supersedes / Extends:** Extends [`ADR-008`](adr-008-hosted-uat-topology.md) **by reference** and records the agreed `#451` target shared multi-game hosted-UAT contract (to be reflected in ADR-008 §12 after PR #152 re-alignment). PR #152 currently contains the earlier Slots-only §12. Supersedes nothing; does not edit ADR-008 or its §12.
- **Scope:** Football-specific hosted UAT extension only: free-tier Render (Frankfurt) + Neon project `casino-uat`, zero-spend Kafka trial, synthetic accounts, play money, owner-invited testers. The agreed shared platform target rules (`#451`: 5 services in release groups, two-client wallet, unified provisioning, edge, capacity) are to be reflected in ADR-008 §12 after PR #152 re-alignment; this ADR records only Football-specific parameters. Not a production architecture and not a change to production defaults.

Evidence labels follow `docs/metrics.md` in the framework repository and ADR-008: **Verified** (checked in this repository at PR base or recorded on the linked issue/PR), **Proxy** (indirect evidence, vendor documentation, or design not yet built), **Unavailable** (cannot be known until accounts, hosted deploy or probes exist). Render, Neon and Redpanda behaviour is Proxy or Unavailable until hosted probes.

## 1. Context and Problem

### 1.1 Owner decisions and shared-cross-lane constraint

On 23 December 2026 the Code Owner approved extending hosted UAT to a **fully playable Football experience** (Engine, Sportsbook, frontend integration, synthetic betting, settlement, wallet reconciliation), recorded in [ai-task-board#435](https://github.com/gnovoab/ai-task-board/issues/435): retain Render and Neon; **no additional expenditure**; zero-spend viable Kafka; synthetic accounts/play money only; internal wallet approved **in principle** subject to security controls and independent review (no blanket approval for public internal APIs, credential expansion or weakened controls); practical UAT match durations; preserve merge/deploy/security governance; coordinate shared UAT ownership with CASINO and Slots lanes. The 13-item technical resolution is [comment 7994420898](https://github.com/gnovoab/ai-task-board/issues/435#issuecomment-7994420898).

The 23 December 2026 Owner directive "Shared CASINO UAT integration" additionally requires **one hosted UAT where Slots and Football coexist concurrently and use the shared casino wallet securely; neither game's implementation, deployment, security configuration or release process may disable, replace or compromise the other game or existing CASINO capabilities**, and temporarily holds PRs #152/#155/#157/#163 pending compatibility assurance. The specialist cross-lane assessments and agreed contract are recorded on `#240/#435`, with `#451` clarifications. This revision aligns ADR-009 to the agreed `#451` target contract; ADR-008 remains the platform baseline, and its §12 in PR #152 must be re-aligned to `#451` in coordination before being cited as the revised shared contract. Until then this ADR records the agreed target contract pending #152 revision and does not edit ADR-008.

### 1.2 Relationship to ADR-008 and the `#451` target contract (pending §12 re-alignment)

One shared UAT platform exists: one Render workspace, one Neon project `casino-uat`, one release/deploy/rollback governance path, and one `uat-hosted-ops` concurrency group. ADR-008 remains the platform baseline; ADR-008 on `main` has **no §12**, and PR #152 at head `4877bb2` still has the earlier Slots-only §12 (one client `slot-engine`, `SLOT_BACKEND_HOST` required at startup, 3-image release, S2/S3 open). The `#451` clarifications (board `#451/#240/#435`) govern the agreed shared contract; **Slots PR #152 must be re-aligned to them in coordination before being cited as the revised §12**. Until then this ADR records the agreed target contract pending #152 revision. In this ADR, "target §12.x" means the agreed `#451` target content to be reflected in ADR-008 §12 after re-alignment, not current PR #152 text. The target rules are:

- **5-service topology and release groups:** `casino-backend`, `casino-frontend`, `casino-slot-engine`, `football-engine`, `football-sportsbook`, grouped for release/deploy/rollback as **casino / slots / football**. Per-group deploy/rollback leaves other groups' digests unchanged; one group's CI/scan failure does not block another; no rollback of casino backend to a PR-163-style/incompatible image unless affected game services are suspended; the release-groups follow-up lands after the #157 baseline, **no UAT release dispatch before that follow-up**, and #162 docs are updated after (target §12).
- **Two-client UAT wallet (`#451`):** `slot-engine` and `virtual-football`, both off by default with each client's own switch; casino starts with neither/either/both known clients on; unknown clients rejected; per-client operation allow-lists, caps, rate budgets and independent flags; global switch is platform kill switch; TTL 60 s/skew 30 s (target §12.3).
- **One owner-manual fixed-SQL provisioning runbook** for all game databases/roles and resources; `uat-provision` is **not** expanded and no account-key/credential expansion is authorised; target contract withdraws Slots PR #152 §12.6 S2/S3 (currently still open in PR #152; to be applied when #152 is re-aligned); fail-closed isolation checks; waiver #245 renewal S1 remains an owner item (target §12.4/§12.6).
- **Combined same-origin nginx edge** with 5-variable filter including `FOOTBALL_BACKEND_HOST` and `SLOT_BACKEND_HOST` (hosts optional at startup even in UAT; empty host returns per-game 502 only; a set host must match the pinned Render shape exactly), `/v1/slots/` and Football routes, `/v1/internal/**` edge 404 deny and semicolon/path-parameter rejection (target §12.9).
- **Capacity and keep-warm:** 5 Render free services share the workspace 750 instance-hours/month; 4 Neon databases (`neondb`, `slot_engine`, `football_engine`, `football_sportsbook`) share project 100 compute-hours/month; Football Engine sleep/feed continuity uses a bounded keep-warm design subject to owner capacity decision (target §12.10, §4.5).
- **Consolidated R1/ADR-006 TM-M1 owner acceptance** covering both clients before wallet-on (target §12.3); committed UAT `casino.security.internal-services.enabled=false` until the owner-accepted wallet-on release.
- **Shared acceptance criteria AC-SHARED-1..8** recorded on `#240/#435` and confirmed by `#451`: (1) single 5-service/4-DB topology with independent casino/slots/football release groups and digest-bound deploys; (2) combined edge routes, optional hosts (empty = 502, set = pinned exact), edge deny 404 + semicolon/traversal rejection, Origin/header/cookie isolation; (3) two-client wallet both off by default with individual switches, neither/either/both on at casino start, unknown rejected, committed UAT global disabled until acceptance; (4) per-client policies — Slots kid/classic-3reel/ops/caps 1000-250000/60-min, Football kid/ops/caps 10000-1000000 (lower if Security/Architect confirm)/120-min budget/96-min pacing, TTL 60/skew 30, keys distinct across clients/player, per-client max 2 of 3 bulkhead permits (pool 5/ratio 0.60 pinned); (5) AC-2 failure isolation — missing/blank key for one enabled client does not stop casino/other client (client unavailable 503), disabled known client 503 Problem `SERVICE_UNAVAILABLE` after `iss`, wrong key 401, unknown/shared keys/excess limits fail closed; (6) shared controls (body ≤8192, no-store, CORS/CSP unchanged); (7) release groups/rollback guard/per-group CI independence, no release dispatch before release-groups follow-up after #157 baseline, unified owner-manual provisioning with no `uat-provision` API/key expansion; (8) joint smoke/journey evidence tied to active release-group digests, bounded Football keep-warm subject to capacity decision, owner-only teardown and expiry.

This ADR does not edit ADR-008 or PR #152 and does not duplicate/override the agreed target rules where Football adds no specific parameter; PR #152 re-alignment remains required.

### 1.3 Guardrails identical to ADR-008

All ADR-008 platform guardrails and governance apply unchanged to every Football operation:

- **Fail-closed window guard:** `UAT_ENABLED` and `UAT_EXPIRES_ON`, `refs/heads/main` check and expiry backstop (ADR-008 §7.2); initial expiry 2027-01-05, pull-based renewal, no schedule/daemon.
- **Protected environments and owner approvals:** existing `uat`, `uat-data`, `uat-provision`, `uat-release`; owner remains required reviewer; agents never approve; admin bypass off; branch rules unchanged (ADR-008 §7.1, §7.1.1). No new environment.
- **Concurrency:** shared `uat-hosted-ops` group (cancel-in-progress off) for deploy/rollback/seed-reset/provisioning; journeys keep `uat-journeys`, smoke keeps `uat-smoke`. No competing deployments.
- **Same-artefact promotion:** images built from `main`, pushed by digest to public GHCR, scanned, attested and verified by digest before use (ADR-008 §6, F4/F5); tags are pointers only.
- **Synthetic accounts:** ADR-008 §7.5 unchanged (`example.invalid`, generated fields, `casino-uat` only, about ≤10 registrations/run, paced, accounts stay until teardown, no secrets in workflow).
- **Smoke stays read-only; teardown owner-only:** ADR-008 §7.3 order extended for Football in §12 below.

## 2. Football Topology, Release and Rollback (Shared Rules in the `#451` Target Contract)

### 2.1 Render services, images and package visibility

- Football adds two Render **free-plan Frankfurt** web services: `football-uat-engine` and `football-uat-sportsbook`, one instance each, deployed **by digest** (`image@sha256:<digest>`), auto-deploy off, health `/actuator/health`. They join the shared 5-service topology; `casino-uat-slot-engine` is the third new service owned by the Slots lane/target contract.
- `casino-uat-backend` and `casino-uat-frontend` are reused on the same workspace with new digests (backend gains conditional shared-wallet config §7; frontend gains shared edge routes §6). New public GHCR packages `ghcr.io/gnovoab/football-engine` and `ghcr.io/gnovoab/football-sportsbook` are created; visibility is owner action (§14).
- All new services/resources are created by the owner under the shared manual runbook (§9.2); `uat-provision` is not expanded (no allow-list, API or credential expansion).

### 2.2 Release groups, manifest and Football gates

- Per the agreed `#451` target contract (to be applied to ADR-008 §12 after PR #152 re-alignment), images are built by digest from exact `main` SHAs with build-provenance attestations from `uat-release.yml` on `refs/heads/main` and OCI `revision` labels. Releases are grouped as **casino** (`casino-backend`, `casino-frontend`), **slots** (`casino-slot-engine`) and **football** (`football-engine`, `football-sportsbook`); per-group deploy/rollback leaves other groups' digests unchanged. The release-groups follow-up lands **after the #157 baseline**; no UAT release dispatch before that follow-up and #162 docs are updated after (shared platform owns the manifest/group schema).
- **Football-specific required CI gates** on the exact SHA are existing `football-ci.yml` jobs `football-engine`, `football-sportsbook`, `football-contracts`, `football-security`; a failed/missing Football gate blocks Football publishing only, not casino or slots. Football Dockerfiles pin every external `FROM` by digest (JDK/JRE), run non-root and carry OCI `revision`/`source` labels (implementation PRs #441; #159/#160), so F5 binding and `check_pins` work.
- **Football hooks** `UAT_RENDER_FOOTBALL_ENGINE_HOOK` and `UAT_RENDER_FOOTBALL_SPORTSBOOK_HOOK` are owner-created secrets on existing protected `uat` (five hooks stored overall: backend, frontend, slot, football-engine, football-sportsbook). Hooks for the active release group's services are shape-validated and required before any trigger, never printed. No new workflows, environments or schedules; shared platform changes are owned via #438/#442/#443.

### 2.3 Deploy and rollback order, release-group and rollback guards

- **Deploy order:** per release group; when deploying the full UAT, shared order is `casino-uat-backend` → `casino-uat-slot-engine` → `football-uat-engine` → `football-uat-sportsbook` → `casino-uat-frontend`. Backend first so wallet/JWKS/CORS exist; Engine before Sportsbook so feed topics produce before consumption; frontend last. A group's deploy never changes another group's digests.
- **Rollback order:** reverse within the group (full rollback: frontend → Sportsbook → Engine → slot-engine → backend), leaving other groups' digests unchanged. Rollback runs only after owner approval, never automatically (ADR-008 §6), and never reverts schema (ADR-008 provisional rollback limit, §11 item 3). **Rollback guard:** no rollback of casino backend to a PR-163-style/incompatible image unless affected game services are suspended first.
- **Suspension preflight (shared, applies to Football):** before any rollback trigger that changes casino backend compatibility or client/route enablement, compare current and target enabled clients/routes. If the target backend closes internal services or removes/denies a client or route, the owner confirms and suspends each **affected game wallet service** (including `football-uat-sportsbook` when `virtual-football` or its refunds/route set would be denied) before the rollback; pending Football payouts would otherwise reach `RECONCILIATION_REQUIRED` and not be retried. Resume only once a compatible backend runs. Group target digests are explicit; no silent mixed-version rollback.
- Partial deploy/rollback failure records the partial state and stops; no automatic continuation or rollback. Failed smoke requires owner approval to roll back.

### 2.4 Degradation summary (one line per dependency)

| Dependency | Slow | Down | Stale / error |
| --- | --- | --- | --- |
| `football-uat-engine` | Scheduler/relay lag; Sportsbook TTL blocks expired odds | No new fixtures/odds/results; Sportsbook read model fails closed on TTL; outbox backlog in Engine DB | Duplicate/out-of-order handled by `sequenceNumber` fencing (`REQ-FB-009`); snapshot recovery disabled (§5) |
| `football-uat-sportsbook` | Player reads/placement slow; UI waits/errors | No new bets or reads; existing bets and `settlement_outbox` stay durable in `football_sportsbook`; Kafka consumer catches up on restart from committed offsets | Placement returns fail-closed error; no fabricated `OPEN` state (`REQ-FB-017`) |
| Kafka (Redpanda trial) | Consumer lag; TTL expires stale odds; betting fails closed | Engine outbox backlog durable; Sportsbook consumer pauses/retries; existing bets unsettled until restored; no spend incurred | Dedup and fencing unchanged; trial expiry or outage blocks feed progression (fail closed) |
| `casino-uat-backend` | Wallet calls slow; bounded retries then `WAGER_UNKNOWN` / pending settlement | Placement/settlement fail closed or queue; `WAGER_UNKNOWN` reconciliation deferred; no fabricated balances | Ambiguous debit/credit reconciled read-only or retried with same idempotency key (ADR-006/007) |
| Neon `casino-uat` | Cold-start latency up to configured timeouts; pool pressure | Services fail closed; retry after warm-up | Flyway validate at start; no partial writes |
| Snapshot API (disabled) | Not called | Not called | Any sequence gap is fail-closed and needs operator recovery (§5) |

## 3. Database Decision (Football Parameters; Shared Runbook)

- **Project and unified runbook:** same Neon project `casino-uat` (no second project); Football adds databases `football_engine` and `football_sportsbook`. Existing `neondb` and Slots `slot_engine` are untouched. No cross-database grants, foreign keys or shared roles (ADR-FB-01). One owner-manual fixed-SQL runbook covers **all game databases/roles** (Football plus Slots); `uat-provision` API/key expansion is withdrawn/not authorised (target contract withdraws Slots PR #152 §12.6 S2/S3; currently still open in PR #152 pending re-alignment), and waiver #245 renewal (S1) remains an owner item (§14).
- **Roles:** four new least-privilege Neon roles: `football_engine_flyway` (owner/DDL for `football_engine`), `football_engine_app` (runtime DML), `football_sportsbook_flyway` (owner/DDL for `football_sportsbook`), `football_sportsbook_app` (runtime DML only).
- **Grants:** mirror `virtual-sports/football/db/init/01-roles-and-databases.sql`: revoke database/schema `PUBLIC`; grant `CONNECT` only to the matching pair; Flyway role owns schema objects; runtime role gets `USAGE` on schema plus default `SELECT/INSERT/UPDATE/DELETE` on tables and `USAGE, SELECT` on sequences, no DDL. The init script is for local Compose; hosted SQL is a reviewed fixed file executed once by the owner under the shared manual runbook (§9.2/target §12.4), with passwords generated by owner and entered directly into Render env vars, never committed/logged.
- **Isolation check:** before any secret goes to Render, the owner/job confirms each Football role can open only its own database and cannot connect to `neondb`, `slot_engine`, or the other Football database; mismatch fails closed. Connection contract: direct non-pooler Neon endpoint, `sslmode=verify-full`, `sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory`, no `spring.flyway.url` override (Flyway uses `spring.datasource.url` with `FLYWAY_USER`/`FLYWAY_PASSWORD`). Per-service UAT guards enforce host/params/forbidden keys (§8); Hikari cold-start timeouts mirror casino UAT.
- **Teardown:** deleting Neon project `casino-uat` removes all four databases (`neondb`, `slot_engine`, `football_engine`, `football_sportsbook`) and roles; no automated delete call; teardown owner-only.

## 4. Kafka Architecture Decision (Football-Specific)

### 4.1 Kafka is required

Kafka is mandatory; no alternative transport is selected or permitted for the Football feed. Engine-to-Sportsbook ordering, outbox relay, per-`seriesId` partitioning, consumer dedup, quarantine buffer and DLQ semantics are defined by ADR-FB-03/04/06 on Kafka topics. Removing Kafka would require a different architecture (rejected §13).

### 4.2 Selected zero-spend candidate

- **Selected:** **Redpanda Cloud Serverless** in AWS `eu-central-1` (Frankfurt), vendor `$100`/30-day trial credit, **no card on file**, strictly time-boxed to 30 days or the UAT window, whichever is shorter.
- **Vendor terms and account behaviour are Proxy/Unavailable** until the owner creates the account. If trial terms do not match (card required, credit insufficient, no Frankfurt region, no qualifying zero-cost broker), implementation stops and the coordinator escalates to the Code Owner as an **expenditure decision**; the team never purchases or switches to a paid plan. If trial window is shorter than the required UAT window (expiry 2027-01-05 or renewal), owner approves expenditure or accepts early Football feed end; no silent charges.

### 4.3 Topics, partitions and retention (ADR-FB-04)

| Topic | Key | Partitions | Cleanup / retention | Producers / consumers |
| --- | --- | --- | --- | --- |
| `vs.soccer.match-events.v1` | `seriesId` | 6 | `delete`, 7 days (`604800000` ms) | Producer: Engine outbox relay. Consumer: Sportsbook group `virtual-football-sportsbook-v1` |
| `vs.soccer.control.v1` | `competitionId` | 3 | `compact` | Reserved for Slice 2 (`REQ-FB-103`); no Slice 1 producer or consumer |
| `vs.soccer.sportsbook.dlq.v1` | `seriesId` | 6 | `delete`, 7 days (`604800000` ms) | Producer: Sportsbook DLQ relay only; ops tooling, no Sportsbook consumer in Slice 1 |

- Topics are **pre-created by the owner** in the Redpanda console during provisioning (or owner-run CLI step documented in the shared runbook). Auto-creation is **off** at every layer: `KAFKA_ADMIN_AUTO_CREATE=false`, `KAFKA_TOPICS_AUTO_CREATE=false`, `football.kafka.topics.auto-create=false`, vendor `auto_create_topics_enable` disabled. Missing topic fails closed, never silently creates.
- Schema compatibility remains `BACKWARD_TRANSITIVE` in Football CI (`football-contracts`); hosted UAT does not relax it.

### 4.4 Security transport and credentials

- **TLS + SASL SCRAM-SHA-256**, per-service credentials: distinct Engine and Sportsbook credentials/ACLs so one service cannot produce or consume the other's topic set. Engine: produce/describe `vs.soccer.match-events.v1` only; no consumer permission; no control topic until Slice 2. Sportsbook: consume `vs.soccer.match-events.v1` group `virtual-football-sportsbook-v1`; produce `vs.soccer.sportsbook.dlq.v1`; no write on `match-events`. Vendor ACLs owner-created; application auto-create off.
- Credentials and bootstrap endpoint are supplied only as Render env vars on `football-uat-sportsbook`/`football-uat-engine` (owner-only; never GitHub secrets, repo files, logs, evidence or app logs). Services bind Spring Kafka SASL/TLS from env (`KAFKA_BOOTSTRAP_SERVERS`; `SASL_SSL`; `SCRAM-SHA-256`; per-service JAAS/username+password; hostname verification enabled) via `application-uat.yml`; an `ApplicationContextRunner` binding test proves bindings and guard rejection of empty credential, plaintext protocol or disabled hostname check (implementation #441).
- **Rotation/revocation:** owner revokes and re-creates affected Redpanda credential and updates Render env var; no automatic key management.

### 4.5 Engine keep-warm requirement (design point, subject to capacity decision)

- **Requirement:** on free-tier Render, idle sleep (Proxy: after about 15 minutes) pauses the single Engine scheduler/outbox relay and interrupts feed continuity. Football needs a **bounded keep-warm** from Sportsbook while players are active (activity-triggered with bounded window/backoff, stopping when players are idle; no unbounded polling and no bypass of auth/security) so fixtures, odds and settlement remain continuous during active UAT sessions.
- **Design constraint:** Architect/DevOps must design it **within existing services** (Sportsbook/Engine and existing workflows/environments) — no new agents, services, infrastructure, schedules or unbounded polling; implementation is a Football/shared-platform follow-up with tests. Keep-warm is accepted only if the owner capacity decision (§12/§14) allows its Render/Neon consumption; otherwise cold-start/gap limitations are accepted. Evidence: design Proxy; hosted behaviour Unavailable.

## 5. Snapshot Recovery Decision (Disabled for First Playable UAT)

- Snapshot recovery is **off** on both sides: Engine `ENGINE_SNAPSHOT_ENABLED=false` (all Snapshot routes deny-all when false, ADR-FB-05); Sportsbook `ENGINE_SNAPSHOT_CLIENT_ENABLED=false` (`football.feed.snapshot-enabled=false`).
- `ENGINE_SNAPSHOT_BASE_URL` is still set to an **https** Engine URL (e.g. `https://football-uat-engine.onrender.com`) because the invariant rejects non-https outbound URL outside `dev` even when disabled; `football.security.allow-insecure-http=false` (no plain-http opt-out).
- A **static reader token cannot satisfy the Engine verifier**: ADR-FB-05 requires a per-consumer RS256 Service JWT (`iss=sub=virtual-football-sportsbook`, `aud=virtual-football-engine-snapshot`, valid `iat`/`exp`/`nbf`, `jti` UUID, bounded TTL, known `kid`); static bearer strings are rejected `401`. Snapshot client and Engine endpoint remain disabled together.

Consequences:

1. **Bootstrap from Kafka earliest.** Fresh Sportsbook DB (or restart within retention) consumes `vs.soccer.match-events.v1` from earliest retained offset (`auto-offset-reset=earliest`, group `virtual-football-sportsbook-v1`), applying snapshot-equivalent `FIXTURE`/`ODDS`/`RESULT` events in `sequenceNumber` order. Retention 7 days and UAT matches 5 minutes mean first-window events are expected to fit. If consumer starts after topic trimmed before a match's `FIXTURE`, first sequence seen exceeds `last_applied_sequence + 1`.
2. **Sequence gap is fail-closed.** Per ADR-FB-05/architecture §5.5, §6.1, the consumer does not apply out of order or commit the gap offset; partition pauses and alerts. With snapshot recovery disabled there is **no automatic gap-closing path**; recovery requires operator action (runbook: diagnose retention/cause; restart fresh synthetic read model or clear affected synthetic read-model state under owner/DevOps change control, never edit `bets`/`selection_results`/money rows). Accepted limitation for synthetic first playable UAT, recorded §12.
3. **Not enabled:** reader Service JWT minting (Engine reader public key, Sportsbook private key/kid, per-request short-TTL JWT, rotation/config) is deferred follow-up; static token support is not added.

## 6. Routing and UI Integration Decision (Football Slice of Shared Edge)

- **Same-origin nginx proxy** in the existing frontend image; no cross-origin Sportsbook calls. Preserves ADR-005 host-only `SameSite=Strict` cookies, CSP `connect-src 'self'` and edge header/Origin controls.
- **Shared combined edge (`#451` target §12.9; implementation #439/#156):** exact `NGINX_ENVSUBST_FILTER` lists five variables: `BACKEND_HOST`, `FOOTBALL_BACKEND_HOST`, `SLOT_BACKEND_HOST`, `CASINO_ALLOWED_ORIGIN`, `NGINX_LOCAL_RESOLVERS`. `FOOTBALL_BACKEND_HOST` and `SLOT_BACKEND_HOST` are each single Render host labels (`*.onrender.com`, same shape as `BACKEND_HOST`), validated by the startup guard and post-render verify script. **Both game hosts are optional at container startup, including in UAT**; when empty, only that game's routes return 502 (no upstream contact) while the other game and casino routes still work; when set, the host must match the pinned exact lowercase Render shape or startup/verify fails closed. Guard/verify tests cover good, bad, empty and missing values. `/v1/slots/` proxies to `SLOT_BACKEND_HOST` with the same TLS/Origin/header/cookie policy and security headers; no route change to casino `/v1/`.
- **Football exact routes:** `location = /v1/matches` → Sportsbook (query strings retained); `location = /v1/bets` and `location ^~ /v1/bets/` (e.g. `/v1/bets/{betId}`) → Sportsbook. Engine routes (including `/v1/matches/active`, `/v1/matches/{seriesId}/snapshot`) are **not** proxied through frontend; no other Sportsbook route exposed.
- **Edge deny and path hardening:** `/v1/internal` and `/v1/internal/` return edge **404** deny before `/v1/` proxy even with backend settings changed; server-level rejection of literal `;`, percent-encoded/repeatedly encoded `%3B`, and `..;` traversal fails closed before location selection; tests cover encoded letters, `%2F`, `..`, double slashes, double encoding, semicolon/path-parameter variants. The deny covers frontend path only; direct backend reachability is controlled separately (§7).
- **Proxy controls mirror `/v1/`:** existing `$casino_origin_ok` map returns 403 for foreign Origin on Football routes; clear `X-Forwarded-For`, `X-Real-IP`, `Forwarded`, `X-Forwarded-Host`, `X-Forwarded-Proto`, `X-Forwarded-Port`, `X-Forwarded-Prefix`, `X-Forwarded-Ssl`, `X-Forwarded-Server`, `X-Forwarded-By`, `X-Forwarded-User`, `By`, `X-Original-URL/URI/Host/Proto/For/Remote-Addr`; set `Host $football_backend_host`; HTTP/1.1 `Connection ""`; no client forwarding headers injected; `Authorization`, `Idempotency-Key`, `X-Casino-Client` pass; `Cookie` cleared and upstream `Set-Cookie` hidden (Football only); TLS verification `proxy_ssl_server_name on`, `proxy_ssl_name $football_backend_host`, `proxy_ssl_verify on`, depth 3, CA `/etc/ssl/certs/ca-certificates.crt`, TLS 1.2/1.3; security headers from shared snippet hide backend copies; bounded body size (16k), 120 s read/130 s next-upstream timeout, no cache, existing 502/504 JSON error page.
- **No CORS/CSP/React change:** routes are same-origin (`connect-src 'self'`); Football page already calls relative `/v1/matches` and `/v1/bets` at `/football` and `/virtual-sports/football`. Only nginx template/snippet, guard, verify, Dockerfile filter and tests change, producing a new frontend digest. Owner sets `FOOTBALL_BACKEND_HOST`/`SLOT_BACKEND_HOST` on `casino-uat-frontend` when the corresponding game routes are to be enabled; an empty host leaves only that game's routes at 502 (no startup requirement).

## 7. Shared Internal Wallet Integration in UAT (Conditional, Two Clients)

### 7.1 Gate before enablement (all must hold)

`casino.security.internal-services.enabled` stays **`false`** in committed `application-uat.yml` until all conditions below are met and recorded, then flips only in a separate reviewed **owner-accepted wallet-on release**; both clients are off by default and each has its own switch (`#451`):

1. **Consolidated scoped Owner acceptance** of residual risk R1 and the UAT-only ADR-006 `TM-M1` waiver (public direct Render backend URL reachability of `/v1/internal/**`) covering **both** `slot-engine` and `virtual-football` is recorded through the coordinator/task-coordinator under the shared contract (`#240/#428/#435/#451`). It is **pending**, not assumed; no blanket API exposure approval exists.
2. **Shared wallet controls implemented and tested** as specified in §7.2–§7.4 and target §12.3 (including two-client contract, AC-2 failure isolation and per-client limits).
3. **Independent review on the same head SHA:** Architect, Security Reviewer and Principal Developer (Tier 2 auth/secrets) approve the implementation; Code Reviewer review also applies; owner merges. No approval is claimed.

If R1 acceptance or any review fails, the wallet-on release does not happen; Football remains not runnable end-to-end for money movement in UAT while the rest of this ADR stands.

### 7.2 Configuration when enabled (`#451` shared model; target §12.3)

In `casino`'s `application-uat.yml` only, with `require-configured-clients=true`, audience `casino-wallet-internal`, and both known clients configured, each with its **own default-off switch**:

| Client | Default / UAT switch | Allowed game IDs | Caps (wager / payout) | Operation allow-list | Server rate budget | Public key / kid |
| --- | --- | --- | --- | --- | --- | --- |
| `slot-engine` | off; switched independently | `[classic-3reel]` | `1000.00` / `250000.00` | `wagers`, `payouts`, `ledger-entries` (**refunds denied**) | 60/min per route (shared bucket across testers) | `SLOT_ENGINE_PUBLIC_KEY_PEM`, `slot-engine-2026-01` |
| `virtual-football` | off; switched independently | `[virtual-football]` | `10000.00` / `1000000.00` (lower if Security/Architect confirm) | `wagers`, `payouts`, `refunds`, `ledger-entries` | 120/min per route budget; **Sportsbook client pacing 96/min** | `VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM`, `virtual-football-2026-01` |

- **Switches and startup combinations:** both clients are **off by default** (`enabled:false`) and each has its own switch. When the platform switch (`casino.security.internal-services.enabled`) is on, casino starts successfully with **neither, either, or both** known clients enabled; unknown clients are rejected. Disabling one client must not disable the other or CASINO. Global `internal-services.enabled` is the **platform kill switch**; the committed UAT profile keeps it `false` until §7.1 owner acceptance, and the wallet-on release enables it with the chosen per-client switches.
- **Shared controls:** `max-token-ttl-seconds=60`, `clock-skew-seconds=30`, `max-body-bytes=8192`, `bulkhead-max-pool-ratio=0.60` (pool 5 → 3 permits; **per-client max 2 of 3 bulkhead permits**). Per-client rate budgets are bucketed per client so neither starves the other; Football replaces the earlier 600/480 UAT values with **120/min budget and 96/min client pacing** (values are `#451` contract; any reduction by Security/Architect applies). Caps must be explicit (no fallback defaults), ≥0.01, scale ≤2, within per-client lane bounds and global `casino.wallet` ceilings (10000.00/1000000.00). Keys are RSA ≥2048-bit, one kid per enabled client; **keys are distinct from each other and from the player JWT modulus**.
- **Secrets:** Football Service JWT private key supplied only to `football-uat-sportsbook` as `FOOTBALL_SERVICE_JWT_PRIVATE_KEY` (owner-generated during manual provisioning); Football public key only to `casino-uat-backend`; Slots key pair only to slot-engine/backend per target §12.5. No key committed, placed in workflow secrets or printed.

### 7.3 Dual-client `UatStartupValidator`, failure isolation and runtime allow-list

- When `casino.security.internal-services.enabled=false`, startup passes as today (API deny-all). When enabled in `uat`, startup accepts **neither, either or both** enabled clients among the known set `{slot-engine, virtual-football}`; unknown clients are rejected. For each enabled client, exact allowed game IDs, explicit caps within lane bounds/global ceilings, exact operation allow-list (`slot-engine`: wagers/payouts/ledger-entries; `virtual-football`: wagers/payouts/refunds/ledger-entries), per-client budgets within lane bounds (Slots ≤60/min; Football ≤120/min), internal audience `casino-wallet-internal`, `require-configured-clients=true`, TTL `[1,60]`, skew `[0,30]`, positive body cap, bulkhead `(0,1]` and no unresolved placeholders are validated.
- **AC-2 key failure isolation:** a **missing or blank key for one enabled client must not stop casino startup or the other client**; that client is marked unavailable (its requests return 503 Problem `SERVICE_UNAVAILABLE` after `iss` identification, no wallet mutation). A **disabled known client** also returns **503 Problem `SERVICE_UNAVAILABLE` after `iss` identification**; a **wrong key returns 401**. **Unknown clients, shared keys (same key across clients or player key reuse) and excess limits/caps/budgets fail closed at startup** with property-name-only messages. No `@Profile` exclusion or validator bypass.
- **Runtime operation allow-list:** after Service JWT authentication, enforce each client's operation allow-list; disallowed operation returns 403 with `Cache-Control: no-store` and no wallet mutation. The nginx edge `/v1/internal/**` deny remains.
- **Tests:** positive/negative validator startup/wiring tests for neither/either/both enabled, one-disabled, missing/blank-key isolation, unknown clients, shared keys/player-key reuse, excess caps/budgets, wrong operation; filter tests for disabled known client (`503 SERVICE_UNAVAILABLE`), wrong key (`401`), wrong gameId/audience/kid; integration test proving only an enabled client on its game ID and allowed operation is accepted (explicitly: valid `slot-engine` token on `refunds` → 403/no DB effect; valid `virtual-football` token on `refunds` → allowed; missing-key client → 503 while the other client/casino remain healthy); smoke negative control edge `/v1/internal/**` returns 404 and direct internal call without token returns 401/403 deny-all while disabled and per shared smoke contract once enabled.

### 7.4 Operations, containment and platform kill switch

- **Threat boundary:** direct `https://casino-uat-backend.onrender.com/v1/internal/**` bypasses frontend edge/Origin deny. Protection: RS256 Service JWT with TTL ≤60 s, two known clients with default-off independent switches, per-client operation allow-list, exact game IDs, per-client caps/budgets (Slots 60/min; Football 120/min budget, 96/min pacing), per-client max 2 of 3 bulkhead permits (pool 5, ratio 0.60), body cap, `Cache-Control: no-store`, no browser-origin CORS on internal routes, synthetic data only, short UAT window. Consolidated R1 acceptance is in §7.1/§12.
- **Per-client containment:** platform kill switch `UAT_ENABLED=false` blocks all guarded ops; global `internal-services.enabled=false` closes both clients; **per-client disablement** is a reviewed backend config deploy setting that client `enabled=false` (or owner suspending that game service in Render) without disabling the other game or CASINO; a disabled known client receives 503 `SERVICE_UNAVAILABLE` after `iss`. On suspected key compromise: owner suspends affected game service; deploy reviewed backend config closing that client; rotate that game's key pair via owner runbook (remove old public key, never keep beside new); review ledger entries for that game ID; reopen under reviewed release. Football/global closure must not be used for routine one-game maintenance.
- **Key rotation/teardown:** owner revokes/replaces affected env keys and Render service env vars; teardown deletes services and hooks (§12); no automatic key management.

## 8. Football Runtime Configuration Decision

### 8.1 Common UAT profile requirements (Engine and Sportsbook)

- New `application-uat.yml` per service plus a **fail-closed UAT startup guard** (shared small class or identical per service) registered before bean creation; **no dependency on `com.gnovoab.casino.*`** (ADR-FB-01) and passes ArchUnit. Guard rejects (messages property names only):
  - `uat` combined with `dev`/`preview`; management exposure other than **health only** (`show-details=never`, probes enabled); Springdoc/OpenAPI/Swagger UI on;
  - `server.port` must bind Render `PORT`; datasource URL must be direct non-pooler Neon host with `sslmode=verify-full` and allowed sslfactory; rejects `spring.flyway.url`, Hikari `data-source-properties`, Hikari URL/credential overrides and forbidden keys; Flyway/username roles fixed to service roles;
  - all outbound URLs (`football.auth.jwks-uri`, `football.wallet.base-url`, `football.feed.snapshot-base-url`, error base URI) are `https://`; `football.security.allow-insecure-http=false`; loopback/IP-literal forms rejected; redirects not followed;
  - `football.auth.issuer = casino-uat`, `football.auth.audience = casino-uat-api` (reject production defaults and `casino-wallet-internal`); `football.wallet.game-id` and `allowed-game-ids` exactly `virtual-football`; `football.wallet.service-jwt.*` audience `casino-wallet-internal`, issuer/subject `virtual-football`, kid non-blank; private key non-blank valid ≥2048-bit RSA;
  - Kafka bootstrap non-local host:port, protocol `SASL_SSL` (or SSL), SCRAM mechanism, non-blank JAAS, shared TLS settings only (`ssl.endpoint.identification.algorithm` absent or `https`, no other ssl overrides), per-client overrides rejected, consumer group/offset/auto-commit invariants;
  - snapshot flags false for first playable UAT (§5); Engine scheduler/relay enabled, replica `engine-uat-1`, durations in bounds (1..15 min, lead ≤ duration), positive odds/lease/batch; Football client pacing each ≤96/min (80% of the `#451` 120/min per-client server budget) and positive; no 480/600 UAT pacing remains.
- Config docs and `docs/config-matrix.md` updated with UAT values/invariants/binding tests (#161); `./gradlew :engine:check :sportsbook:check` and Pitest remain green.

### 8.2 Pinned Football UAT values

| Setting | UAT value | Note |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `uat` | Both services |
| `server.port` | `${PORT:8081}` / `${PORT:8082}` | Render `PORT` binding |
| `ENGINE_SCHEDULER_ENABLED`, `ENGINE_RELAY_ENABLED` | `true`, `true` | Single Engine instance runs scheduler and ordered relay |
| `ENGINE_MATCH_DURATION_MINUTES` | `5` | UAT-only override of production default 90 (`REQ-FB-005`) |
| `ENGINE_FIXTURE_LEAD_MINUTES` | `5` | Must be ≤ match duration; UAT-only |
| `ENGINE_ODDS_REFRESH_SECONDS` | `10` | UAT-only |
| `ENGINE_ODDS_VALIDITY_SECONDS` | `30` | Explicit `validUntil`, > refresh interval |
| `ENGINE_REPLICA_ID` | `engine-uat-1` | Single-writer lease owner id |
| `ENGINE_SCHEDULER_CLAIM_BATCH_SIZE` | `5` | UAT scheduling cadence |
| `ENGINE_SNAPSHOT_ENABLED` / `ENGINE_SNAPSHOT_CLIENT_ENABLED` | `false` / `false` | §5 |
| `ENGINE_SNAPSHOT_BASE_URL` | `https://football-uat-engine.onrender.com` | Must be https even when disabled |
| `CASINO_JWKS_URI` | `https://casino-uat-backend.onrender.com/.well-known/jwks.json` | HTTPS |
| `CASINO_JWT_ISSUER` | `casino-uat` | Matches casino UAT issuer |
| `CASINO_JWT_AUDIENCE` | `casino-uat-api` | Requires `football.auth.audience` env override in Sportsbook |
| `CASINO_INTERNAL_BASE_URL` | `https://casino-uat-backend.onrender.com` | HTTPS |
| `FOOTBALL_SERVICE_JWT_KID` | `virtual-football-2026-01` | UAT-only kid; default TTL 60 s |
| `FOOTBALL_SERVICE_JWT_PRIVATE_KEY` | owner-supplied secret | Sportsbook Render env only |
| `FOOTBALL_WALLET_*_RATE_PER_MINUTE` | `96` each | 80% of `#451` per-client 120/min budget (`REQ-FB-022`); replaces earlier 480/600 UAT values |
| `football.security.allow-insecure-http` | `false` | No plain-http opt-out |

- **Audience override:** current Sportsbook `application.yml` hardcodes `football.auth.audience: casino-api`; implementation changes to `${CASINO_JWT_AUDIENCE:casino-api}` so `casino-uat-api` binds in UAT without changing other-profile default, with binding test (#160).
- **UAT durations:** owner approved practical UAT match durations; production 90-minute single-league schedule and single-writer lease (`REQ-FB-005`, ADR-FB-02) remain default and are covered by deterministic Football CI, not hosted UAT. No production default changed.
- **Dockerfiles:** both Football Dockerfiles pin JDK/JRE base images by digest, run non-root, carry OCI `revision`/`source` labels from build SHA (#159/#160), and are checked by release `check_pins`; tags informational.

## 9. Shared Platform, Pipeline and Provisioning Decision

### 9.1 Shared release groups (`#451` target contract; #438/#443)

- Shared platform (owned DevOps/CI-CD) follows the `#451` release-groups target contract (to be applied to ADR-008 §12 after PR #152 re-alignment): **casino / slots / football** groups; per-group deploy/rollback leaves other groups' digests unchanged; one group's CI/scan failure does not block another. The `#157` baseline (four-service catalogue) lands first, then the **release-groups follow-up**; **no UAT release dispatch before that follow-up** and #162 docs are updated after. Football entries are `football_engine` (`football-engine`) and `football_sportsbook` (`football-sportsbook`) with digest-pinned Football Dockerfiles; deploy/rollback order and suspension are §2.3.
- `uat-release` verifies exact-SHA required gates per group: **casino** → existing `casino-ci` checks; **slots** → `slot-engine` CI check; **football** → `football-ci.yml` jobs `football-engine`, `football-sportsbook`, `football-contracts`, `football-security`. A group's publish/scan/attest failure blocks only that group, not the others. `uat-deploy` verifies attestations/revision/run/manifest binding for the active group's images and requires that group's hooks before trigger; rollback reverses the group target without changing other groups.
- `uat-smoke` stays read-only and adds Football checks: health of both Football services, unauthenticated `/v1/matches` and `/v1/bets` return 401, foreign Origin on Football route 403 at edge, `/v1/internal/**` through frontend returns 404 edge deny, Engine snapshot route denies all, docs/OpenAPI and non-health actuator not exposed, rate-limit headers per tables; empty game host yields per-game 502 only. Shared smoke covers Slots too (#443).
- `uat-journeys` extends with a **synthetic Football journey** bound to the active release-group image digests under test (all Football images, plus casino/slots images deployed in the same test set) (#443): create/use synthetic `example.invalid` account (≤~10 registrations/run, paced under shared per-IP limits, stop on first 429, no retry), deposit play money, wait for fixture/odds within 5-minute UAT cadence, place one bet via `/v1/bets`, wait for `RESULT` settlement, verify `WON`/`LOST`/`VOID` and reconcile shared casino wallet ledger; evidence contains digests/run identifiers only, never tokens/cookies/bodies/PII; missing active-group digests report unbound, not pass. Guards/environments/expiry/concurrency/`uat-hosted-ops`/no-new-schedules unchanged; ADR-008 §11 item 4 weekly schedule remains open.

### 9.2 Shared owner-manual one-off provisioning runbook (first deploy; #442; `#451` target contract)

Because no additional spend and no credential expansion are authorised, **one owner-manual fixed-SQL runbook** covers all new game resources (Football and Slots DBs/roles, Redpanda, Render services, keys, hooks); `uat-provision` remains scoped to the original two casino services and is **not** expanded (target contract withdraws Slots PR #152 §12.6 S2/S3, currently still open in PR #152 pending re-alignment; waiver #245 renewal S1 is a separate owner item §14):

1. Owner creates Redpanda Cloud Serverless account/cluster (Frankfurt, trial, no card), pre-creates the three topics with exact partitions/retention/cleanup, creates two SCRAM credentials/ACLs, records bootstrap and credentials directly in Render env.
2. Owner creates Neon `football_engine` and `football_sportsbook` plus four Football roles (and Slots `slot_engine`/role per target contract) in `casino-uat` using the fixed reviewed SQL (mirroring `db/init/01-roles-and-databases.sql`), performs **fail-closed isolation checks**, and enters passwords/connection details directly into Render; never via `uat-provision` API.
3. Owner creates the two Football Render free Frankfurt web services from attested GHCR digests (auto-deploy off, health `/actuator/health`), sets env vars, and sets `FOOTBALL_BACKEND_HOST`/`SLOT_BACKEND_HOST` on `casino-uat-frontend` when the corresponding game routes are to be enabled (hosts optional at startup; empty host gives per-game 502 only; set host pinned exact).
4. When §7 gate is met, owner generates UAT-only Service JWT key pair(s), places private keys only in corresponding service env and public keys only in `casino-uat-backend` config; no secrets in repo/GitHub workflow/logs.
5. Owner makes new GHCR packages public (`football-engine`, `football-sportsbook`, plus Slots package per target contract), creates the two Football Render deploy hooks and stores all five hook URLs as secrets on existing protected `uat`.
6. Owner updates existing backend/frontend env/digests through governed deploy flows; runbook includes dry-run checklist, least-privilege role/ACL verification, and teardown checklist (§12). No owner account keys copied into GitHub; no `uat-provision` allow-list/key expansion.

## 10. Ownership and Coordination

| Area | Files / artefacts | Owner | Coordination |
| --- | --- | --- | --- |
| This ADR | `casino/adr-009-hosted-uat-football-extension.md` | Software Architect (Football) | Code Reviewer + Security Reviewer + owner merge; defers shared platform to the `#451` target contract pending PR #152 re-alignment |
| Shared ADR-008 §12 and platform | `casino/adr-008-hosted-uat-topology.md` §12 (PR #152 requires re-alignment to `#451`; currently earlier Slots-only text), `.github/workflows/uat-*.yml`, `casino/scripts/uat/*`, release-groups follow-up after #157 baseline, hooks, smoke/journeys, runbook | Architect (shared contract) + DevOps / CI-CD | #240/#451/#438/#442/#443; ADR-008/PR #152 not edited here; one platform change at a time under `uat-hosted-ops` |
| CASINO backend UAT | `application-uat.yml`, `UatStartupValidator`, `InternalSecurityProperties`, filter, tests | CASINO backend developer | Shared two-client changes #440/#163; preserves existing auth/wallet tests and gates |
| CASINO frontend UAT | `casino/frontend/nginx/*`, `Dockerfile`, frontend image tests | CASINO frontend developer | Combined five-variable guard and both game routes #439/#156; no React change |
| Football runtime | `virtual-sports/football/**` `application-uat.yml`, UAT guards, config docs/matrix, Dockerfiles, binding tests | Football backend developer | #441/#159/#160/#161; touches no shared UAT/casino files |
| Slots lane | ADR-008 §12 amendment PR #152 (needs re-alignment to `#451`); `slot-engine` UAT profile/Dockerfile/CI/UI | Slots lane | #152/#345/#428/#116; shared catalogue remains extensible for `slot_engine` without editing ADR-008 |
| Governance/board | Issues, verdicts, approvals | task-coordinator / Project Coordinator / Code Owner | Agents do not write board or approve; owner merges each lane |

- Cross-lane contract recorded on `#240/#435/#451`; no concurrent edits to shared files across CASINO/Slots/Football lanes; `uat-hosted-ops` serialises deploy/rollback/provisioning. Football work items create/modify only `virtual-sports/football/**`, this ADR, and Football-specific app configuration; shared platform changes go through #438/#442/#443.

## 11. Estimation Challenge and Deferred Scope

### 11.1 Bottom-up estimate (Proxy: engineering judgement, not measured)

Owner asked to challenge the 7–17 engineer-day estimate and reuse existing CASINO UAT capabilities.

| Workstream | Estimate (engineer-days) |
| --- | --- |
| Shared platform: release-groups follow-up after #157 baseline, hooks, rollback/smoke/journeys (Football slice; shared platform included in #438/#442/#443) | 2.0–3.0 |
| Casino backend: shared two-client wallet config/validator/operation allow-list/tests + smoke direct/edge checks | 1.0–1.5 |
| Casino frontend: combined nginx routes/hosts guard/verify/tests, edge internal deny, semicolon reject | 0.75–1.25 |
| Football: UAT profile + fail-closed guard, config docs/matrix, binding tests, digest-pinned Dockerfiles/labels | 1.5–2.5 |
| Provisioning: Neon SQL/roles, Redpanda topics/ACLs/creds, shared owner runbook, env wiring | 1.0–1.5 |
| Verification: Football journey, shared smoke, rollback dry run, teardown checklist | 1.25–2.75 |
| **Total standalone** | **7.5–12.5** |

- **Minimum viable playable path:** ~**8–10 engineer-days** (shared catalogue, Football UAT profile, minimal journey, manual provisioning). **Marginal cost with shared multi-service platform reused:** ~**4–7 engineer-days**. Earlier 17-day upper figure was optional-scope inflation; nothing above requires it.

### 11.2 Deferred optional scope

Snapshot reader Service JWT minting and snapshot bootstrap/gap recovery; `uat-provision` API extension/allow-list/key expansion; automated seed/reset; backoffice control plane or replay endpoint; live in-play odds (Slice 2); extra React UI work beyond existing Football page; per-product workflows/environments/schedules; weekly journey schedule; mTLS; automated key rotation.

## 12. Security Boundaries, Residual Risks and Teardown

| Risk / item | Posture / mitigation | Label | Acceptance / owner |
| --- | --- | --- | --- |
| Public reachability of `football-uat-engine` and `football-uat-sportsbook` Render URLs | Direct `*.onrender.com` URLs are internet-reachable (Render edge), bypassing nginx. Engine: only `/actuator/health` and disabled snapshot routes (deny-all) exposed; docs/metrics off. Sportsbook: player APIs require valid player JWT (RS256 via casino JWKS), player-keyed rate limits, fail-closed validation, synthetic data only; no internal wallet paths on Sportsbook | Proxy (design); Unavailable until hosted probes | Covered by ADR-008 direct-path posture and #435; no general public exposure of internal APIs beyond consolidated R1 |
| **R1 / ADR-006 TM-M1 — public backend URL reachability of `/v1/internal/**` when enabled** | Direct backend URL bypasses nginx edge deny/Origin gate. Protected by RS256 Service JWT, two-client UAT model (both off by default, independent switches, neither/either/both on), per-client operation allow-lists, exact game IDs, per-client caps (Slots 1000/250000; Football 10000/1000000 or lower if confirmed), per-client rate budgets (Slots 60/min; Football 120/min budget, 96/min client pacing), TTL 60 s, skew 30 s, body ≤8192, per-client max 2 of 3 bulkhead permits (pool 5/ratio 0.60 pinned), AC-2 missing/blank-key isolation (client 503), disabled known client 503 Problem `SERVICE_UNAVAILABLE` after `iss`, wrong key 401, unknown/shared keys/excess limits fail closed, `Cache-Control: no-store`, synthetic data, short window. Security Reviewer assesses Medium | Proxy (design); Unavailable until enabled probe | **Consolidated scoped owner acceptance pending covering both clients**; recorded before wallet-on; until then committed UAT `internal-services.enabled=false` |
| Kafka vendor trust, availability and trial | Redpanda Cloud Serverless, AWS eu-central-1, `$100`/30-day trial credit, no card, 30-day time-box; per-service SCRAM credentials + ACLs; synthetic data only | Proxy / Unavailable until account | Owner account; if terms differ/window insufficient, expenditure decision; never purchase |
| Free-tier limits, cold starts, instance-hours | **5 Render free web services** share workspace 750 instance-hours/month (~150 h/service; continuous all five ≈6.25 days before all free services including casino suspend); Neon Free **100 compute-hours/project/month** shared by 4 databases (`neondb`, `slot_engine`, `football_engine`, `football_sportsbook`; continuous ≈4.2 days with sweeper/scheduler polling); bounded Football keep-warm (§4.5) consumes capacity only while players are active; cold starts on idle; best-effort UAT | Proxy (vendor docs, not tested) | Owner accepts free-tier/time-box risk or authorises expenditure; keep-warm subject to this decision; team never purchases; no card on file |
| No snapshot recovery | Sequence gaps fail closed and need operator recovery; retention 7 d vs gap; no reader JWT | Verified (design/config); Proxy (Kafka retention); Unavailable (hosted gap) | Recorded limitation for first playable UAT |
| Shared per-IP buckets | ADR-008 §4.3 unchanged: frontend path per-IP limits global across testers; journeys paced, stop on 429; Football placement/read limits player-keyed | Verified (ADR-008); Unavailable (probes) | Accepted R-UAT-RL1 in #244 |
| Secrets handling | Render env vars owner-set; Football DB/Kafka/Service JWT secrets only in Football Render env; Slots keys only in Slots/backend; **5 Render deploy hooks** (backend/frontend/slot/football-engine/football-sportsbook) as secrets on existing `uat`; no account-wide keys copied; no secrets in repo/logs/artifacts | Verified (design); Unavailable until provisioned | Owner controls creation/rotation/revocation; no `uat-provision` credential expansion |
| UAT window expiry 2027-01-05 | Existing `UAT_ENABLED`/`UAT_EXPIRES_ON` guard/backstop 2027-01-31 apply to all five services; Redpanda trial may expire independently; pull-based renewal; no schedule | Verified (guard policy) / Unavailable (trial date) | Owner renews in writing or lets expire; coordinator raises at ≤5 days |
| **Teardown additions** | Shared checklist deletes all 5 Render services (incl. `football-uat-engine`, `football-uat-sportsbook`), Neon project (removes 4 DBs and roles), Redpanda cluster/account/topics, all 5 hook secrets/env values; owner may delete/hide new GHCR packages (`football-engine`, `football-sportsbook`, `casino-slot-engine`); Sigstore attestations are permanent and cannot be deleted | Proxy (runbook) / Verified (attestation permanence, ADR-008 §7.3) | Owner-only teardown; shared checklist extended |
| Shared UAT component collision with Slots/CASINO | One shared platform target contract (`#451`; ADR-008 §12 re-alignment pending in PR #152); release groups casino/slots/football; one platform change at a time; 5-service topology includes `slot_engine`; cross-lane agreement recorded `#240/#435/#451` | Verified (recorded/PR metadata) | Architect/DevOps coordinate; owner merges each lane; no competing ADR-008/FB platform authority |

## 13. Evidence Ledger and Alternatives

### 13.1 Evidence ledger

| Claim | Label | Source |
| --- | --- | --- |
| Owner decision 23 Dec 2026 (#435) and constraints | Verified (recorded) | [ai-task-board#435 body](https://github.com/gnovoab/ai-task-board/issues/435) |
| Owner directive 23 Dec 2026 "Shared CASINO UAT integration"; cross-lane contract and shared acceptance criteria AC-SHARED-1..8 | Verified (recorded) | `#240/#435/#451` specialist assessments, task-coordinator and `#451` clarifications; summary in §1.2 |
| `#451` confirmed clarifications (two-client switches/caps/120-96 budgets, optional hosts, release groups, unified runbook, AC-2 isolation, keep-warm) | Verified (recorded) | `ai-task-board#451`; coordinator-confirmed clarifications |
| 13-item Football technical resolution | Verified (recorded) | [#435 comment 7994420898](https://github.com/gnovoab/ai-task-board/issues/435#issuecomment-7994420898) |
| ADR-008 platform, guards, approvals, expiry, teardown, synthetic accounts | Verified | [`casino/adr-008-hosted-uat-topology.md`](adr-008-hosted-uat-topology.md) |
| `#451` target shared contract (5 services in release groups casino/slots/football, two-client wallet, unified runbook, optional-host combined edge, capacity) | Verified (recorded); pending ADR-008 §12 re-alignment | shared `#240/#435/#451` agreement |
| Current ADR-008 §12 proposal in PR #152 (earlier Slots-only: one client `slot-engine`, `SLOT_BACKEND_HOST` required at startup, 3-image release, S2/S3 open) | Verified at PR #152 head `4877bb2`; must be re-aligned to `#451` in coordination before being cited as revised §12; ADR-008 on `main` has no §12 | [online-casino PR #152](https://github.com/gnovoab/online-casino/pull/152) |
| Slots lane decisions D1–D4 / PR #152 earlier Slots-only amendment (requires `#451` re-alignment) | Verified (recorded/PR metadata; not merged) | [ai-task-board#428](https://github.com/gnovoab/ai-task-board/issues/428), PR #152 |
| Football service boundaries, separate DBs/roles, 90-minute schedule, deterministic clock | Verified | [`virtual-sports/football/architecture.md`](../virtual-sports/football/architecture.md) (§2, §3, §5.1, §5.6; ADR-FB-01/02/10) |
| Kafka topics, partitions, retention, auto-create defaults, outbox/relay design | Verified (config/docs) / Proxy (vendor limits) | [`virtual-sports/football/configuration.md`](../virtual-sports/football/configuration.md), [`docs/config-matrix.md`](../virtual-sports/football/docs/config-matrix.md) |
| Snapshot API auth requirements and disabled deny-all behaviour | Verified (design/config) | architecture §5.5 (ADR-FB-05), Engine `SnapshotProperties` |
| Current UAT `application-uat.yml` has `internal-services.enabled:false`; current validator rejects enabled=true; no two-client config/operation allow-list yet | Verified | `casino/backend/src/main/resources/application-uat.yml`, `UatStartupValidator.java`, `InternalSecurityProperties.java`; PR #163 |
| Current frontend nginx `/v1/` has Origin/TLS/header controls; Football routes/edge deny arrive via PR #156; PR #152 head `4877bb2` requires `SLOT_BACKEND_HOST` at startup, while `#451` target makes both game hosts optional at startup (empty = per-game 502, pinned exact when set) | Verified | `casino/frontend/nginx/casino.conf.template`, `05-casino-guard.sh`, `25-casino-verify.sh`; PR #152, PR #156 |
| Current Football `football.auth.audience` hardcoded `casino-api`; base wallet pacing 480/min (UAT design now 96/min pacing within 120/min budget per `#451`); snapshot base URL https outside dev; Dockerfiles unpinned at base (fixed in #159/#160) | Verified | Football `sportsbook`/`engine` `application.yml`, `configuration.md`, `config-matrix.md`, PRs #159/#160 |
| Current `uat-release`/deploy are two-image; #157 baseline implements 4-service; release-groups follow-up after #157 baseline and #162 docs after (no UAT release dispatch before follow-up) | Verified | `casino/scripts/uat/uat-release.sh`, `uat-deploy.sh`, PR #157 |
| Render free-tier cold starts/750 instance-hours; Neon 100 compute-hours/project; Redpanda trial `$100`/30-day credit | Proxy / Unavailable until accounts and probes | Vendor documentation (not tested on project accounts) |
| Internal wallet R1 severity Medium | Verified (recorded); to re-confirm on enabling PR | #435 technical record |
| Engineer-day estimates | Proxy | Engineering judgement, not measured |

### 13.2 Alternatives considered and rejected

| Option | Why rejected |
| --- | --- |
| Amend ADR-008 directly with a Football annex | Conflicts with shared §12 ownership via PR #152/Architect; PR #152 still needs re-alignment to `#451`; reference extension keeps one shared contract and avoids conflicting edits |
| Separate per-product release/deploy/rollback workflows or environments | Duplicates guard logic/protected environments, multiplies approvals, risks concurrent deployments; shared release groups casino/slots/football reuse tested controls/`uat-hosted-ops` |
| Single five-image release set with shared publish gates | One group's CI/scan failure would block another and deploy/rollback would couple digests; `#451` selects independent release groups with per-group digests and rollback guard |
| Self-host Kafka on Render/Neon | No free managed Kafka; self-hosting needs Render service/instances/storage and spend; Redpanda serverless trial is zero-spend candidate |
| Kafka-less transport or embedded broker/DB polling | Violates ADR-FB-03/04/06 ordering, outbox relay, partition/quarantine/DLQ semantics; Kafka required |
| Enable snapshot recovery in first playable UAT | Needs reader Service JWT minting not built; static bearer cannot pass ADR-FB-05; adds key management/secrets; disabled with documented fail-closed limitation |
| Cross-origin browser calls to Sportsbook URL | Breaks ADR-005 same-origin cookie design, needs CORS/CSP change, exposes another public origin/edge path; same-origin nginx reuses shared snippet |
| Separate Neon project for Football | Adds project/free-tier/operational overhead, credential/endpoint and teardown; same `casino-uat` project with per-DB roles isolates services per ADR-FB-01 |
| Expand `uat-provision` API allow-list/keys for Football or Slots | No credential/allow-list expansion authorised; shared owner-manual fixed-SQL runbook preserves least privilege and key-lifetime rules; no new GitHub account keys |
| Single-client UAT internal-wallet allow-list (Football-only or Slots-only) | Violates Owner directive that Slots and Football coexist concurrently with shared wallet; two-client model with both off by default, independent switches, per-client allow-lists/caps/budgets and platform kill switch protects both without disabling either |
| Unconditional 600/480 UAT Football budgets or required hosts | `#451` reduces Football server budget to 120/min with 96/min client pacing, caps/keys per client, and makes game hosts optional at startup (empty = per-game 502) so one game cannot break or throttle the other |
| New agent/service/infra for keep-warm | Keep-warm must be bounded within existing Sportsbook/Engine services and subject to owner capacity decision; no new agents, schedules or unbounded polling |

## 14. Open Conditions and Owner-Only Actions

None of the following is decided or claimed complete by this ADR:

1. **Consolidated R1 + ADR-006 TM-M1 scoped acceptance is pending.** Owner must explicitly accept public Render backend URL reachability of `/v1/internal/**` for both `slot-engine` and `virtual-football` under the compensating controls/end conditions; until recorded, committed UAT `internal-services.enabled=false` and both clients remain off by default.
2. **Redpanda Cloud signup/terms.** Owner creates account/cluster/topics/credentials/ACLs; confirms Frankfurt, trial credit, no-card and 30-day window; if terms differ/window short, coordinator escalates expenditure decision; no purchase.
3. **Render/Neon setup under shared manual runbook.** Owner creates Football services, two DBs and four roles plus Slots DBs/roles under one owner-manual fixed-SQL runbook (§12), sets Render env vars, generates/places key pairs when §7 gate is met, and sets `FOOTBALL_BACKEND_HOST`/`SLOT_BACKEND_HOST` on frontend when routes are enabled (hosts optional at startup; empty = per-game 502); no `uat-provision` expansion.
4. **GitHub secrets and hooks.** Owner creates the two Football Render deploy hooks (and Slots hook per §12) and stores all five hooks as secrets on existing `uat`; no new environment/account key.
5. **GHCR visibility.** Owner sets `football-engine` and `football-sportsbook` packages public after first publish (plus `casino-slot-engine` per §12).
6. **UAT expiry, capacity and keep-warm.** Initial `UAT_EXPIRES_ON=2027-01-05` applies to all five services; owner renews in writing (backstop 2027-01-31, pull-based, no scheduled workflow). Owner accepts free-tier 5-service Render 750 h / 4-DB Neon 100 h limits and suspension risk or authorises expenditure; bounded Football keep-warm (§4.5) is subject to this capacity decision; team never purchases.
7. **Approvals and merges.** Every protected-environment approval (deploy/rollback/release/journeys where applicable) and every merge is owner-only; agents never approve/merge. ADR needs Code Reviewer + Security Reviewer + Code Owner sign-off; wallet implementation additionally Architect/Security/Principal on the same head SHA.
8. **S1 waiver renewal; S2/S3 target withdrawal (from #428/#245/#451).** The lapsed single-DB-role waiver covering casino and `slot_engine_app` remains for owner renewal in writing per target §12; Football's four roles are not covered by it. The agreed `#451` target withdraws Slots PR #152 §12.6 S2/S3 via the unified owner-manual runbook; PR #152 has not yet been re-aligned and still lists S2/S3 open. Slots owner items **S5** (synthetic spins per journey run) and **S7** (classic-3reel domain checkpoint) remain open on #428/#152/#451.
9. **Delegated technical choices / owner-only actions.** Technical choices in this ADR are delegated under the 23 December 2026 decision; only business decisions, additional expenditure, material residual risk (R1/capacity), waiver renewal, S5/S7 and owner-only actions escalate.
10. **Slots coordination and release-groups sequencing.** PR #152 currently has the earlier Slots-only §12 and must be re-aligned to the `#451` target contract in coordination before being cited as the revised §12; once re-aligned it remains the shared contract/Slots amendment; #157 baseline lands first, release-groups follow-up after #157 baseline, **no UAT release dispatch before that follow-up**, and #162 docs updated after; owner merges each lane separately.
11. **Deferred scope** in §11.2 is not approved and needs separate tasks/decisions.
12. **Existing open ADR-008 items** (P3 probe outcome, rollback-limit wording, weekly journey schedule) remain for the Code Owner; no schedule introduced here.

## 15. Supersession

- **Supersedes:** none. **Superseded by:** none.
- **Extends:** [`ADR-008`](adr-008-hosted-uat-topology.md) by reference and records the agreed `#451` target shared multi-game hosted-UAT contract pending re-alignment of PR #152 (which currently carries the earlier Slots-only §12). ADR-008/§12 are not edited here; no competing platform authority is claimed.
- **Related ADRs and contracts:** ADR-FB-01/03/04/05/06/07/08/10/11 in [`virtual-sports/football/architecture.md`](../virtual-sports/football/architecture.md); `REQ-FB-004`, `REQ-FB-005`, `REQ-FB-009`, `REQ-FB-011`, `REQ-FB-016`, `REQ-FB-022`, `REQ-FB-029`, `REQ-FB-030` in [`virtual-sports/football/requirements-phase-1.md`](../virtual-sports/football/requirements-phase-1.md).
