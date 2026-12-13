# Test Plan & Test Matrix (Phase 1) — `online-casino / casino`

**Role:** Backend QA Engineer (`agents/qa-engineer.md`)  
**Date:** 2026-12-11  
**Inputs:** `specs/player-registration.md`, `specs/player-login.md`, `specs/site-and-lobby.md`, `specs/self-exclusion.md`, `specs/wallet.md`, `architecture-phase-1.md`, `openapi-phase-1.yaml`  
**Status:** Draft for Review (includes 6 proposed AC gaps, §5)

---

## 1. Test Strategy (Testing Pyramid)

| Level | Scope | Tooling | Target share |
| --- | --- | --- | --- |
| **Unit** | Domain rules: age calculation, duration → `expiresAt`, lockout counter, refresh rotation logic, amount precision, filter validation | JUnit 5, AssertJ, Mockito, injected `Clock` | ~60% |
| **Slice / Web** | Controller validation, RFC 7807 error mapping, security filter (401/403), OpenAPI response shapes | `@WebMvcTest`, Spring Security Test | ~15% |
| **Integration** | Real PostgreSQL: Flyway migrations, `FOR UPDATE` locking, `CHECK (balance >= 0)`, unique constraints, idempotency records, refresh token persistence | `@SpringBootTest` + Testcontainers (PostgreSQL) | ~15% |
| **Resilience / External** | GAMSTOP adapter: timeouts, 3 retries with backoff, circuit breaker (closed → open → half-open), fail-closed mapping | WireMock (fault injection), Resilience4j test hooks | ~5% |
| **Contract** | Running app matches `openapi-phase-1.yaml` (status codes, schemas, `ProblemDetail` shape) | springdoc + OpenAPI response validator in test | ~5% |
| **End-to-End (UI)** | Guest browse, login gating, wallet actions, self-excluded UX (Phase 1.4) | Vitest (unit), Playwright (E2E) | Phase 1.4 only |
| **Architecture** | Package dependency rules (`controller → service → repository`, `wallet` never depends on `player` controllers) | ArchUnit | Gate on every build |
| **Mutation** | Business packages (`player`, `wallet`, `compliance`) | Pitest, threshold 80% (root `AGENTS.md`) | Gate on `./gradlew pitest` |

**Determinism rules (apply to every test):**
- Time is **always** injected via a `Clock` bean. No `LocalDate.now()` / `Instant.now()` in test-visible code. Required for the 18th-birthday boundary (AC-REG-2/3) and expiry tests (AC-SE-5).
- No `Thread.sleep`. Concurrency tests use `CountDownLatch` / `CyclicBarrier` + Awaitility.
- **Playwright E2E anti-flake:** Use role/accessibility locators (`getByRole`, `getByLabel`) and deterministic network/state assertions only; ban CSS/XPath selectors and `waitForTimeout`.
- **ArchUnit fitness functions:** Enforce layer rules, forbid `@Transactional` methods from calling `GamstopPort` / `*.compliance.*`, and forbid direct `LocalDate.now()` / `Instant.now()` calls in `player`, `wallet`, and `compliance`.
- Each test class and `@Test` method carries a plain-language `@DisplayName`.
- Testcontainers PostgreSQL is shared per test class via `@ServiceConnection`; each test truncates its own tables or uses unique emails.

---

## 2. Test Matrix — Acceptance Criteria → Tests

### 2.1 Player Registration (`AC-REG-*`)

