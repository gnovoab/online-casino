# Phase 1 Requirements & SDD/ODD Development Plan — `online-casino / virtual-sports/football`

- **Role:** Business Analyst (`agents/01-discovery/business-analyst.md`)
- **Source brief (sole source):** [`concept-brief.md`](concept-brief.md) — validated concept brief landed via `online-casino#50`; no other brief is relied on for behaviour in this document
- **Board item:** `ai-task-board#123` (`WI-VS-FB-001`)
- **Scope of this document:** ADR-007 prerequisite + Slice 1, per concept brief §8 Handoff Notes item 3 (Business Analyst) ("Author Given-When-Then SDD specifications for `ADR-007` and **Slice 1**")
- **Date:** 2026-12-16
- **Status:** Draft for code-owner human sign-off gate. Do not start Slice 1 implementation until (a) this document is signed off, (b) ADR-007 is authored and accepted (see §4.2), and (c) ADR-006 implementation is available (see §4.1).

---

## 1. Human-Readable Solution Overview

`online-casino` already provides player accounts, authentication, self-exclusion compliance, a play-money Wallet, and a public Lobby (`casino/`). **`virtual-sports/football`** adds an automated virtual soccer simulation and betting experience on top of that platform, in two cleanly separated parts:

- **Feed Engine (`virtual-sports/football/engine/` or shared `virtual-sports/engine/`)** — an operator- and currency-agnostic producer. It simulates real-time 90-minute virtual soccer, prices pre-match odds (Slice 1) and later live odds (Slice 2), settles selections (`WON`/`LOST`/`VOID`), and publishes strictly ordered events to Kafka through a PostgreSQL Transactional Outbox. It knows nothing about players, bets, wallets, self-exclusion, or `casino` JWTs.
- **Virtual Football Sportsbook (`virtual-sports/football/sportsbook/`)** — the `online-casino`-specific consumer. It consumes the Kafka feed, shows fixtures and odds to logged-in `ACTIVE` players launched from the `casino` Lobby, accepts play-money single bets against `casino`'s shared Wallet, and settles bets asynchronously. It talks to `casino` exclusively over the ADR-006 / ADR-007 REST wallet contract; `casino` itself has zero Kafka dependency.

**Slice 1 (this document)** is the walking skeleton: one simulated league publishes pre-match `FIXTURE`, `ODDS`, and `RESULT` events via Transactional Outbox; the Sportsbook consumes them, accepts two-phase single-bet placement (ADR-006 wager + TOCTOU finalize barrier + ADR-007 refund on late acceptance), and settles asynchronously through a rate-paced `settlement_outbox` dispatcher, with per-match quarantine/DLQ for poison messages.

Everything larger — live in-play odds, backoffice kill switches, cashout/early-payout mechanics, scale-up to ~67 concurrent matches, and any external B2B gateway — is explicitly dispositioned in §7 (Slice 2, Slice 3, or v1 out of scope). Nothing in those lists is silently included in Slice 1, and nothing is silently dropped.

---

## 2. Measurable Outcome (ODD) & Definition of Done

> **Target Outcome:** A logged-in `ACTIVE` player launches virtual football from the `casino` Lobby, browses the single Slice 1 league's fixtures and pre-match odds, places play-money single bets that are never accepted after their market closes, and sees every bet settle exactly once (`WON` via `PAYOUT`, `LOST` with no wallet call, `VOID`/rejected via `REFUND`) — even under FT fan-out, poison messages, and ambiguous wallet timeouts.

### Measurable Success Criteria (Definition of Done) — Slice 1

1. **End-to-end walking skeleton:** Single league → `FIXTURE`/`ODDS`/`RESULT` via Transactional Outbox to Kafka (`vs.soccer.match-events.v1`, keyed by `seriesId`) → Sportsbook consumption → Lobby-launched UI → single bet placed → asynchronous settlement, with zero balance discrepancies.
2. **No past-posting:** A bet whose market suspends, closes, expires, or quarantines at any point during placement is never left `OPEN`; a confirmed late debit is automatically refunded via ADR-007 (REQ-FB-018, REQ-FB-019, REQ-FB-020).
3. **Exactly-once money movement:** Every `WON` bet produces exactly one ADR-006 `PAYOUT`, every `VOID`/rejected-after-debit bet exactly one ADR-007 `REFUND`, and every `LOST` bet zero wallet calls (REQ-FB-021, REQ-FB-022, REQ-FB-023).
4. **Fail-closed safety:** Stale/expired odds, quarantined matches, missing snapshots, and `403 SELF_EXCLUDED` all block new wagers; no PII, passwords, or JWTs are ever logged (REQ-FB-013, REQ-FB-026, REQ-FB-029).
5. **Feed resilience:** A poison `RESULT` quarantines only its own `seriesId` and is replayable within the `< 20h` ops SLA while sibling matches continue; transient infra failures pause the partition without skipping offsets (REQ-FB-014, REQ-FB-015).
6. **Workspace quality gates:** Backend `./gradlew check` and `./gradlew pitest` green; frontend `npm run check` green (REQ-FB-032).

---

## 3. Personas & Actors

| Actor | Role & Responsibilities |
| --- | --- |
| **Player** | Logged-in `ACTIVE` browser user betting strictly with play-money (`PLAY` credits), launched from the `casino` Lobby. Browses fixtures/odds, places single bets, views settled bets. Guests and `SELF_EXCLUDED` players are blocked fail-closed. |
| **Backoffice Operator (Internal)** | Authorized operator/admin role, strictly distinct from `ROLE_PLAYER`. In Slice 1: monitors feed health and replays quarantined/DLQ'd match events via the documented ops runbook within the `< 20h` SLA (REQ-FB-014; no backoffice HTTP endpoint ships in Slice 1 — §11 A4). Competition circuit breakers are Slice 2 (REQ-FB-103); backoffice authentication/RBAC design is open decision OD-5 (§10). |
| **Feed Engine** | Operator- and currency-agnostic simulation/producer service: leagues, seasons, fixtures, squads, single-writer RNG simulation, odds pricing, selection results, PostgreSQL + Transactional Outbox, Kafka publishing, read-only Snapshot REST API. |
| **Sportsbook (`online-casino`)** | Operator consumer inside `online-casino`: local match/odds read model + TTL state, betslip validation, singles placement, per-match quarantine buffer, `bets`/`selection_results`/`settlement_outbox`, rate-paced settlement dispatcher. |
| **`casino` Core Platform** | Authoritative ledger, player identity, and compliance boundary behind `/v1/internal/wallets/**` (ADR-002, ADR-006, ADR-007). Zero Kafka dependency. |
| **Future External B2B Integrator** | **Out of scope for v1.** Would connect only through a future Partner Feed Gateway under separate governance (REQ-FB-107), never directly to internal Kafka. |

---

## 4. Dependencies (Both Explicit — Neither Is Optional)

### 4.1 ADR-006 — Wallet Game-Service Contract (design landed; implementation in flight)

- **What:** `casino` wallet contract for game services: `POST /v1/internal/wallets/{playerId}/wagers`, `POST /v1/internal/wallets/{playerId}/payouts`, the read-only reconciliation lookup `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId=...&type={WAGER|PAYOUT}&gameId=...` (`@Transactional(readOnly = true)` with zero `FOR UPDATE` locks, pre-DB exact `allowedGameIds` check → `403 GAME_ACCESS_DENIED`, leak-free `404 LEDGER_ENTRY_NOT_FOUND` on absence or cross-`gameId` mismatch, no `Idempotency-Key` header required), player RS256 JWT verification via `GET /.well-known/jwks.json`, per-service RS256 service JWTs (`ROLE_GAME_SERVICE` for the lookup), static `allowedGameIds`, ledger idempotency, the separate post-auth per-`serviceId` rate budgets of `600 req/min` default each for `WAGER`, `PAYOUT`, and `LOOKUP` (the refunds rate budget is part of the open ADR-007 design) and `60%` HikariCP bulkhead, and the bounded `SELF_EXCLUDED` settlement window (`48h` payout window; `< 20h` sweeper halt + `1h` `WARN` alerting).
- **Status:** Design landed in `online-casino#52` (`../../casino/adr-006-wallet-game-contract.md`, `../../casino/specs/wallet-game-contract.md`); implementation tracked as `online-casino#103`.
- **Football binding:** `gameId = "virtual-football"` must be in the Sportsbook's static `allowedGameIds: ["virtual-football"]`; wagers use `externalReferenceId = {betId}` and `Idempotency-Key = wager:{betId}` (REQ-FB-001, REQ-FB-016, REQ-FB-018).

### 4.2 ADR-007 — Wallet `VOID`/`REFUND` Extension (OPEN dependency — no design invented here)

- **What (as stated in the concept brief §5/§6, to be confirmed by the ADR-007 document itself):** extend `casino` with a dedicated `VOID`/`REFUND` ledger type plus `POST /v1/internal/wallets/{playerId}/refunds`, so voided selections and TOCTOU rejected-wager refunds never masquerade as winning `PAYOUT`s. Brief-stated expectations: Flyway `V4` migration adding the transaction type to `ledger_entries` with mutual exclusion against `PAYOUT` for the same `(wallet_id, external_reference_id)`; the refunds endpoint under existing ADR-006 dual-chain RS256 service auth, `players → wallets` lock order, two-tier dedup, `amount <= priorWager.amount`, and permitted for `SELF_EXCLUDED` players within the bounded settlement window.
- **Status:** **Open.** ADR-007 is tracked as `gnovoab/ai-task-board#125` (`[WI-FB-001] Author ADR-007 casino Wallet VOID/REFUND contract`, owner `architect`, Status Todo, blocked by `#123` human sign-off), and ADR-007 has not been authored. This requirements document deliberately does **not** invent ADR-007's design beyond what the concept brief states; every ADR-007-dependent behaviour below is written against the brief's stated contract surface and must be re-checked against the ADR-007 document when it lands.
- **Blocking effect:** Slice 1 refund paths (REQ-FB-002, REQ-FB-019, REQ-FB-020, the VOID branch of REQ-FB-021 (`SETTLED_VOID_REFUND_PENDING`), REQ-FB-022) cannot be completed end-to-end until ADR-007 is accepted and implemented; the WON/LOST branches of REQ-FB-021 are not blocked. Mapping `Void (2)` to `PAYOUT(stake)` under ADR-006 unchanged is explicitly rejected by the concept brief §5 and must not be used as a shortcut.

---

## 5. Functional Requirements (Slice 1 + Prerequisites)

Conventions: `REQ-FB-001`–`REQ-FB-032` are in scope for the ADR-007 prerequisite + Slice 1 gate. `REQ-FB-101`+ are deferred placeholders (§7) that exist so every concept MUST is traced, not implemented. Every behavioural requirement carries Given-When-Then acceptance criteria (AC); non-behavioural requirements carry a verification scenario in the same form. Priorities follow the BA work-item template (`P0` = Slice 1 gate-blocking).

### 5.1 Prerequisites and boundaries

#### REQ-FB-001 — ADR-006 wallet contract is the only money path

- **Priority:** `P0` · **Status:** dependency (design landed `online-casino#52`; implementation `online-casino#103`) · **Source:** concept §1, §3A.2, §3A.3, §6 prerequisite context, §8 Handoff Notes item 4 (API Designer)
- **Statement:** The Sportsbook must move all stake/payout money exclusively through `casino`'s ADR-006 REST contract (`POST .../wagers`, `POST .../payouts`) as game service `virtual-football`; it must never write to `casino`'s database or ledger directly. The ADR-006 contract surface also includes the read-only reconciliation lookup `GET /v1/internal/wallets/{playerId}/ledger-entries` — explicitly not a money path (read-only, zero `FOR UPDATE` locks).
- **Acceptance Criteria:**
  - **Given** the Sportsbook is configured with `allowedGameIds: ["virtual-football"]`, **When** it calls `/v1/internal/wallets/**` with its per-service RS256 service JWT, **Then** `casino` accepts the call under ADR-006 only for `gameId = "virtual-football"` and rejects any other game id fail-closed.
  - **Given** the sweeper reconciles a `WAGER_UNKNOWN` bet, **When** it calls `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={betId}&type=WAGER&gameId=virtual-football`, **Then** it authenticates with the per-service Service JWT (never the player JWT), `casino` acquires zero `FOR UPDATE` locks, an unauthorized `gameId` returns a pre-DB `403 GAME_ACCESS_DENIED`, absence or cross-`gameId` mismatch returns a leak-free `404 LEDGER_ENTRY_NOT_FOUND`, and no `Idempotency-Key` header is required.
  - **Given** any Slice 1 money-movement path (wager, payout), **When** the ledger is inspected, **Then** every entry is traceable to an ADR-006 call in `casino`; zero direct cross-database writes occur.

#### REQ-FB-002 — ADR-007 `VOID`/`REFUND` extension (prerequisite, open)