| AC | Level(s) | Test Scenario (DisplayName intent) | Expected |
| --- | --- | --- | --- |
| AC-REG-1 | Integration, Contract | Registers an 18+ non-excluded player and provisions a 0.00 wallet | `201`, status `ACTIVE`, wallet row exists, no password in response |
| AC-REG-2 | Unit (Clock), Integration | Accepts an applicant whose 18th birthday is exactly today | `201` |
| AC-REG-3 | Unit (Clock), Integration | Rejects applicant aged 17y 364d; GAMSTOP mock receives **zero** calls | `422 UNDERAGE_APPLICANT`, no player row, WireMock verify `0` requests |
| AC-REG-4 | Integration | Rejects duplicate email; also rejects duplicate username | `409 PLAYER_ALREADY_EXISTS`, row count unchanged |
| AC-REG-4b | Integration (concurrency) | Two parallel registrations with same email → exactly one succeeds | One `201`, one `409` (unique constraint mapped correctly) |
| AC-REG-5 | Integration | Blocks internally self-excluded applicant by email and by identity hash | `403 SELF_EXCLUDED`, audit row written |
| AC-REG-6 | Integration, WireMock | GAMSTOP `EXCLUDED` blocks registration | `403 GAMSTOP_EXCLUDED`, no player/wallet |
| AC-REG-7 | Integration, WireMock | GAMSTOP `PREVIOUSLY_EXCLUDED` allows registration and audits it | `201`, audit outcome `PREVIOUSLY_EXCLUDED` |
| AC-REG-8 | Resilience, WireMock | GAMSTOP timeout / 500 → 3 retries then fail-closed; circuit opens after threshold | `503 COMPLIANCE_CHECK_UNAVAILABLE`, no player/wallet, WireMock request count matches retry policy |
| AC-REG-9 | Slice | Missing fields, malformed email, blank postcode, short password | `400 VALIDATION_ERROR` with `fieldErrors` for each invalid field |
| *Security* | Slice | Response never echoes `dateOfBirth`, `addressLine1`, or `password` | Assert JSON has no such keys |
| *Security* | Unit / Log capture | Logs contain no email, DOB, postcode, password, or token | Captured log output asserted free of PII |

### 2.2 Player Login & Session (`AC-LOG-*`)

| AC | Level(s) | Test Scenario | Expected |
| --- | --- | --- | --- |
| AC-LOG-1 | Integration | Logs in by email and by username; resets failed-attempt counter | `200` with `accessToken`, `expiresInSeconds = 900` (no `refreshToken` in JSON body), and `Set-Cookie: __Secure-casino_rt` (`HttpOnly`, `Secure`, `SameSite=Strict`, `Path=/v1/auth`) |
| AC-LOG-2 | Slice, Integration | Unknown identifier and wrong password return identical bodies | Same `401 INVALID_CREDENTIALS` body for both |
| AC-LOG-3 | Unit (Clock), Integration | 4 failures then 5th failure locks; correct password during lock returns `423` | `423 ACCOUNT_LOCKED`, `Retry-After` present; after 15 min (Clock advanced) login succeeds |
| AC-LOG-4 | Integration | Self-excluded player with valid password | `403 SELF_EXCLUDED`, no tokens |
| AC-LOG-5 | Integration, WireMock | Previously active player now GAMSTOP `EXCLUDED` at login | Status → `SELF_EXCLUDED`, all refresh tokens revoked, `403 GAMSTOP_EXCLUDED` |
| AC-LOG-6 | Resilience, WireMock | GAMSTOP timeout at login | `503`, no tokens issued |
| AC-LOG-7 | Integration | Refresh rotates `R1 → R2`; replaying `R1` revokes all player tokens | `200` on first use; `401` on replay; `R2` also invalid afterwards |
| AC-LOG-8 | Integration | Logout revokes refresh token; idempotent second call | `204` both times; refresh with revoked token → `401` |
| *Security* | Unit | Refresh token stored only as SHA-256 hash | DB column ≠ raw token; hash matches |
| *Security* | Slice / Timing | Unknown-user path performs BCrypt comparison (timing parity) | Assert BCrypt encoder invoked on unknown-user path (spy) |

### 2.3 Site, Lobby & Access (`AC-SITE-*`)