- **Priority:** `P0` · **Status:** `blocked` on ADR-007 authoring + acceptance (tracked as `gnovoab/ai-task-board#125` — `WI-FB-001`, owner `architect`, Status Todo, blocked by `#123` human sign-off) · **Source:** concept §1 (Definition of Success), §5 (Wallet Contract decision), §6 (Prerequisite), §8 Handoff Notes item 2 (Architect)
- **Statement:** Before Slice 1 refund paths are built, `casino` must provide the ADR-007 contract surface stated in the brief: a `VOID`/`REFUND` ledger type (Flyway `V4`), `POST /v1/internal/wallets/{playerId}/refunds`, mutual exclusion with `PAYOUT` per `(wallet_id, external_reference_id)`, refund amount capped at `<= priorWager.amount`, and refunds permitted for `SELF_EXCLUDED` players within the bounded settlement window. Exact ADR-007 design (schema, error codes, reason codes) is owned by the ADR-007 document, not by this requirements document.
- **Acceptance Criteria:**
  - **Given** ADR-007 is accepted, **When** a `VOID` selection or TOCTOU-rejected wager is refunded via `POST .../refunds`, **Then** the ledger records a `VOID`/`REFUND` entry — never a `PAYOUT` — and transaction history/GGR/RTP reporting are not distorted.
  - **Given** a bet that has already received a `PAYOUT` for `(wallet_id, external_reference_id)`, **When** a refund for the same pair is attempted, **Then** the second money movement is rejected by the mutual-exclusion rule.
  - **Given** ADR-007 is not yet accepted/implemented, **When** Slice 1 planning is reviewed, **Then** all refund-dependent REQs (REQ-FB-019, REQ-FB-020, the VOID branch of REQ-FB-021, REQ-FB-022) are reported as blocked; the WON/LOST branches of REQ-FB-021 are not blocked; no `PAYOUT(stake)` fallback for voids is scheduled.

#### REQ-FB-003 — Strictly play-money (`PLAY`) inside `online-casino`

- **Priority:** `P0` · **Source:** concept §1, §2, §4 ("Strictly Play-Money Inside `online-casino`")
- **Statement:** All football betting in Slice 1 uses `PLAY` credits only. No real-money rails, payment processors, or licensing claims are introduced. The UI must make the play-money nature clear where bets are placed.
- **Acceptance Criteria:**
  - **Given** a player placing a Slice 1 bet, **When** the betslip is shown, **Then** stakes and balances are denominated in `PLAY` credits and no real-money payment option exists anywhere in the flow.
  - **Given** the full Slice 1 diff, **When** reviewed, **Then** zero real-money/payment integration code or configuration is present.

#### REQ-FB-004 — Service boundaries (Engine agnostic; Sportsbook consumer; `casino` zero-Kafka)

- **Priority:** `P0` · **Source:** concept §3A.1–3A.3, §4
- **Statement:** Three boundaries are normative: (1) the Engine is operator- and currency-agnostic and knows nothing about players, bets, wallets, self-exclusion, or `casino` JWTs; (2) the Sportsbook owns the local read model, betslip validation, singles placement, quarantine buffer, and settlement outbox/dispatcher, integrating with `casino` exclusively via ADR-006/ADR-007 REST; (3) `casino` remains the authoritative ledger/identity/compliance boundary with zero Kafka dependency.
- **Acceptance Criteria:**
  - **Given** the Engine codebase and its events, **When** inspected, **Then** no player, bet, wallet, self-exclusion, or JWT concepts appear in Engine events, schemas, or configuration.
  - **Given** the `casino` service, **When** its dependencies are inspected, **Then** no Kafka producer/consumer exists in `casino`; all Sportsbook→`casino` money movement is REST under ADR-006/ADR-007.
  - **Given** a future external operator exists, **When** integration is considered, **Then** the only sanctioned path is the future Edge Partner Feed Gateway (REQ-FB-107); the Engine requires no `online-casino`-specific changes to remain operator-agnostic.

### 5.2 Engine — Slice 1 feed production

#### REQ-FB-005 — Single league, 90-minute schedule, single-writer simulation

- **Priority:** `P0` · **Source:** concept §1, §3B.1, §5 (Match Duration & Bet Types), §6 Slice 1
- **Statement:** Slice 1 simulates a single virtual soccer league on a real-time 90-minute match schedule (`FIXTURE` ~90m pre-kickoff). Match simulation is single-writer (single-writer match scheduler/lease): exactly one writer creates/progresses a given match (`seriesId`) at a time.
- **Acceptance Criteria:**
  - **Given** Slice 1 is running, **When** fixtures are listed, **Then** exactly one league is simulated on the 90-minute cadence; multi-league scale-up (§6 Slice 2, ~67 matches / 7 leagues) is not present.
  - **Given** two racing scheduler instances, **When** the same match is claimed, **Then** only the single-writer lease holder schedules state transitions for that `seriesId`; the loser produces no events for it.
  - **Given** the simulated clock, **When** a match is created ~90m before kickoff, **Then** its `FIXTURE` event is emitted at creation (see REQ-FB-007).

#### REQ-FB-006 — Transactional Outbox only (atomic state + outbox; ArchUnit-enforced)

- **Priority:** `P0` · **Source:** concept §3B.1, §4 ("Transactional Outbox Only (Enforced by ArchUnit)"), §6 Slice 1, §7 failure mode 6
- **Statement:** Engine state changes and their `outbox_events` rows commit in a single PostgreSQL transaction; a single-threaded ordered outbox relay publishes to Kafka. Engine classes outside `..infrastructure.outbox..` must never import Kafka producer APIs (ArchUnit rule). The same outbox-only discipline applies to the Sportsbook's `settlement_outbox` writes (committed with the bet transition, relayed by the dispatcher in REQ-FB-022).
- **Acceptance Criteria:**
  - **Given** a simulated event (fixture, odds, result), **When** it is generated, **Then** the PostgreSQL state change and the `outbox_events` row commit atomically — there is no execution path that persists one without the other (no dual-write loss, failure mode 6).
  - **Given** the Engine codebase, **When** `./gradlew check` runs the ArchUnit suite, **Then** any Kafka-producer import outside `..infrastructure.outbox..` fails the build.
  - **Given** accumulated outbox rows, **When** the relay runs, **Then** events publish in commit order per match (ordered relay), preserving per-`seriesId` causal order.

#### REQ-FB-007 — `FIXTURE` publication

- **Priority:** `P0` · **Source:** concept §3B.1 step 1, §6 Slice 1
- **Statement:** On match creation the Engine persists match state plus an outbox row (`matchSeq = 1`, type `FIXTURE`, keyed by `seriesId`) in one PostgreSQL transaction; the relay publishes it to `vs.soccer.match-events.v1` keyed by `seriesId`.
- **Acceptance Criteria:**
  - **Given** the scheduler creates a match, **When** the transaction commits, **Then** exactly one `FIXTURE` event with `matchSeq = 1` and the new `seriesId` is queued.
  - **Given** a consumer reading `vs.soccer.match-events.v1`, **When** it processes the topic partition for a `seriesId`, **Then** `FIXTURE` is the first event for that `seriesId`.

#### REQ-FB-008 — Pre-match `ODDS` publication (Slice 1)

- **Priority:** `P0` · **Source:** concept §1, §3B.1 step 2 (Slice 1 pre-match), §6 Slice 1
- **Statement:** For Slice 1 the Engine publishes full active-market pre-match odds snapshots carrying explicit `validUntil`, `oddsVersion`, `sequenceNumber`, and contextual `info` (`sc`, `co`, `pl`, `plsc`). Live in-play snapshots and event-driven suspensions are Slice 2 (REQ-FB-101). A first publication at or after `kickoffAt` carries market and selections as `CLOSED` (REQ-FB-029).
- **Acceptance Criteria:**
  - **Given** a scheduled Slice 1 match, **When** pre-match odds are published, **Then** each snapshot carries all of `validUntil`, `oddsVersion`, `sequenceNumber`, and `info` (`sc`, `co`, `pl`, `plsc`) — no snapshot is published without an explicit `validUntil`.
  - **Given** two consecutive odds snapshots for one `seriesId`, **When** their `sequenceNumber`s are compared, **Then** they are strictly increasing and `oddsVersion` changes exactly when the odds values change.

#### REQ-FB-009 — Event schema, ordering, and encoding

- **Priority:** `P0` · **Source:** concept §3B.1, §5 (Event Schema Encoding; Kafka Topic Topology), §6 Slice 1, §8 Handoff Notes item 4 (API Designer)
- **Statement:** All Slice 1 feed events (`FIXTURE`, `ODDS`, `RESULT`) travel on the single `seriesId`-partitioned topic `vs.soccer.match-events.v1` (preserving broker-level causal ordering per match), carry `schemaVersion` and a unique `messageId`, and use typed enums (`WON`/`LOST`/`VOID`, `OPEN`/`SUSPENDED`/`CLOSED`), string-encoded `BigDecimal` odds, and an explicit `snapshotType`. Legacy numeric sentinels (`1`/`0`/`2`, `val=0`/omission = suspended) must not be produced; omission/sentinel shapes are treated only as a fail-closed defensive guard plus anomaly alert on consumption. Schema compatibility mode (`BACKWARD_TRANSITIVE`) and the AsyncAPI 3.0/JSON Schema contract are owned by the API Designer stage (concept brief §8 Handoff Notes item 4, API Designer); this REQ pins the behavioural requirements those contracts must satisfy. A match whose odds are first published at or after `kickoffAt` emits its `ODDS` event with status `CLOSED`, keeping the sequence gap-free (REQ-FB-029).
- **Acceptance Criteria:**
  - **Given** any Slice 1 event on `vs.soccer.match-events.v1`, **When** it is deserialized, **Then** `schemaVersion`, `messageId`, `sequenceNumber`, and `seriesId` are present and selection results use the typed `WON`/`LOST`/`VOID` enum — never numeric sentinels.
  - **Given** odds values in any event, **When** inspected, **Then** odds are string-encoded decimals; no binary floating-point representation appears on the wire.
  - **Given** a schema-incompatible evolution, **When** `BACKWARD_TRANSITIVE` validation runs in CI, **Then** the build fails rather than deploying a breaking schema.

#### REQ-FB-010 — `RESULT` publication; closed selections are irreversible

- **Priority:** `P0` · **Source:** concept §3B.1 step 4, §6 Slice 1 + out-of-scope (result corrections), §7
- **Statement:** The Engine settles selections as `WON`, `LOST`, or `VOID` (with the `partial` flag where applicable) atomically in PostgreSQL plus `outbox_events`, and publishes `RESULT` in real time as selections close. Closed selections are strictly irreversible and never reopen in v1; result corrections/clawbacks are deferred (REQ-FB-111).
- **Acceptance Criteria:**
  - **Given** a selection closes, **When** the Engine's transaction commits, **Then** the result (`WON`/`LOST`/`VOID`, `partial` where applicable) and its outbox row are committed together and a `RESULT` event is published on the `seriesId`-keyed topic.
  - **Given** a closed selection, **When** any later Engine tick or replay runs, **Then** the selection result never changes and the selection never returns to `OPEN`.

#### REQ-FB-011 — Read-only Snapshot REST API (bootstrap / gap recovery)

- **Priority:** `P0` · **Source:** concept §3A.1, §6 Slice 1, §8 Handoff Notes item 4 (API Designer)
- **Statement:** The Engine exposes a read-only Snapshot REST API — `GET /v1/matches/active` and `GET /v1/matches/{seriesId}/snapshot` — for Sportsbook bootstrap and gap recovery. It exposes no mutation operations. Access-control details are owned by the architecture/API-design stages (explicit delegation, §11 A2); the read-only property is normative here.
- **Acceptance Criteria:**
  - **Given** the Engine Snapshot API, **When** `GET /v1/matches/active` is called, **Then** the currently active matches (with current market/selection state sufficient for bootstrap) are returned and no state changes.
  - **Given** a `seriesId`, **When** `GET /v1/matches/{seriesId}/snapshot` is called, **Then** a consistent snapshot for recovery is returned; unknown `seriesId` fails closed (not found, no fabricated state).
  - **Given** the API surface, **When** inspected, **Then** no `POST`/`PUT`/`PATCH`/`DELETE` snapshot-mutation endpoint exists.

### 5.3 Sportsbook consumption, read model, and failure isolation

#### REQ-FB-012 — Kafka consumer: idempotent, ordered, zero-HTTP fast transaction

- **Priority:** `P0` · **Source:** concept §3B.3 step 1, §6 Slice 1
- **Statement:** The Sportsbook consumer validates `schemaVersion`, deduplicates by `messageId` in `processed_feed_messages`, verifies monotonic `sequenceNumber` per `seriesId`, and applies events in a fast local PostgreSQL transaction with zero HTTP inside Kafka `poll()`. The Kafka offset is committed only after the database commit.
- **Acceptance Criteria:**
  - **Given** a redelivered event whose `messageId` is already in `processed_feed_messages`, **When** it is consumed again, **Then** it is a no-op (no duplicate state transition, no duplicate settlement row).
  - **Given** an event whose `sequenceNumber` is not greater than the last applied sequence for its `seriesId`, **When** consumed, **Then** it is not applied out of order (fenced by monotonic sequencing; see REQ-FB-029).
  - **Given** a `RESULT` event, **When** the consumer processes it, **Then** no outbound HTTP call occurs inside `poll()`; the offset commits only after the local transaction commits.

#### REQ-FB-013 — Local read model with odds-freshness (TTL) state, fail-closed

- **Priority:** `P0` · **Source:** concept §1 (Operator goal), §3A.2, §4 (Compliance Is Fail-Closed), §5 (Odds 60s TTL Enforcement, Direction B)
- **Statement:** The Sportsbook maintains a local match/market/selection read model with TTL state derived from each odds snapshot's `validUntil`. Stale, expired, missing, or anomalous feed state suspends betting fail-closed (see also REQ-FB-025, REQ-FB-026, REQ-FB-029).
- **Acceptance Criteria:**
  - **Given** the Sportsbook has no snapshot for a match (missing snapshot), **When** a player tries to bet on it, **Then** betting is suspended — the market is never treated as open by default.
  - **Given** an odds snapshot whose `validUntil` has passed (per injected `Clock`), **When** betslip validation runs, **Then** the selection is treated as expired/suspended, not `OPEN`.

#### REQ-FB-014 — Poison-message quarantine per `seriesId` + DLQ (`< 20h` replay SLA)

- **Priority:** `P0` · **Source:** concept §3B.3 step 3 (Direction A), §5 (Poison `RESULT` Handling), §6 Slice 1, §7 failure mode 3
- **Statement:** A deterministic poison `RESULT` (schema/deserialization/unknown-selection error) fails fast and quarantines **only** that `seriesId`: `matches.quarantined = true`, all its markets auto-suspend, betting and (later) cashout on it are blocked, subsequent events for that `seriesId` are buffered in `(partition, offset)` order, an alert copy is published to the consumer-owned `vs.soccer.sportsbook.dlq.v1` topic, and the offset is committed so sibling matches on the partition continue uninterrupted. In Slice 1, operators replay quarantined/DLQ'd events via a documented operational runbook procedure within a strict `< 20h` SLA (inside ADR-006's `48h` `SELF_EXCLUDED` payout window); no backoffice control or replay HTTP endpoint ships in Slice 1 (§11 A4; OD-5 is the Slice 2 operator-API gate).
- **Acceptance Criteria:**
  - **Given** a poison `RESULT` for match A on a partition also carrying match B, **When** it is consumed, **Then** only A is quarantined/suspended; B's events continue to be processed without head-of-line blocking.
  - **Given** match A is quarantined, **When** further events for A arrive, **Then** they are buffered in `(partition, offset)` order (not applied, not dropped) and betting on A is blocked.
  - **Given** a quarantined event, **When** quarantine occurs, **Then** an alert copy exists on `vs.soccer.sportsbook.dlq.v1` and the original offset is committed.
  - **Given** the documented ops replay runbook procedure (§11 A4), **When** the quarantined buffer is replayed after the cause is fixed, **Then** events apply in buffered order and the match unsuspends only through the replay path — replay completes within the `< 20h` SLA; no backoffice HTTP replay endpoint is required in Slice 1.

#### REQ-FB-015 — Transient infra failures: pause partition, never skip offsets

- **Priority:** `P0` · **Source:** concept §3B.3 step 3 (Direction A), §7 failure mode 3
- **Statement:** Transient infrastructure failures (PostgreSQL down, `55P03` lock timeout) pause the partition with bounded backoff; offsets are never skipped for transient failures. This path is distinct from deterministic poison handling (REQ-FB-014).
- **Acceptance Criteria:**
  - **Given** PostgreSQL is unavailable while consuming, **When** the consumer hits the failure, **Then** consumption pauses with bounded backoff and resumes from the last committed offset — zero events are skipped.
  - **Given** a `55P03` lock timeout during event application, **When** it occurs, **Then** the transaction rolls back and the event is retried after backoff, not quarantined as poison and not offset-skipped.

### 5.4 Player authentication, bet placement, and the TOCTOU barrier

#### REQ-FB-016 — Player/service authentication at the Sportsbook edge