| AC | Level(s) | Test Scenario | Expected |
| --- | --- | --- | --- |
| AC-SITE-1 | Slice, Contract | `GET /v1/lobby/games` without token | `200`, all items `COMING_SOON` in Phase 1 |
| AC-SITE-1b | Slice | `GET /v1/lobby/games?category=VIRTUAL_SPORT` filters | Only virtual sports returned |
| AC-SITE-2 | Slice | Protected endpoints without token (`/v1/wallets/me`, `/v1/players/me`) | `401` each |
| AC-SITE-3 | E2E (Playwright) | Logged-in player sees balance, Wallet link, Log Out | UI assertions |
| AC-SITE-4 | Slice, Integration | `SELF_EXCLUDED` player calls protected endpoints with a still-valid JWT | `403 SELF_EXCLUDED` on every protected route (parameterized over all routes) |
| AC-SITE-5 | Integration, E2E | Self-exclusion mid-session; old JWT rejected immediately | Subsequent call `403`; UI clears tokens and shows RG notice |
| *Security* | ArchUnit / Slice | Deny-by-default: every route not on the public allowlist requires authentication | Parameterized test enumerates all mapped routes and asserts auth required |

### 2.4 Self-Exclusion (`AC-SE-*`)

| AC | Level(s) | Test Scenario | Expected |
| --- | --- | --- | --- |
| AC-SE-1 | Integration | `SIX_MONTHS` self-exclusion with correct password | `201`, `expiresAt = startsAt + 6 months`, status `SELF_EXCLUDED`, refresh tokens revoked, audit row |
| AC-SE-2 | Integration | `PERMANENT` self-exclusion | `201`, `expiresAt = null` |
| AC-SE-3 | Integration | Wrong password | `401`, no exclusion row, player still `ACTIVE` |
| AC-SE-4 | Integration | New registration with different email but same identity | `403 SELF_EXCLUDED` (HMAC `identity_hash` match) |
| AC-SE-5 | Unit (Clock), Integration, WireMock | Expired `SIX_MONTHS` exclusion + GAMSTOP `NOT_EXCLUDED` → login | Expired record `active = false`, status `ACTIVE`, `200` |
| AC-SE-6 | Unit (Clock), Integration | `PERMANENT` exclusion, login years later | `403 SELF_EXCLUDED` |
| *Security* | Unit | `identity_hash` uses HMAC with pepper; different pepper → different hash | Hash assertions |
| *Security* | Slice | Rate limit on repeated wrong-password self-exclusion attempts | `429` after threshold |

### 2.5 Wallet (`AC-WAL-*`)

| AC | Level(s) | Test Scenario | Expected |
| --- | --- | --- | --- |
| AC-WAL-1 | Integration | Deposit `250.00` on balance `100.00` | `200`, `balanceAfter = 350.00`, one `DEPOSIT` ledger row |
| AC-WAL-2 | Integration | Same key replay returns original response; same key with different amount | Replay `200` with no extra credit; different amount `409 IDEMPOTENCY_KEY_CONFLICT` |
| AC-WAL-3 | Integration | Withdraw `60.00` then `50.00` on `40.00` remaining | `200` then `422 INSUFFICIENT_FUNDS`, balance `40.00` |
| AC-WAL-4 | Integration (concurrency) | Two concurrent `80.00` withdrawals on `100.00` | Exactly one `200`, one `422`, final balance `20.00` (run 50 iterations) |
| AC-WAL-5 | Unit, Slice | `10.999`, `0.00`, `-5.00`, `10000.01` | `400 VALIDATION_ERROR` each |
| AC-WAL-6 | Integration | Filtered, paginated history (`type`, `from`, `to`, `page`, `pageSize`) | Correct subset, newest-first, correct `totalItems`/`totalPages` |
| AC-WAL-7 | Slice, Unit | `from > to` | `400 INVALID_DATE_RANGE` |
| AC-WAL-8 | Slice | `SELF_EXCLUDED` player calls each `/v1/wallets/me/**` route | `403` on each |
| *Security* | Integration | Player B's JWT cannot read or mutate Player A's wallet (BOLA) | Only own wallet affected; no path parameter exists to target another wallet |
| *Security* | Integration | Database `CHECK (balance >= 0)` rejects direct negative update | SQL exception on raw update attempt |

### 2.6 Cross-Cutting & NFR

| Area | Level | Scenario |
| --- | --- | --- |
| Rate limiting | Slice | Login, register, and wallet mutation return `429` with `Retry-After` after the configured thresholds; `RateLimit-*` headers present |
| Error format | Slice | Every error response is `application/problem+json` with `errorCode` |
| Observability | Slice | `/actuator/health` public and minimal; `/v3/api-docs` and Swagger UI return `404` outside `dev` profile |
| Architecture | ArchUnit | Layer rules, `wallet` does not depend on `player.controller`, `domain` has no Spring MVC imports |
| Correlation | Slice | `X-Correlation-Id` echoed or generated; present in audit rows |

---

## 3. Resilience Test Specification (GAMSTOP Adapter)

| Scenario | Fault Injection (WireMock) | Expected Behavior |
| --- | --- | --- |
| Transient 503 then success | First 2 calls `503`, third `200 NOT_EXCLUDED` | Succeeds after retries (3 total attempts) |
| Persistent timeout | Delay > configured timeout on every call | 3 retries with backoff, then `COMPLIANCE_CHECK_UNAVAILABLE` (fail-closed) |
| Non-retryable `400` | Single `400` response | No retry; fail-closed |
| Circuit breaker opens | N consecutive failures | Circuit open; next call short-circuits without HTTP call; fail-closed |
| Half-open recovery | Wait open duration (Clock/config override), then success | Circuit closes; normal flow resumes |

---

## 4. Coverage & Quality Gates

- **JaCoCo (proposed thresholds, to confirm):** line ≥ **85%**, branch ≥ **80%** for `player`, `wallet`, and `compliance` packages. Only exclude the application main class and `@ConfigurationProperties` classes.
- **Pitest:** mutation score ≥ **80%** on the same packages (root `AGENTS.md`).
- **Flakiness:** Any concurrency test must pass 50 consecutive runs in CI before it's marked stable.
- **Disabled tests:** Zero `@Disabled` without a tracked issue.

---

## 5. QA Gap Review — Resolved

| # | Gap | Resolution |
| --- | --- | --- |
| G-1 | Concurrent identical idempotency keys could double-apply | **Added** `AC-WAL-9` in `specs/wallet.md` |
| G-2 | No proof that self-exclusion is irreversible | **Added** `AC-SE-7` in `specs/self-exclusion.md` |
| G-3 | Self-exclusion vs. in-flight wallet mutation race | **Added** `AC-SE-8` with lock-ordering rule in `specs/self-exclusion.md` |
| G-4 | Login timing parity had no AC | **Added** `AC-LOG-9` in `specs/player-login.md` |
| G-5 | Rate limiting had no AC | **Added** `AC-NFR-1` in `specs/cross-cutting-nfr.md` |
| G-6 | Idempotency retention undefined | **Decided:** 24 hours, documented in `specs/wallet.md` §5 |

**Confirmed decisions:** JaCoCo line ≥ 85%, branch ≥ 80% for `player`, `wallet`, `compliance`.

**Additional tests to add for the new ACs:** `AC-WAL-9` (two parallel threads, same key, assert one ledger row), `AC-SE-7` (`PATCH`/`PUT`/`DELETE` return `404`/`405`), `AC-SE-8` (deterministic interleaving with `CountDownLatch` between lock acquisition and status update), `AC-LOG-9` (BCrypt spy on both paths), `AC-NFR-1` (threshold tests per endpoint).

---

## 6. Test Data & Environment

- **Test personas for GAMSTOP stub:** `not.excluded@test.example` (`NOT_EXCLUDED`), `excluded@test.example` (`EXCLUDED`), `previously@test.example` (`PREVIOUSLY_EXCLUDED`), `timeout@test.example` (fault injection). Only active under the `test` profile.
- **Clock:** Fixed `Clock` in unit tests; `MutableClock` in integration tests for expiry and lockout windows.
- **Database:** Testcontainers PostgreSQL 16 (aligned with the architecture doc).

---

## 7. Release Readiness Criteria (Phase 1)

- All `AC-*` (including approved G-1 to G-5) have at least one automated test passing.
- JaCoCo and Pitest gates pass in `./gradlew check` and `./gradlew pitest`.
- Contract test confirms `openapi-phase-1.yaml` matches running endpoints.
- Security Reviewer re-confirms no Critical or High findings.