- **Priority:** `P0` · **Source:** concept §2 (Players), §3A.2, §4 (Compliance Is Fail-Closed)
- **Statement:** Player requests require a valid RS256 player JWT verified locally by the Sportsbook against `casino`'s `GET /.well-known/jwks.json`. Calls to `casino` `/v1/internal/wallets/**` authenticate with the Sportsbook's own per-service RS256 service JWT (player JWTs are not forwarded as wallet credentials) and static `allowedGameIds: ["virtual-football"]`. Unverifiable signatures fail closed.
- **Acceptance Criteria:**
  - **Given** a request with an expired, malformed, or unknown-`kid` player JWT, **When** it reaches the Sportsbook, **Then** it is rejected fail-closed and no betslip/wager action occurs.
  - **Given** a wager/payout/refund call to `casino`, **When** inspected, **Then** it carries the Sportsbook per-service RS256 service JWT for `virtual-football`; the caller's player JWT is not presented to `casino` as the wallet credential.
  - **Given** a guest (unauthenticated) user, **When** they attempt to place a bet, **Then** they are blocked and prompted to authenticate; only logged-in `ACTIVE` players place bets (eligibility enforcement itself is `casino`'s `403 SELF_EXCLUDED`, REQ-FB-026).

#### REQ-FB-017 — Single-bet submission and pre-HTTP check (short TX, `PENDING_WAGER`)

- **Priority:** `P0` · **Source:** concept §3B.2 steps 1–2, §5 (Match Duration & Bet Types — singles-only)
- **Statement:** A logged-in `ACTIVE` player submits a **single** bet carrying `(seriesId, marketId, selectionCode, stake, expectedOdds, oddsVersion)` plus a client `Idempotency-Key`. Before any HTTP call, in a short local transaction, the Sportsbook verifies: competition control is `ACTIVE` (Slice 1 has no backoffice control plane — REQ-FB-103 — so this check passes trivially in Slice 1 and becomes load-bearing in Slice 2), the match is not quarantined, the selection is `OPEN` (no `selection_results` row), `clock.instant() <= validUntil`, kickoff has not passed (REQ-FB-029), and the offered odds still match (`expectedOdds`/`oddsVersion`). On success it inserts `bets(status = PENDING_WAGER)`.
- **Acceptance Criteria:**
  - **Given** a valid single-bet submission against an `OPEN`, fresh, non-quarantined selection with matching odds, **When** the pre-HTTP check runs, **Then** a `bets` row exists in `PENDING_WAGER` before any wallet HTTP call is made.
  - **Given** a submission whose selection already has a `selection_results` row, is quarantined, is expired (`clock.instant() > validUntil`), or whose `expectedOdds`/`oddsVersion` no longer match, **When** the pre-check runs, **Then** no `PENDING_WAGER` row and no wallet call occur; the player is rejected fail-closed.
  - **Given** a duplicate submission with the same client `Idempotency-Key` and payload, **When** resubmitted, **Then** no second bet/`PENDING_WAGER` row is created; a multi-selection (accumulator/combo) submission is rejected — Slice 1 is singles-only (REQ-FB-109).

#### REQ-FB-018 — Wallet debit outside the DB transaction (ADR-006 `/wagers`)

- **Priority:** `P0` · **Source:** concept §3B.2 step 3
- **Statement:** The Sportsbook calls `casino` `POST /v1/internal/wallets/{playerId}/wagers` with `externalReferenceId = {betId}`, `Idempotency-Key = wager:{betId}`, `gameId = "virtual-football"`, outside any local DB transaction (never hold a transaction across HTTP). Outcomes: explicit `403 SELF_EXCLUDED`, `422 INSUFFICIENT_FUNDS`, or terminal `503` → bet `FAILED`; ambiguous read timeout → bet `WAGER_UNKNOWN` for sweeper reconciliation (REQ-FB-020).
- **Acceptance Criteria:**
  - **Given** a `PENDING_WAGER` bet, **When** the wager call returns success, **Then** the bet proceeds to the finalize barrier (REQ-FB-019) carrying the confirmed debit; the local DB transaction is not held open during the HTTP call.
  - **Given** `casino` responds `403 SELF_EXCLUDED` or `422 INSUFFICIENT_FUNDS`, **When** the outcome is recorded, **Then** the bet is `FAILED` and no finalize/acceptance occurs.
  - **Given** `casino` responds with terminal `503`, **When** the outcome is recorded, **Then** the bet is `FAILED` (definitive non-acceptance), distinct from the ambiguous `WAGER_UNKNOWN` path.
  - **Given** the wager call times out ambiguously, **When** the outcome is recorded, **Then** the bet is `WAGER_UNKNOWN` — never silently treated as debited or not-debited.

#### REQ-FB-019 — Finalize barrier (TOCTOU closure) and compensating refund

- **Priority:** `P0` · **Source:** concept §3B.2 step 4, §7 failure mode 1
- **Statement:** After the wallet debit, a short finalize transaction locks `market_selections FOR SHARE` (serializing cleanly against `ODDS` suspension/`RESULT` closure acquiring `FOR UPDATE`), then re-verifies `OPEN`, result `IS NULL`, `clock.instant() <= validUntil`, and that kickoff has not passed (REQ-FB-029). Valid → `bet` transitions to `OPEN` and confirmation is returned. Suspended/closed/expired mid-flight → `bet` transitions to `REJECTED_REFUND_PENDING` and a durable `settlement_outbox` row is inserted for ADR-007 `POST /v1/internal/wallets/{playerId}/refunds` (`amount = stake`, `Idempotency-Key = refund:{betId}`). This closes the bet-placement TOCTOU where a goal/`RESULT` arrives during the `/wagers` HTTP call.
- **Acceptance Criteria:**
  - **Given** a confirmed debit and a selection that is still `OPEN` with `result IS NULL`, `clock.instant() <= validUntil`, and kickoff not passed (REQ-FB-029) at finalize, **When** the barrier transaction commits, **Then** the bet is `OPEN` and the player receives confirmation.
  - **Given** a confirmed debit but the selection closed/suspended/expired during the HTTP call, **When** the barrier re-verifies, **Then** the bet is `REJECTED_REFUND_PENDING` (never `OPEN`, never past-posted) and exactly one `settlement_outbox` refund row (`refund:{betId}`, `amount = stake`) exists.
  - **Given** a concurrent `RESULT` closure holding `market_selections FOR UPDATE`, **When** finalize requests `FOR SHARE`, **Then** the two serialize — the outcome is either a cleanly accepted pre-closure `OPEN` bet (settled by that `RESULT`) or a cleanly rejected refund, never a half-accepted bet.

#### REQ-FB-020 — `WAGER_UNKNOWN` sweeper reconciliation (late debit → automatic refund)

- **Priority:** `P0` · **Source:** concept §3B.2 step 3, §7 failure mode 7
- **Statement:** An asynchronous sweeper reconciles `WAGER_UNKNOWN` bets **only via the read-only `GET /v1/internal/wallets/{playerId}/ledger-entries` lookup** (`externalReferenceId = {betId}`, `type = WAGER`, `gameId = "virtual-football"`, ADR-006), never by re-POSTing `POST /v1/internal/wallets/{playerId}/wagers` from a background sweeper (which could cause a surprise late debit). A `200 OK` confirms the wager committed; absence (`404 LEDGER_ENTRY_NOT_FOUND`) means the wager did not commit / no late debit. If the wager is confirmed debited after market suspension/closure/TTL expiry (or after passing the finalize window), the bet is automatically routed to `REJECTED_REFUND_PENDING` via ADR-007 `/refunds` instead of being accepted as a past-posted bet. The lookup runs with the Sportsbook's per-service RS256 Service JWT (never the player JWT), acquires zero `FOR UPDATE` locks at `casino`, and consumes the separate `LOOKUP` rate budget. The terminal mapping for a confirmed-absent wager is owned by the ADR-006/ADR-007 architecture stage (explicit delegation, §11 A3), though the ADR-006 design maps confirmed-absent to `FAILED`; the normative Slice 1 behaviour is that a `WAGER_UNKNOWN` bet is never accepted `OPEN` on assumption.
- **Acceptance Criteria:**
  - **Given** a `WAGER_UNKNOWN` bet, **When** the sweeper reconciles it, **Then** it calls `GET /v1/internal/wallets/{playerId}/ledger-entries?externalReferenceId={betId}&type=WAGER&gameId=virtual-football` with the per-service Service JWT (never the player JWT), never `POST /wagers`; the lookup holds zero `FOR UPDATE` locks at `casino` and consumes the separate `LOOKUP` budget.
  - **Given** a `WAGER_UNKNOWN` bet whose lookup returns `200 OK` confirming the debit committed after the market closed/suspended/expired, **When** the sweeper reconciles it, **Then** the existing late-debit closure/refund routing applies — the bet becomes `REJECTED_REFUND_PENDING` and exactly one refund is issued via ADR-007 — it is never accepted late.
  - **Given** a `WAGER_UNKNOWN` bet whose lookup returns `404 LEDGER_ENTRY_NOT_FOUND`, **When** the sweeper reconciles it, **Then** the wager did not commit / no late debit occurs, the bet is never accepted `OPEN`, and the terminal confirmed-absent mapping is per §11 A3 (the ADR-006 design maps confirmed-absent to `FAILED`).
  - **Given** a live match still playing while reconciliation is pending, **When** the default/unknown state is observed by any placement path, **Then** the bet is not treated as `OPEN` (no past-posting by timeout).
  - **Given** the sweeper runs, **When** a wager is confirmed, **Then** confirmation is idempotent — repeated sweeper passes never double-debit or double-refund the same `betId`.

### 5.5 Settlement

#### REQ-FB-021 — `RESULT` application and bet settlement transitions

- **Priority:** `P0` · **Source:** concept §3B.3 step 1, §3B.1 step 4
- **Statement:** On `RESULT`, in one fast local transaction: validate `schemaVersion`, deduplicate `messageId`, verify monotonic `sequenceNumber` (REQ-FB-012), lock `market_selections FOR UPDATE`, record the irreversible selection result, transition matching `OPEN` bets (`ORDER BY id`) to `SETTLED_WIN_PAYOUT_PENDING` / `SETTLED_LOST` / `SETTLED_VOID_REFUND_PENDING`, and insert the corresponding `settlement_outbox` rows — then commit DB, then commit the Kafka offset. Zero HTTP occurs inside the consumer.
- **Acceptance Criteria:**
  - **Given** a `RESULT` of `WON` for a selection with `OPEN` bets, **When** the transaction commits, **Then** each such bet is `SETTLED_WIN_PAYOUT_PENDING` with exactly one payout `settlement_outbox` row, processed in `ORDER BY id`.
  - **Given** a `RESULT` of `VOID`, **When** the transaction commits, **Then** affected bets are `SETTLED_VOID_REFUND_PENDING` with a refund outbox row (ADR-007), never a payout row.
  - **Given** a selection already holding a recorded result, **When** a duplicate/second `RESULT` is consumed, **Then** the recorded result is unchanged and no bet transitions twice (closed selections are irreversible, REQ-FB-010).
  - **Given** bets already in a terminal state (e.g., `FAILED`, `REJECTED_REFUND_PENDING`), **When** `RESULT` applies, **Then** those bets are untouched by the settlement transition.

#### REQ-FB-022 — Rate-paced async settlement dispatcher (`settlement_outbox`)

- **Priority:** `P0` · **Source:** concept §1 (Learning goal), §3B.3 step 2, §5 (Wallet Settlement Execution), §6 Slice 1, §7 failure mode 2
- **Statement:** A separate worker pool drains `settlement_outbox` (`FOR UPDATE SKIP LOCKED`) at a pace strictly below the relevant `casino` per-service rate budgets — `PAYOUT` for payouts, `WAGER` for wagers, and `LOOKUP` for reconciliation lookups (each `600 req/min` default; the `/refunds` rate budget is defined by the open ADR-007 design) — and the `60%` HikariCP bulkhead, calling `POST /payouts` for `WON` and `POST /refunds` for `VOID`/rejected-wager refunds. The dispatcher is fully decoupled from Kafka consumer threads (zero outbound HTTP inside `poll()`), which eliminates FT fan-out tripping the per-service `600 req/min` budgets/`60%` bulkhead and causing Kafka rebalance storms (failure mode 2). Dispatcher submission is idempotent per bet: retries never create a second `PAYOUT` or `REFUND` in `casino`.
- **Acceptance Criteria:**
  - **Given** an FT fan-out settling many bets at once, **When** the dispatcher drains `settlement_outbox`, **Then** outbound calls to `casino` stay strictly below the relevant per-service budgets (`PAYOUT` for payouts; `/refunds` per open ADR-007 design) and the `60%` bulkhead, and Kafka consumption is never blocked by wallet HTTP latency.
  - **Given** multiple dispatcher replicas, **When** they drain the same outbox, **Then** `FOR UPDATE SKIP LOCKED` leasing ensures each row is claimed by exactly one worker at a time.
  - **Given** a dispatcher crash after calling `casino` but before recording completion, **When** the row is retried, **Then** `casino` idempotency prevents a duplicate payout/refund for the same bet.

#### REQ-FB-023 — `LOST` bets never call `casino`

- **Priority:** `P0` · **Source:** concept §3B.3 step 2 ("never calling `casino` for `LOST` (`0.00`)")
- **Statement:** A `LOST` settlement is terminal locally (`SETTLED_LOST`, `0.00`); no payout/refund call is made to `casino` and no money-movement outbox row is dispatched for it.
- **Acceptance Criteria:**
  - **Given** a `RESULT` of `LOST`, **When** settlement completes, **Then** the bet is `SETTLED_LOST`, zero wallet HTTP calls were made for it, and the player's balance is unchanged by the settlement (stake was already debited at placement).

#### REQ-FB-024 — Settlement sweeper halt and alerting (inherited ADR-006 bounds)

- **Priority:** `P0` · **Source:** concept §3B.3 step 2 ("Follows `ADR-006`'s `< 20h` sweeper halt + `1h` `WARN` alerting")
- **Statement:** The async settlement/reconciliation sweepers follow ADR-006's operational bounds: a `1h` `WARN` alert when settlement is lagging, and a `< 20h` halt (`RECONCILIATION_REQUIRED`-class stop) rather than unbounded silent lag. Quarantine replay SLA `< 20h` (REQ-FB-014) sits inside ADR-006's `48h` `SELF_EXCLUDED` payout window.
- **Acceptance Criteria:**
  - **Given** undrained settlement/reconciliation work ageing past `1h`, **When** the threshold crosses, **Then** a `WARN` alert is emitted (no silent lag).
  - **Given** work ageing toward the `< 20h` bound, **When** the halt threshold is reached, **Then** the sweeper halts/escalates per ADR-006 instead of continuing to drain stale work silently.

### 5.6 Cross-cutting Slice 1 requirements

#### REQ-FB-025 — Market-state precedence lattice (fail-closed ordering)

- **Priority:** `P0` · **Source:** concept §4 ("Market-State Precedence Lattice (Fail-Closed Direction B)"), §6 Slice 2
- **Statement:** Bet placement (and, in Slice 3, cashout) evaluates market state synchronously in this precedence order: `Backoffice All disable` > `Backoffice Odds disable` > `Match Quarantined` > `RESULT closed (irreversible)` > `MATCH_NOTIFICATIONS (HT/FT)` > `ODDS suspended` > `TTL expired (validUntil)` > `Active OPEN odds`. Slice 1 implements and tests the ordering over the states that exist in Slice 1 (quarantined > RESULT-closed > ODDS-suspended > TTL-expired > OPEN); the backoffice-disable and HT/FT/notification rungs arrive with Slice 2 (REQ-FB-102, REQ-FB-103) and must slot into the same lattice without inverting it (explicit interpretation, §11 A1).
- **Acceptance Criteria:**
  - **Given** a quarantined match whose selection also has an expired TTL, **When** placement is evaluated, **Then** the quarantine rung decides (betting blocked) — the outcome never depends on evaluation shortcuts that skip higher rungs.
  - **Given** a selection with a recorded `RESULT` that also looks `OPEN` in a stale read model, **When** placement is evaluated, **Then** `RESULT closed` wins and the bet is rejected.
  - **Given** no rung blocks, **When** `validUntil` has passed, **Then** `TTL expired` blocks placement even if odds are otherwise present.

#### REQ-FB-026 — Compliance fail-closed; zero PII/JWT logging

- **Priority:** `P0` · **Source:** concept §4 ("Compliance is Fail-Closed"), project `AGENTS.md §3`
- **Statement:** Self-excluded players cannot place new wagers (`casino` returns `403 SELF_EXCLUDED`; the Sportsbook records `FAILED` per REQ-FB-018). Feed/odds staleness, missing snapshots, and quarantine states all fail closed by suspending betting; clock-skew anomaly fail-closed handling is Slice 2 (REQ-FB-101, §11 A5). Raw PII, passwords, and JWTs are never logged (including error paths, DLQ alerts, and traces).
- **Acceptance Criteria:**
  - **Given** a player who self-excludes, **When** they attempt a new wager, **Then** `casino`'s `403 SELF_EXCLUDED` results in a `FAILED` bet and no `OPEN` bet is ever created.
  - **Given** any Slice 1 log line, DLQ alert copy, metric, or trace produced during faults (auth failure, poison message, wallet errors), **When** inspected, **Then** it contains zero raw PII, passwords, player JWTs, or service JWTs.
  - **Given** JWKS signature verification is unavailable, **When** a player request arrives, **Then** it fails closed (rejected), never accepted on trust.

#### REQ-FB-027 — Deadlock-free lock ordering and `lock_timeout`

- **Priority:** `P0` · **Source:** concept §4 ("Deadlock-Free Lock Ordering"), §3B.2/§3B.3/§3B.4
- **Statement:** Football lock order is `matches` → `market_selections` (`FOR SHARE` for bet/cashout; `FOR UPDATE` for `ODDS`/`RESULT`) → `bets (FOR UPDATE ORDER BY id)` → `settlement_outbox`. PostgreSQL `lock_timeout = 5000ms` is set via HikariCP `connection-init-sql`; `55P03`/`40P01` surface as `503`. The `casino`-side order (`advisory(identity_hash)` → `players (FOR UPDATE)` → `wallets (FOR UPDATE)` → child tables) is a prerequisite dependency under ADR-006/ADR-007 (REQ-FB-001, REQ-FB-002), not re-implemented by football.
- **Acceptance Criteria:**
  - **Given** concurrent bet placement, `RESULT` application, and dispatcher drain under load/concurrency tests, **When** they contend, **Then** no deadlock cycle occurs (consistent global lock order); any `55P03`/`40P01` surfaces as `503`, never as a corrupt/half-applied transition.
  - **Given** the football datasource configuration, **When** inspected, **Then** `lock_timeout = 5000ms` is applied via HikariCP `connection-init-sql` on every connection.
  - **Given** settlements transition many bets, **When** `RESULT` applies, **Then** bets are locked `FOR UPDATE ORDER BY id` (REQ-FB-021).

#### REQ-FB-028 — Server-authoritative outcomes: injected `Clock` and `RngPort` only

- **Priority:** `P0` · **Source:** concept §4 ("Server-Authoritative Outcomes"), §6 Slice 1, project `AGENTS.md §3`
- **Statement:** All match RNG, odds pricing, and settlements run exclusively on the Java backend with a deterministic injected `java.time.Clock` and injected `RngPort`. Client-supplied time or randomness is never trusted; business logic never calls `LocalDate.now()`/`Instant.now()` directly.
- **Acceptance Criteria:**
  - **Given** the backend codebase, **When** ArchUnit/static checks run, **Then** no direct `Instant.now()`/`LocalDate.now()` call exists in business logic and all randomness flows through `RngPort`.
  - **Given** the same seed/`RngPort` script and `Clock` script, **When** the simulation is replayed in tests, **Then** the produced event stream is byte-for-byte deterministic (no non-deterministic RNG replay, failure mode 6).

#### REQ-FB-029 — Odds freshness fencing: event-time `validUntil`, monotonic sequences

- **Priority:** `P0` · **Source:** concept §3B.1 step 2, §5 (Odds 60s TTL Enforcement, Direction B), §7 failure mode 4
- **Statement:** Freshness is enforced against event-time `validUntil` (never receive-time), checked synchronously at placement and finalize via the injected `Clock` (`clock.instant() <= validUntil`). Monotonic per-`seriesId` `sequenceNumber` fences stale replays, and the `<= validUntil` boundary is inclusive. In Slice 1 this applies to pre-match odds as published; clock-skew tolerance, the NTP skew guard, future-timestamp rejection, and the live cadence-vs-grace numbers are Slice 2 (REQ-FB-101, open decision OD-2; §11 A5, consistent with concept brief §6).
- **Acceptance Criteria:**
  - **Given** Kafka lag delays an odds snapshot past its `validUntil`, **When** the player submits against its `oddsVersion`, **Then** placement is rejected as expired even though the snapshot was just received (receive-time freshness is never used).
  - **Given** an older `sequenceNumber` arriving after a newer one for the same `seriesId`, **When** consumed, **Then** it does not overwrite newer odds/state (monotonic fencing, REQ-FB-012).
  - **Given** `validUntil` exactly equal to `clock.instant()`, **When** placement/finalize checks run, **Then** the boundary is inclusive (`<= validUntil` accepts, per concept §3B.2).
  - **Given** `clock.instant()` is after the match `kickoffAt`, even with a future `validUntil`, **When** placement/finalize/reconciliation checks run, **Then** placement is rejected `ODDS_EXPIRED` and an already debited bet becomes `REJECTED_REFUND_PENDING`; `clock.instant()` equal to `kickoffAt` is still accepted.

#### REQ-FB-030 — Lobby-launched player UI (browse, place singles, view settled bets)

- **Priority:** `P0` · **Source:** concept §2 (Players), §3B.2 step 1, §6 Slice 1 (Sportsbook UI)
- **Statement:** Slice 1 ships a Lobby-launched UI in `online-casino` where a logged-in `ACTIVE` player browses Slice 1 fixtures and pre-match odds, submits single bets (REQ-FB-017 payload) with a client `Idempotency-Key`, receives confirmation only on `OPEN`, sees rejections/refund-pending states without balance fabrication, and views settled bets. Charged-off/failed states (`FAILED`, `REJECTED_REFUND_PENDING`, `WAGER_UNKNOWN`) are surfaced honestly — an unconfirmed balance is never displayed as settled.
- **Acceptance Criteria:**
  - **Given** an `ACTIVE` player launching virtual football from the `casino` Lobby, **When** the fixtures list loads, **Then** Slice 1 matches and their current pre-match odds (fresh ones only; expired markets shown suspended/unavailable) are browsable.
  - **Given** a successfully finalized bet, **When** confirmation is shown, **Then** it reflects the `OPEN` state; **given** a `REJECTED_REFUND_PENDING` outcome, **When** shown, **Then** it is presented as refund-pending (stake returning via ADR-007), never as an accepted bet or a win.
  - **Given** a settled bet (`WON`/`LOST`/`VOID`), **When** the player views bet history, **Then** the outcome matches the `casino` ledger (one `PAYOUT`, zero calls for `LOST`, one `REFUND` for `VOID`).

#### REQ-FB-031 — W3C Trace Context propagation (Kafka headers & REST)

- **Priority:** `P1` · **Source:** concept §4 (Workspace Tech Stack), §6 Slice 1
- **Statement:** W3C Trace Context propagates across Kafka headers and REST calls (Engine → Kafka → Sportsbook → `casino`) so a single bet/settlement can be traced end-to-end. No PII/JWT material is propagated in trace attributes (REQ-FB-026).
- **Acceptance Criteria:**
  - **Given** an end-to-end bet placement and settlement, **When** traces are inspected, **Then** Engine publication, Sportsbook consumption, wager, and settlement spans share one trace context via Kafka headers and REST propagation.
  - **Given** any span attributes, **When** inspected, **Then** they contain no PII, passwords, or JWTs.

#### REQ-FB-032 — Workspace stack and quality gates

- **Priority:** `P0` · **Source:** concept §4 ("Workspace Tech Stack & Quality Gates"), project `AGENTS.md §3`
- **Statement:** Slice 1 builds on Java 21 (`--release 21`), Spring Boot 4.2.0, Gradle 9.9.3 (`./gradlew`), PostgreSQL + Flyway, Kafka + Testcontainers (PostgreSQL + Kafka), OpenAPI 3.1 + AsyncAPI 3.0 / JSON Schema (`BACKWARD_TRANSITIVE`), with TypeScript/React UI. Gates: `./gradlew check` (Spotless, Error Prone, NullAway, ArchUnit, JaCoCo ≥ 85% line / 80% branch) + `./gradlew pitest` (≥ 80% mutation score); frontend `npm run check`.
- **Acceptance Criteria:**
  - **Given** the Slice 1 backend, **When** `./gradlew check` and `./gradlew pitest` run against Testcontainers PostgreSQL + Kafka, **Then** all gates pass (Spotless, Error Prone, NullAway, ArchUnit including outbox/`Clock`/`RngPort` rules, JaCoCo ≥ 85%/80%, Pitest ≥ 80%).
  - **Given** the Slice 1 frontend, **When** `npm run check` runs, **Then** it passes green.
  - **Given** the legacy PHP Laravel/Lumen + AMQP + HTTP webhook description in the concept brief §2, **When** implementation is planned, **Then** it is treated as domain reference only; all implementation uses the Java 21 / Spring Boot stack above.

---

## 6. Cross-Cutting Non-Functional Requirements

| Category | Requirement (trace) |
| --- | --- |
| **Security & Privacy** | RS256 player JWT verified locally via JWKS, fail-closed (REQ-FB-016); per-service RS256 service JWTs to `casino` (including the read-only `GET /ledger-entries` lookup, which runs with zero `FOR UPDATE` locks and pre-DB `allowedGameIds`), `allowedGameIds: ["virtual-football"]` (REQ-FB-001, REQ-FB-020); zero PII/passwords/JWTs in logs, DLQ alerts, metrics, or traces (REQ-FB-026). Backoffice RBAC/audit is Slice 2 / open decision OD-5 (REQ-FB-103); Slice 1 quarantine replay is an ops runbook procedure per §11 A4 (no backoffice HTTP endpoint in Slice 1). |
| **Compliance** | `403 SELF_EXCLUDED` blocks new wagers fail-closed; refunds permitted for `SELF_EXCLUDED` within the bounded settlement window per ADR-007 brief expectations (REQ-FB-002, REQ-FB-026). Play-money only (REQ-FB-003). |
| **Reliability** | Transactional Outbox only, ArchUnit-enforced (REQ-FB-006); zero HTTP inside Kafka `poll()` (REQ-FB-012, REQ-FB-022); per-`seriesId` quarantine + DLQ, `< 20h` SLA (REQ-FB-014); transient pause-never-skip (REQ-FB-015); `WAGER_UNKNOWN` reconciled only via the read-only `GET /ledger-entries` lookup (REQ-FB-020); offset commits only after DB commit (REQ-FB-012). |
| **Performance / Bulkheads** | Reference full scale ~67 concurrent matches / ~150 msg/min is Slice 2 (REQ-FB-104); Slice 1 is single-league (REQ-FB-005). Settlement pacing strictly below the relevant per-service budgets (`PAYOUT`/`WAGER`/`LOOKUP`, `600 req/min` default each; `/refunds` budget per open ADR-007 design) and the `60%` HikariCP bulkhead (REQ-FB-022) is normative already in Slice 1. Throughput headroom confirmation is open decision OD-3. |
| **Concurrency** | Global lock order + `lock_timeout = 5000ms` + `55P03`/`40P01` → `503` (REQ-FB-027); TOCTOU finalize barrier (REQ-FB-019); single-winner transitions via `FOR UPDATE` (REQ-FB-021). |
| **Determinism** | Injected `Clock` + `RngPort` everywhere; deterministic replay (REQ-FB-028); event-time `validUntil` + monotonic `sequenceNumber` fencing (REQ-FB-029). |
| **Observability** | W3C Trace Context across Kafka headers & REST (REQ-FB-031); `1h WARN` / `< 20h` halt alerting (REQ-FB-024). Micrometer SLO metrics (`vs.odds.age_seconds`, `vs.feed.clock_skew_seconds`, `vs.results.dlq.total`) are Slice 2 (REQ-FB-104). |
| **Quality Gates** | `./gradlew check`, `./gradlew pitest`, `npm run check` (REQ-FB-032). |

---

## 7. Scope Disposition — Slice 2, Slice 3, and v1 Out of Scope (Deferred, Not Dropped)

The following concept items are **explicitly deferred**. Each carries a `REQ-FB-1xx` placeholder so traceability (§9) is complete; none of them is part of the Slice 1 definition of done (§2), and none may be silently pulled into Slice 1 PRs.

#### REQ-FB-101 — (Slice 2, deferred) Live in-play `ODDS`, cadence/`validUntil` grace, event-driven suspensions, skew guard

- **Priority:** `P1` · **Status:** `deferred — Slice 2` · **Source:** concept §3B.1 step 2 (live), §5 (Direction B), §6 Slice 2, §7 open question 2/4
- **Statement (future):** Live 90-minute in-play odds snapshots publish faster than the hard TTL (or with explicit `validUntil = occurredAt + cadence + grace`), plus immediate event-driven `ODDS` suspension/reprice messages on goals, red cards, or backoffice overrides, serialized through the per-match writer so an in-flight tick can never overwrite an operator kill-switch. Includes the NTP skew guard / future-timestamp rejection and the in-play acceptance-delay hook decision (OD-2, OD-4).
- **Future AC sketch:** Given a goal/red-card event, When it occurs, Then a suspension/reprice `ODDS` message for that `seriesId` is published immediately after the triggering sequence with no intervening stale `ODDS` accepted for betting.

#### REQ-FB-102 — (Slice 2, deferred) `MATCH_STATUS` and `MATCH_NOTIFICATIONS`

- **Priority:** `P1` · **Status:** `deferred — Slice 2` · **Source:** concept §3B.1 step 3, §6 Slice 2
- **Statement (future):** Minute-by-minute score/clock/state (`PLAY`, `HT`, `FT`) via `MATCH_STATUS` and `HT`/`FT` milestone `MATCH_NOTIFICATIONS` publish on the same `seriesId`-keyed topic; the HT/FT rung of the precedence lattice (REQ-FB-025) activates with this slice.
- **Future AC sketch:** Given a match enters `HT`, When the notification publishes, Then betting evaluation applies the `MATCH_NOTIFICATIONS (HT/FT)` lattice rung before `ODDS suspended`/`TTL expired`.

#### REQ-FB-103 — (Slice 2, deferred) Backoffice control plane + compacted control topic

- **Priority:** `P1` · **Status:** `deferred — Slice 2` · **Source:** concept §2 (Backoffice Operators), §3B.1 step 5, §5 (Kafka Topic Topology), §6 Slice 2, §7 open question 5
- **Statement (future):** Competition control changes (`Active`, `Odds disable`, `All disable`, force odds `0`) publish immediately to the compacted `vs.soccer.control.v1` topic (keyed by `competitionId`) so kill switches never queue behind match-event lag. The control plane uses separate operator/admin authentication (never `ROLE_PLAYER`) with audit logging; authentication/RBAC design is open decision OD-5. Slice 1's only operational capability is the REQ-FB-014 ops replay runbook procedure (§11 A4); no backoffice control or replay HTTP endpoint ships before OD-5 is resolved (Slice 2).
- **Future AC sketch:** Given an operator sets `All disable` for a competition, When the compacted control message publishes, Then placement on that competition's matches is blocked immediately without waiting behind match-event lag, and the action is audit-logged.

#### REQ-FB-104 — (Slice 2, deferred) Delivery-delay auto-disable hysteresis, SLO metrics, multi-league scale-up

- **Priority:** `P1` · **Status:** `deferred — Slice 2` · **Source:** concept §2 (Environment & Scale), §6 Slice 2, §7 open question 2/3
- **Statement (future):** Automated livescore/betting disable on sustained delivery delay with hysteresis (no flapping), Micrometer SLO metrics (`vs.odds.age_seconds`, `vs.feed.clock_skew_seconds`, `vs.results.dlq.total`), and multi-league scale-up to 7 leagues / ~67 concurrent matches (~150 messages/min) verified under load/lag/failover tests. Concrete cadence/grace/hysteresis numbers and `casino` throughput headroom are open decisions OD-2/OD-3.
- **Future AC sketch:** Given sustained delivery lag beyond the OD-2 threshold, When auto-disable triggers, Then betting disables once and does not flap when a single healthy tick arrives; metrics `vs.odds.age_seconds`, `vs.feed.clock_skew_seconds`, and `vs.results.dlq.total` are emitted.

#### REQ-FB-105 — (Slice 3, deferred) Full Live Cashout (single-winner, serialized)

- **Priority:** `P2` · **Status:** `deferred — Slice 3` · **Source:** concept §1 (Slice 3 DoS), §3B.4, §6 Slice 3, §7 failure mode 5, §7 open question 1
- **Statement (future):** A player requests cashout on an `OPEN` bet; the Sportsbook acquires `market_selections FOR SHARE` → `bets FOR UPDATE`, re-verifies fresh non-suspended `ODDS` (`clock.instant() <= validUntil`) and non-quarantined state, and executes the single-winner transition `OPEN → CASHED_OUT_PAYOUT_PENDING` inserting one `settlement_outbox` row (`payout:{betId}`). Any subsequent FT `RESULT` sees a terminal bet state and is a strict no-op — eliminating Cashout-vs-`RESULT` double payout (failure mode 5). The self-exclusion-on-cashout policy is open decision OD-1 and must be resolved with the Security Reviewer + Code Owner before Slice 3.
- **Future AC sketch:** Given a concurrent cashout request and FT `RESULT` for the same `OPEN` bet, When both race, Then exactly one terminal transition/outbox row wins and the loser is a strict no-op (zero double payouts under `CountDownLatch`/`CyclicBarrier` tests).

#### REQ-FB-106 — (Slice 3, deferred) Early Payout, Golden Goal, live draw rules

- **Priority:** `P2` · **Status:** `deferred — Slice 3` · **Source:** concept §1 (Slice 3 DoS), §3B.4, §6 Slice 3
- **Statement (future):** Early Payout (e.g., 2-goal-lead trigger), Golden Goal, and live draw rules run safely via the same serialized single-winner `bets FOR UPDATE` transition (`OPEN` → terminal) as REQ-FB-105, proven with concurrency tests (`CountDownLatch`/`CyclicBarrier`) showing zero Cashout-vs-`RESULT` double payouts.
- **Future AC sketch:** Given the Early Payout/Golden Goal trigger fires concurrently with `RESULT`, When both are serialized, Then the bet reaches exactly one terminal paid state and exactly one `PAYOUT` is dispatched.

#### REQ-FB-107 — (v1 out of scope, deferred) External B2B Partner Feed Gateway (Slice 4)

- **Priority:** `P2` · **Status:** `deferred — v1 out` · **Source:** concept §1, §2, §4, §5 (External Real-Money Integrator Access), §6 out-of-scope
- **Statement:** External (including real-money) B2B integrators are **out of scope for v1**. A future Edge Partner Feed Gateway (signed HTTP webhooks / gRPC / SSE or isolated edge Kafka mirror) under separate regulatory/commercial governance and security threat model is the only sanctioned path (Slice 4). Direct external partner access to internal Kafka is rejected and must not be built.
- **Future AC sketch:** Given an external integrator credential, When it attempts direct internal-Kafka access, Then access is denied; all feed delivery flows through the authenticated Edge Partner Feed Gateway.

#### REQ-FB-108 — (v1 out of scope, deferred) Partial cashout and multi-step progressive payouts

- **Priority:** `P2` · **Status:** `deferred — v1 out` · **Source:** concept §6 out-of-scope
- **Statement:** Partial cashout and multi-step progressive payouts on a single bet are **out of scope for v1** (they require multi-leg payout references beyond the 1:1 `WAGER`→`PAYOUT`/`REFUND` model).
- **Future AC sketch:** Given a partial-cashout attempt in v1, When submitted, Then it is rejected (no multi-leg payout reference is created).

#### REQ-FB-109 — (v1 out of scope, deferred) Multi-match accumulators / combo bets

- **Priority:** `P2` · **Status:** `deferred — v1 out` · **Source:** concept §5 (Match Duration & Bet Types), §6 out-of-scope
- **Statement:** Accumulators/combo bets are **out of scope for v1**; v1 is singles-only. This also avoids multi-match AB-BA settlement deadlocks in v1.
- **Future AC sketch:** Given a v1 submission naming more than one selection/match, When validated, Then it is rejected as a combo/accumulator (out of scope).

#### REQ-FB-110 — (v1 out of scope, deferred) Multi-day outright / season-winner markets spanning `> 48h`

- **Priority:** `P2` · **Status:** `deferred — v1 out` · **Source:** concept §6 out-of-scope
- **Statement:** Outright/season-winner markets spanning `> 48h` are **out of scope for v1** (incompatible with ADR-006's `48h` `SELF_EXCLUDED` payout window unless extended per-service).
- **Future AC sketch:** Given a proposed outright market spanning `> 48h` in v1, When reviewed, Then it is rejected/deferred until the per-service payout-window extension exists.

#### REQ-FB-111 — (v1 out of scope, deferred) Result corrections / clawbacks

- **Priority:** `P2` · **Status:** `deferred — v1 out` · **Source:** concept §6 out-of-scope, §3B.1 step 4
- **Statement:** Result corrections/clawbacks are **out of scope for v1**; closed selections are strictly immutable in v1 (REQ-FB-010).
- **Future AC sketch:** Given a closed selection in v1, When a correction/clawback is attempted, Then no API path exists to mutate it (immutability is structural, not merely procedural).

#### REQ-FB-112 — (v1 out of scope, deferred) Additional virtual sports (basketball, tennis, baseball)

- **Priority:** `P2` · **Status:** `deferred — v1 out` · **Source:** concept §6 out-of-scope (football first; additional virtual sports deferred until football proves the blueprint)
- **Statement:** Additional virtual sports (`basketball`, `tennis`, `baseball`) are **out of scope for v1** and will reuse the Engine/Sportsbook blueprint only after football proves it (concept brief §6 out-of-scope).
- **Future AC sketch:** Given Slice 1 planning, When the sport backlog is reviewed, Then football is the only sport in scope and tennis/basketball/baseball appear only as deferred blueprint consumers.

---

## 8. Failure Modes (concept §7) — Coverage Summary

| # | Failure mode (concept §7) | Mitigation REQ(s) |
| --- | --- | --- |
| 1 | Bet-placement TOCTOU (goal/`RESULT` arrives during `/wagers` HTTP call) | REQ-FB-017, REQ-FB-019 (two-phase `PENDING_WAGER` + `FOR SHARE` finalize barrier + ADR-007 refund) |
| 2 | FT fan-out tripping `casino` `600 req/min` / `60%` bulkhead and causing Kafka rebalances | REQ-FB-012, REQ-FB-022 (zero HTTP in `poll()`; rate-paced `settlement_outbox` dispatcher) |
| 3 | Poison `RESULT` head-of-line blocking or ordering corruption | REQ-FB-014 (per-`seriesId` quarantine + DLQ `< 20h`), REQ-FB-015 (transient pause, never skip) |
| 4 | 60s cadence vs. 60s TTL sawtooth blackout & clock skew | REQ-FB-008, REQ-FB-029 (explicit event-time `validUntil`, monotonic fencing); clock-skew tolerance/rejection and concrete live cadence/grace numbers deferred to Slice 2 (REQ-FB-101, OD-2) |
| 5 | Cashout / Early Payout vs. `RESULT` double payout or split-brain | REQ-FB-105, REQ-FB-106 (Slice 3 single-winner transition; deferred — no cashout exists in Slice 1) |
| 6 | Engine dual-write loss or non-deterministic RNG replay | REQ-FB-006 (atomic PG + outbox, ArchUnit), REQ-FB-028 (deterministic `Clock`/`RngPort`) |
| 7 | Ambiguous `WAGER_UNKNOWN` timeout while a live match keeps playing | REQ-FB-018, REQ-FB-020 (sweeper reconciles only via the read-only `GET /ledger-entries` lookup, never re-POST `/wagers`; late debit → automatic ADR-007 refund) |

Failures 1–4, 6, 7 are Slice 1 requirements (failure mode 4's clock-skew tolerance/guard and future-timestamp rejection are Slice 2, REQ-FB-101, per concept brief §6 — §11 A5). Failure 5 is Slice 3 by design (concept §3B.4 is explicitly a Slice 3 journey); it is traced here and in REQ-FB-105/106 rather than silently dropped.

---

## 9. Traceability Matrix (concept brief → REQ IDs)

Every concept section heading and MUST below appears in this table. Concept headings covered: §1 Problem & Goal; §2 Target User & Context; §3 Bounded Contexts & End-to-End Journeys (§3A Service Boundary Topology (Confirmed by Panel); §3B End-to-End Feed & Betting Journeys); §4 Feasibility, Constraints & Non-Negotiables; §5 Key Decisions & Trade-Offs; §6 MVP Scope vs. Later; §7 Risks, Edge Cases & Open Questions (Known Failure Modes & Mitigations (Validated by Advisory Panel); Open Questions for Next Stage (Architect / Security Reviewer / BA)); §8 Handoff Notes. "REQ-FB-1xx" rows are deferred dispositions (§7), traced so nothing is dropped.

| Concept brief section / MUST | REQ IDs |
| --- | --- |
| §1 Problem & Goal — Engine goal (operator-agnostic feed producer; 90-min seasons/rounds/squads/minute events; pre-match + live odds; Kafka ~67 matches / ~150 msg/min at full scale) | REQ-FB-004, REQ-FB-005, REQ-FB-008 (pre-match, Slice 1); REQ-FB-101, REQ-FB-104 (live + full scale, deferred) |
| §1 Problem & Goal — Operator goal (`online-casino` consumer; PLAY singles via ADR-006+ADR-007; 60s TTL fail-closed; idempotent Won/Lost/Void settlement) | REQ-FB-001, REQ-FB-002, REQ-FB-013, REQ-FB-016, REQ-FB-017, REQ-FB-021, REQ-FB-022, REQ-FB-023, REQ-FB-029 |
| §1 Problem & Goal — Learning & engineering goal (Transactional Outbox, per-match sequencing, per-match quarantine/DLQ without head-of-line blocking, rate-paced settlement, fail-closed live trading) | REQ-FB-006, REQ-FB-009, REQ-FB-014, REQ-FB-022, REQ-FB-025 |
| §1 Definition of Success — Prerequisite ADR-007 `VOID`/`REFUND` + `/refunds` (voids/TOCTOU refunds never masquerade as winning `PAYOUT`s) | REQ-FB-002 |
| §1 Definition of Success — Slice 1 (single league; `FIXTURE`/`ODDS`/`RESULT` `WON`/`LOST`/`VOID` via Outbox→Kafka; ADR-006 singles; rate-paced dispatcher) | REQ-FB-005, REQ-FB-007, REQ-FB-008, REQ-FB-010, REQ-FB-017, REQ-FB-018, REQ-FB-022 |
| §1 Definition of Success — Slice 2 (live in-play `ODDS`, skew-bounded `validUntil`, event-driven suspensions, `MATCH_STATUS`, `MATCH_NOTIFICATIONS`, kill switches + hysteresis) | REQ-FB-101, REQ-FB-102, REQ-FB-103, REQ-FB-104 (all deferred) |
| §1 Definition of Success — Slice 3 (Early Payout, Golden Goal, Full Live Cashout; serialized locking vs concurrent `RESULT`) | REQ-FB-105, REQ-FB-106 (deferred) |
| §2 Target User & Context — Players (logged-in, PLAY, Lobby-launched) | REQ-FB-003, REQ-FB-016, REQ-FB-030 |
| §2 Target User & Context — Backoffice Operators (distinct from `ROLE_PLAYER`; circuit breakers; replay quarantined/DLQ within `< 20h` SLA) | REQ-FB-014 (Slice 1 replay via documented ops runbook, §11 A4 — no backoffice HTTP endpoint), REQ-FB-103 (deferred Slice 2 control plane) |
| §2 Target User & Context — Future External B2B Integrators (out of scope v1; future Partner Feed Gateway only, never internal Kafka) | REQ-FB-004, REQ-FB-107 (deferred) |
| §2 Target User & Context — Environment & Scale (Docker Compose + PostgreSQL + Kafka + Spring Boot 4.2.0 / Java 21 / Gradle 9.9.3 + TS/React; ~67 matches / 7 leagues / ~150 msg/min reference; legacy PHP note is reference only) | REQ-FB-005 (Slice 1 single league), REQ-FB-032, REQ-FB-104 (deferred scale) |
| §3A.1 Service Boundary — Engine (operator/currency-agnostic; owns leagues/seasons/fixtures/squads/single-writer RNG/pricing/results/control states/PG+Outbox/Kafka/Snapshot REST `GET /v1/matches/active`, `GET /v1/matches/{seriesId}/snapshot`) | REQ-FB-004, REQ-FB-005, REQ-FB-006, REQ-FB-011; live pricing/control states deferred to REQ-FB-101/REQ-FB-103 |
| §3A.2 Service Boundary — Sportsbook (read model + TTL, betslip validation, singles, cashout Slice 3, quarantine buffer, `bets`/`selection_results`/`settlement_outbox` + dispatcher; ADR-006/007 REST only; JWKS-local player JWT; per-service RS256 JWT; `allowedGameIds: ["virtual-football"]`; read-only `GET /ledger-entries` reconciliation lookup) | REQ-FB-001, REQ-FB-004, REQ-FB-013, REQ-FB-016, REQ-FB-017, REQ-FB-020, REQ-FB-021, REQ-FB-022; cashout deferred REQ-FB-105 |
| §3A.3 Service Boundary — `casino` Core (zero Kafka; authoritative ledger/identity/compliance behind `/v1/internal/wallets/**`) | REQ-FB-001, REQ-FB-004 |
| §3B.1 Journey 1 step 1 — `FIXTURE` (~90m pre-kickoff; single-writer scheduler; state + outbox `matchSeq = 1` in one PG TX; ordered relay → `vs.soccer.match-events.v1` keyed by `seriesId`) | REQ-FB-005, REQ-FB-006, REQ-FB-007 |
| §3B.1 Journey 1 step 2 — `ODDS` (Slice 1 pre-match; Slice 2 live; `validUntil`/`oddsVersion`/`sequenceNumber`/`info` `sc`/`co`/`pl`/`plsc`; immediate event-driven suspensions serialized per-match) | REQ-FB-008, REQ-FB-009, REQ-FB-029 (Slice 1); REQ-FB-101 (deferred live) |
| §3B.1 Journey 1 step 3 — `MATCH_STATUS` & `MATCH_NOTIFICATIONS` (Slice 2; `PLAY`/`HT`/`FT`) | REQ-FB-102 (deferred) |
| §3B.1 Journey 1 step 4 — `RESULT` (real-time; `WON`/`LOST`/`VOID` + `partial`; atomic PG + outbox; closed selections irreversible, never reopen) | REQ-FB-010, REQ-FB-021 |
| §3B.1 Journey 1 step 5 — Backoffice Circuit Breakers (Slice 2; `Active`/`Odds disable`/`All disable`/force `0` → compacted `vs.soccer.control.v1` keyed by `competitionId`) | REQ-FB-103 (deferred) |
| §3B.2 Journey 2 step 1 — Single-bet submission (`seriesId`/`marketId`/`selectionCode`/`stake`/`expectedOdds`/`oddsVersion` + client `Idempotency-Key`) | REQ-FB-017, REQ-FB-030 |
| §3B.2 Journey 2 step 2 — Pre-HTTP check & local persist (short TX; control ACTIVE; not quarantined; `OPEN`; `clock.instant() <= validUntil`; odds match; insert `PENDING_WAGER`) | REQ-FB-017 |
| §3B.2 Journey 2 step 3 — Wallet debit outside DB TX (`POST .../wagers`; `externalReferenceId = {betId}`; `Idempotency-Key = wager:{betId}`; `403`/`422`/terminal `503` → `FAILED`; ambiguous timeout → `WAGER_UNKNOWN` sweeper reconciles only via read-only `GET /ledger-entries` lookup → `REJECTED_REFUND_PENDING` via ADR-007) | REQ-FB-018, REQ-FB-020 |
| §3B.2 Journey 2 step 4 — Finalize barrier (short TX; `market_selections FOR SHARE`; re-verify `OPEN`/`result IS NULL`/`clock.instant() <= validUntil`; valid → `OPEN`; else `REJECTED_REFUND_PENDING` + `settlement_outbox` ADR-007 refund `amount = stake`, `Idempotency-Key = refund:{betId}`) | REQ-FB-019, REQ-FB-027 |
| §3B.3 Journey 3 step 1 — Fast local consumer TX (zero HTTP in `poll()`; `schemaVersion`; `processed_feed_messages` dedup; monotonic `sequenceNumber`; `FOR UPDATE` lock; irreversible result; `OPEN` bets `ORDER BY id` → `SETTLED_WIN_PAYOUT_PENDING`/`SETTLED_LOST`/`SETTLED_VOID_REFUND_PENDING`; outbox rows; DB commit then offset commit) | REQ-FB-012, REQ-FB-021 |
| §3B.3 Journey 3 step 2 — Rate-paced dispatcher (`FOR UPDATE SKIP LOCKED`; strictly below the relevant per-service budgets — `PAYOUT`/`WAGER`/`LOOKUP`, `600 req/min` default each; `/refunds` budget per open ADR-007 design — and `60%` bulkhead; `POST /payouts` WON / `POST /refunds` VOID+rejected; never `casino` for `LOST` `0.00`; ADR-006 `< 20h` halt + `1h WARN`) | REQ-FB-022, REQ-FB-023, REQ-FB-024 |
| §3B.3 Journey 3 step 3 — Error handling Direction A (transient: pause + backoff, never skip; poison: per-`seriesId` quarantine + buffer in `(partition, offset)` order + DLQ `vs.soccer.sportsbook.dlq.v1` + commit offset; siblings continue; replay via documented ops runbook `< 20h` inside `48h` window; no backoffice HTTP endpoint in Slice 1, §11 A4) | REQ-FB-014, REQ-FB-015 |
| §3B.4 Journey 4 — Live Cashout & Early Payout (Slice 3; `FOR SHARE` → `bets FOR UPDATE`; fresh-odds/quarantine re-verify; single-winner `OPEN` → terminal; one `payout:{betId}` outbox row; later FT `RESULT` is strict no-op) | REQ-FB-105, REQ-FB-106 (deferred) |
| §4 Non-negotiable — Strictly Play-Money Inside `online-casino` (`PLAY` only; no real-money rails/licensing; future real-money B2B needs separate Edge Gateway + governance) | REQ-FB-003, REQ-FB-107 (deferred) |
| §4 Non-negotiable — Server-Authoritative Outcomes (backend-only RNG/pricing/settlement; deterministic injected `java.time.Clock` and `RngPort`) | REQ-FB-028 |
| §4 Non-negotiable — Compliance is Fail-Closed (`403 SELF_EXCLUDED`; staleness/missing-snapshot/quarantine suspension in Slice 1, clock-skew anomaly fail-closed deferred to Slice 2 REQ-FB-101; never log PII/passwords/JWTs) | REQ-FB-013, REQ-FB-016, REQ-FB-026 |
| §4 Non-negotiable — Market-State Precedence Lattice (`All disable` > `Odds disable` > `Match Quarantined` > `RESULT closed` > `MATCH_NOTIFICATIONS (HT/FT)` > `ODDS suspended` > `TTL expired (validUntil)` > `Active OPEN odds`; evaluated at placement + cashout) | REQ-FB-025 (Slice 1 rungs), REQ-FB-102, REQ-FB-103, REQ-FB-105 (deferred rungs) |
| §4 Non-negotiable — Transactional Outbox Only (ArchUnit: Engine outside `..infrastructure.outbox..` never imports Kafka producer APIs) | REQ-FB-006 |
| §4 Non-negotiable — Deadlock-Free Lock Ordering (`casino`: advisory→players→wallets→child; football: `matches` → `market_selections` → `bets (ORDER BY id)` → `settlement_outbox`; `lock_timeout = 5000ms` via HikariCP `connection-init-sql`; `55P03`/`40P01` → `503`) | REQ-FB-027 (football), REQ-FB-001, REQ-FB-002 (`casino` side as dependency) |
| §4 Non-negotiable — Workspace Tech Stack & Quality Gates (Java 21, Spring Boot 4.2.0, Gradle 9.9.3, PostgreSQL+Flyway, Kafka+Testcontainers, OpenAPI 3.1 + AsyncAPI 3.0 `BACKWARD_TRANSITIVE`, W3C Trace Context; `./gradlew check` JaCoCo ≥85%/80% + `./gradlew pitest` ≥80%; `npm run check`) | REQ-FB-009, REQ-FB-031, REQ-FB-032 |
| §5 Decision — Wallet contract via ADR-007 extension (reject mapping Void to `PAYOUT(stake)`) | REQ-FB-002 |
| §5 Decision — Kafka topic topology (single `seriesId`-partitioned `vs.soccer.match-events.v1`, `delete` 7d + compacted `vs.soccer.control.v1` + consumer DLQ; reject per-type topics) | REQ-FB-007, REQ-FB-009, REQ-FB-014; control topic deferred REQ-FB-103 |
| §5 Decision — Poison `RESULT` handling Direction A (per-`seriesId` quarantine + DLQ `< 20h`; pause partition on transient; reject in-partition blocking retry and blind offset skip) | REQ-FB-014, REQ-FB-015 |
| §5 Decision — Odds 60s TTL Direction B (event-time `validUntil` + monotonic `sequenceNumber` in Slice 1; skew guard + immediate suspensions deferred to Slice 2; reject receive-time TTL and naive 60s-tick check) | REQ-FB-029; live cadence numbers and skew guard deferred REQ-FB-101 (OD-2) |
| §5 Decision — Wallet settlement execution (async `settlement_outbox` + rate-paced dispatcher; reject HTTP inside `poll()`) | REQ-FB-021, REQ-FB-022 |
| §5 Decision — External real-money access via future Edge Partner Feed Gateway (reject direct external Kafka ACL access) | REQ-FB-107 (deferred) |
| §5 Decision — Event schema encoding (typed AsyncAPI/JSON Schema enums, string `BigDecimal` odds, explicit `snapshotType`; reject numeric sentinels) | REQ-FB-009 |
| §5 Decision — Match duration & bet types v1 (real-time 90m, −90m `FIXTURE` lead; singles-only; reject accelerated matches and v1 accumulators) | REQ-FB-005, REQ-FB-017, REQ-FB-109 (deferred) |
| §5 Decision — Delivery strategy (3-slice ODD roadmap + ADR-007 prerequisite; defer External Gateway to Slice 4) | §2, §7 (REQ-FB-101–REQ-FB-112 deferred dispositions) |
| §6 Prerequisite — ADR-007 (Flyway `V4` `VOID`/`REFUND` on `ledger_entries`; mutual exclusion vs `PAYOUT` per `(wallet_id, external_reference_id)`; `POST .../refunds` under dual-chain RS256, players→wallets lock, two-tier dedup, `amount <= priorWager.amount`, `SELF_EXCLUDED` permitted in bounded window) | REQ-FB-002 |
| §6 Slice 1 — Engine (single league, 90m, deterministic RNG+Clock, PG+Outbox ArchUnit, single-threaded ordered relay, match-events topic, monotonic `sequenceNumber`, `schemaVersion`, Snapshot REST API) | REQ-FB-005, REQ-FB-006, REQ-FB-007, REQ-FB-008, REQ-FB-009, REQ-FB-010, REQ-FB-011, REQ-FB-028 |
| §6 Slice 1 — Sportsbook (consumer `processed_feed_messages` idempotency, per-`seriesId` quarantine + DLQ `< 20h` with ops runbook replay, two-phase placement ADR-006 + TOCTOU + ADR-007 refunds, `WAGER_UNKNOWN` read-only ledger-entries lookup, `settlement_outbox` dispatcher strictly below per-service budgets, W3C Trace Context, Lobby UI fixtures/singles/settled) | REQ-FB-012, REQ-FB-014, REQ-FB-017, REQ-FB-018, REQ-FB-019, REQ-FB-020, REQ-FB-022, REQ-FB-030, REQ-FB-031 |
| §6 Slice 2 — Direction B (live odds + grace/cadence + immediate suspensions, `MATCH_STATUS`/`MATCH_NOTIFICATIONS`, skew guard, full lattice, backoffice control plane + compacted control topic, delay auto-disable hysteresis, SLO metrics, 7-league/~67-match scale verification) | REQ-FB-101, REQ-FB-102, REQ-FB-103, REQ-FB-104 (deferred) |
| §6 Slice 3 — Special mechanics (Early Payout 2-goal trigger, Golden Goal, live draw rules, Full Live Cashout; single-winner `FOR UPDATE`; `CountDownLatch`/`CyclicBarrier` zero-double-payout tests) | REQ-FB-105, REQ-FB-106 (deferred) |
| §6 Explicitly Out of Scope for v1 — External real-money B2B Partner Feed Gateway (Slice 4, never direct internal Kafka) | REQ-FB-107 (deferred) |
| §6 Explicitly Out of Scope for v1 — Partial Cashout and multi-step progressive payouts | REQ-FB-108 (deferred) |
| §6 Explicitly Out of Scope for v1 — Multi-match Accumulators / Combo bets (singles-only v1) | REQ-FB-109 (deferred) |
| §6 Explicitly Out of Scope for v1 — Multi-day Outright / Season-Winner markets spanning `> 48h` | REQ-FB-110 (deferred) |
| §6 Explicitly Out of Scope for v1 — Result corrections / clawbacks (closed selections immutable) | REQ-FB-111 (deferred), REQ-FB-010 |
| §6 Explicitly Out of Scope for v1 — Additional virtual sports (`basketball`, `tennis`, `baseball`) | REQ-FB-112 (deferred; football first) |
| §7 Failure mode 1 — Bet-placement TOCTOU | REQ-FB-017, REQ-FB-019 (§8) |
| §7 Failure mode 2 — FT fan-out vs `600 req/min` bulkhead | REQ-FB-012, REQ-FB-022 (§8) |
| §7 Failure mode 3 — Poison `RESULT` quarantine/DLQ `< 20h` SLA | REQ-FB-014, REQ-FB-015 (§8) |
| §7 Failure mode 4 — 60s TTL sawtooth / clock-skew | REQ-FB-008, REQ-FB-029; skew tolerance/future-timestamp rejection and cadence numbers deferred to Slice 2 REQ-FB-101 (§8) |
| §7 Failure mode 5 — Cashout-vs-`RESULT` double payout | REQ-FB-105, REQ-FB-106 (deferred Slice 3) (§8) |
| §7 Failure mode 6 — Dual-write loss / RNG replay (single-writer lease + atomic PG/outbox + ArchUnit) | REQ-FB-005, REQ-FB-006, REQ-FB-028 (§8) |
| §7 Failure mode 7 — `WAGER_UNKNOWN` sweeper refund | REQ-FB-018, REQ-FB-020 (§8) |
| §7 Open question 1 — Self-exclusion policy on Full Live Cashout (Slice 3; Security Reviewer + Code Owner before Slice 3) | OD-1 (§10); REQ-FB-105 (deferred) |
| §7 Open question 2 — `ODDS` publish cadence vs `validUntil` grace & auto-disable hysteresis numbers (Slice 2) | OD-2 (§10); REQ-FB-101, REQ-FB-104 (deferred) |
| §7 Open question 3 — `casino` throughput headroom for 67 matches (`600/min`, HikariCP pool, `< 10 payouts/sec`) (Slice 2) | OD-3 (§10); REQ-FB-104 (deferred) |
| §7 Open question 4 — In-play bet acceptance delay (`0s` default now; configurable `2–5s` hook) (Slice 2) | OD-4 (§10); REQ-FB-101 (deferred) |
| §7 Open question 5 — Backoffice control-plane authentication & RBAC + audit logs (Slice 2 operator/admin endpoints + any future quarantine-replay HTTP API) | OD-5 (§10); REQ-FB-103 (deferred); Slice 1 replay is the ops runbook procedure (§11 A4) |
| §7 Open question 6 — Root docs sync (`concept-brief.md` reconciliation housekeeping) | §10 note (non-blocking housekeeping, not a Slice 1 REQ, not silently dropped) |
| §8 Handoff Notes 1–2 — Coordinator tracking (ADR-007 prerequisite before Slice 1; 3 ODD slices alongside slot-engine) + Architect (ADR-007 doc + `architecture.md`) | §4.2, §11 handoff table |
| §8 Handoff Notes 3 — Business Analyst (this document: GWT SDD for ADR-007 surface + Slice 1) | §5 (REQ-FB-001–REQ-FB-032) |
| §8 Handoff Notes 4 — API Designer (`openapi-internal-wallet.yaml` refunds extension; `asyncapi.yaml`; Engine Snapshot + Sportsbook Player/Backoffice OpenAPI) | §11 handoff table (Slice 1 player/snapshot contracts; backoffice API contract follows REQ-FB-103 Slice 2) |
| §8 Handoff Notes 5 — Security Reviewer (ADR-007 refund abuse bounds, Slice 2 RBAC, OD-1 cashout self-exclusion before Slice 2/3 build) | REQ-FB-002, REQ-FB-026, OD-1/OD-5 (§10), §11 handoff table |

**Coverage count:** 32 Slice 1/prerequisite REQs (`REQ-FB-001`–`REQ-FB-032`) + 12 deferred REQs (`REQ-FB-101`–`REQ-FB-106` Slice 2/3, `REQ-FB-107`–`REQ-FB-112` v1-out) = **44 REQs total**, and 5 carried open decisions (OD-1–OD-5) plus one non-blocking housekeeping note (concept Q6).

---

## 10. Open Decisions (Carried Over Explicitly — No Silent Assumptions)

These are the concept brief §7 open questions Q1–Q5, carried verbatim in substance. None is resolved by this document; each names its resolution owner/gate. Slice 1 is not blocked by OD-1–OD-5 except where stated, but Slice 2/3 work items that depend on them must not start implementation until resolved.

- **OD-1 (concept Q1) — Self-exclusion policy on player-initiated Full Live Cashout (Slice 3).** Player JWTs verified locally via `casino` JWKS remain valid up to 15 minutes (ADR-006). Must cashout call `casino` fail-closed to verify `ACTIVE` status, or is cashing out an already-accepted pre-exclusion bet permitted under `AC-SE-8`? *Owner/gate: Security Reviewer + Code Owner, before Slice 3 (REQ-FB-105).*
- **OD-2 (concept Q2) — Exact live `ODDS` publish cadence vs `validUntil` grace & auto-disable hysteresis (Slice 2).** Lock concrete numbers (e.g., emit live `ODDS` every 30s with `validUntil = occurredAt + 60s`, or emit every 60s with `validUntil = occurredAt + 70s`; auto-disable after sustained lag `> 10s` over `30s`, requiring `N` healthy ticks or manual operator ack to re-enable). *Gate: Slice 2 architecture (REQ-FB-101, REQ-FB-104). Slice 1 only requires explicit event-time `validUntil` enforcement and monotonic sequencing (REQ-FB-029); skew tolerance, the NTP skew guard, and future-timestamp rejection are Slice 2 (REQ-FB-101; §11 A5), consistent with concept brief §6.*
- **OD-3 (concept Q3) — `casino` throughput headroom for 67 concurrent matches (Slice 2).** Confirm whether `virtual-football`'s per-service `payout-rate-limit-per-minute` (`600/min` default in ADR-006) and `casino`'s HikariCP pool need tuning, or whether rate-paced draining at `< 10 payouts/sec` is acceptable for play-money `online-casino`. *Gate: Slice 2 capacity verification (REQ-FB-104). Slice 1 normatively stays strictly below the relevant per-service budgets (`600 req/min` default each; REQ-FB-022).*
- **OD-4 (concept Q4) — In-play bet acceptance delay (Slice 2).** Confirm default `0s` in play-money dev with a configurable `2–5s` danger-zone delay hook ready for future real-money operator parity. *Gate: Slice 2 (REQ-FB-101).*
- **OD-5 (concept Q5) — Backoffice control-plane authentication & RBAC (Slice 2).** Define how the Slice 2 internal operator/admin endpoints authenticate and emit audit logs — the control plane (`Active`, `Odds disable`, `All disable`, force odds `0`) plus any future quarantine-replay HTTP API and runbook-access RBAC/controls if required. *Owner: Architect + Security Reviewer; gate: Slice 2 (REQ-FB-103). Slice 1 quarantine replay is the documented ops runbook procedure per §11 A4 and does not depend on OD-5; Slice 1 assumes only that backoffice roles are distinct from `ROLE_PLAYER` (concept §2) and that no backoffice control or replay HTTP endpoint ships in Slice 1.*
- **Concept Q6 (housekeeping, non-blocking) — Root docs sync.** Reconcile the repo-root [`concept-brief.md`](../../concept-brief.md) (still lists Phase 2 as `hi-low`, omits Phase 1 compliance rules, uses pre-reorg `agents/*.md` links) as a small follow-up. Carried here so it is not dropped; it does not block Slice 1 requirements or sign-off.
- **ADR-007 existence (dependency, §4.2).** ADR-007 is tracked as `gnovoab/ai-task-board#125` (`WI-FB-001`, owner `architect`, Status Todo, blocked by `#123` human sign-off), but no design is authored yet. Authoring ADR-007 is the immediate next step after code-owner sign-off (§11); this document invents none of its design beyond the concept brief's stated surface.

---

## 11. Explicit Interpretations, Delegations, and Handoff

### Explicit interpretations (zero silent assumptions)

- **A1 — Precedence lattice in Slice 1 (REQ-FB-025).** The §4 lattice is normative as an ordering. Slice 1 implements/tests the rungs whose states exist in Slice 1; backoffice-disable and `MATCH_NOTIFICATIONS (HT/FT)` rungs activate in Slice 2 (REQ-FB-102/103) without inverting the lattice. The pre-HTTP "competition control ACTIVE" check (concept §3B.2) is therefore trivially satisfied in Slice 1 and load-bearing from Slice 2.
- **A2 — Snapshot API access control (REQ-FB-011).** The concept brief specifies the two read-only GET endpoints but no auth model. This document normatively requires read-only/no-mutation only, and delegates the access-control contract to the architect/API-designer stage. No auth model is assumed here.
- **A3 — `WAGER_UNKNOWN` confirmed-absent mapping (REQ-FB-020).** The brief normatively specifies the confirmed-debited-after-closure → refund path only. The terminal state for a confirmed-absent wager is delegated to the ADR-006/ADR-007 architecture stage; the Slice 1 invariant (never accept `OPEN` on assumption) is normative here.
- **A4 — Quarantine replay in Slice 1 is an operational runbook procedure (REQ-FB-014).** Slice 1 ships per-`seriesId` quarantine, ordered buffering, the DLQ alert copy, and the `< 20h` replay SLA, executed via a documented ops runbook procedure; no backoffice control or replay HTTP endpoint ships in Slice 1. Any backoffice HTTP replay API and its authentication/RBAC/audit are designed under OD-5 for Slice 2 (REQ-FB-103).
- **A5 — Clock-skew / future-timestamp slice boundary (REQ-FB-029, REQ-FB-101).** Per concept brief §6, the NTP skew guard and future-timestamp rejection belong to Slice 2. Slice 1 enforces event-time `validUntil` freshness, monotonic `sequenceNumber` fencing, and the inclusive `<= validUntil` boundary only; skew tolerance values and rejection are Slice 2 (REQ-FB-101, OD-2).
- **No other assumptions are made.** Where the concept brief is silent, this document delegates explicitly (A2–A5) or carries an open decision (§10) instead of assuming.

### Handoff checklist (per concept §8; board creation via task-coordinator after code-owner sign-off)

| Next owner | Work item (summary) | REQs | Priority | Status | Depends on |
| --- | --- | --- | --- | --- | --- |
| `architect` | **WI-FB-001:** Author ADR-007 (`casino/adr-007-wallet-refund-contract.md`: `V4`, `VOID`/`REFUND` mutual exclusion with `PAYOUT`, `POST .../refunds`) — already tracked as `gnovoab/ai-task-board#125` (blocked by `#123` human sign-off) | REQ-FB-002 | P0 | todo — pending code-owner sign-off (tracked as `ai-task-board#125`, blocked by #123 sign-off) | This document signed off |
| `architect` | **WI-FB-002:** Author `virtual-sports/football/architecture.md` (Engine/Sportsbook boundaries, single-writer lease, PG schemas + Outbox + ArchUnit, Kafka topics + DLQ, Snapshot API, per-`seriesId` quarantine, rate-paced `settlement_outbox`) | REQ-FB-004–REQ-FB-015, REQ-FB-027, REQ-FB-028 | P0 | todo — pending code-owner sign-off | WI-FB-001 (refund surface) |
| `api-designer` | **WI-FB-003:** Extend `casino/openapi-internal-wallet.yaml` with `POST .../refunds`; author `virtual-sports/football/asyncapi.yaml` (JSON Schema `BACKWARD_TRANSITIVE`, typed enums, `sequenceNumber`, `validUntil`) and OpenAPI 3.1 for Engine Snapshot API + Sportsbook Player API (backoffice API follows Slice 2 REQ-FB-103) | REQ-FB-001, REQ-FB-002, REQ-FB-009, REQ-FB-011, REQ-FB-016–REQ-FB-020 | P0 | todo — pending code-owner sign-off | WI-FB-001, WI-FB-002 |
| `project-scaffolder` | **WI-FB-004:** Scaffold Engine + Sportsbook walking skeletons (Java 21/Spring Boot 4.2.0, PG+Flyway, Kafka Testcontainers, quality gates) | REQ-FB-005, REQ-FB-006, REQ-FB-032 | P0 | todo — pending code-owner sign-off | WI-FB-002, WI-FB-003 |
| `backend-developer` | **WI-FB-005:** Implement Slice 1 Engine feed (`FIXTURE`/pre-match `ODDS`/`RESULT`, outbox relay, snapshot API) and Sportsbook (consumer, quarantine/DLQ, two-phase placement + TOCTOU barrier, settlement dispatcher, `WAGER_UNKNOWN` sweeper consuming the read-only `GET /ledger-entries` lookup) | REQ-FB-007–REQ-FB-011, REQ-FB-012–REQ-FB-029, REQ-FB-031 | P0 | todo — pending code-owner sign-off | WI-FB-004; ADR-006 impl (`online-casino#103`, including the read-only `GET /ledger-entries` lookup) + ADR-007 impl for refund paths |
| `frontend-developer` (with `product-designer`) | **WI-FB-006:** Lobby-launched Slice 1 UI (fixtures/odds browsing, singles placement, honest failed/refund-pending/settled states) | REQ-FB-003, REQ-FB-030 | P0 | todo — pending code-owner sign-off | WI-FB-003 |
| `qa-engineer` | **WI-FB-007:** QA verification matrix over REQ-FB-001–REQ-FB-032 ACs including TOCTOU, FT fan-out pacing, poison quarantine, TTL/sequence fencing, and `WAGER_UNKNOWN` refund concurrency/fault tests | REQ-FB-001–REQ-FB-032 | P0 | todo — pending code-owner sign-off | WI-FB-005, WI-FB-006 |
| `security-reviewer` | **WI-FB-008:** Security review (ADR-007 refund abuse bounds, JWKS/service-JWT boundary, zero-PII logging, OD-1 cashout self-exclusion policy, OD-5 backoffice RBAC for Slice 2) | REQ-FB-002, REQ-FB-016, REQ-FB-026; OD-1, OD-5 | P0 (Slice 1 items) | todo — pending code-owner sign-off | WI-FB-005 |
| `task-coordinator` | Create the remaining board issues WI-FB-002–WI-FB-008 in `gnovoab/ai-task-board` after code-owner sign-off, respecting dependencies (verify no duplicates; WI-FB-001/ADR-007 already exists as `gnovoab/ai-task-board#125`); track ADR-007 as prerequisite before Slice 1 implementation and schedule the 3 ODD slices alongside `slot-engine` priorities | — | P0 | todo — pending code-owner sign-off | Code-owner sign-off of this document |

### Quality checklist (Business Analyst)

- [x] Problem statement, business goals, and measurable success criteria stated (§1, §2)
- [x] Solution overview understandable (§1)
- [x] In-scope (`REQ-FB-001`–`REQ-FB-032`), deferred/out-of-scope (`REQ-FB-101`–`REQ-FB-112`), dependencies (§4), explicit interpretations (§11), and open questions (§10) documented — nothing silently included or dropped (§7, §9)
- [x] Every requirement has testable Given-When-Then acceptance criteria (§5)
- [x] Development plan structured as prerequisite + incremental Slice 1 with deferred Slice 2/3 (§2, §7, §11)
- [x] Non-functional requirements captured (§6)
- [x] Every handoff work item has a summary, priority, owner agent, and dependencies (§11); full per-item ACs are the REQ ACs in §5 (single source of truth, no duplication)
