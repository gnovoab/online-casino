# Phase 1 Architecture & ADRs — `online-casino / casino`

**Role:** Software Architect (`agents/architect.md`)  
**Source:** [`requirements-phase-1.md`](requirements-phase-1.md)  
**Date:** 2026-12-11  
**Status:** Ready for Security Review & Implementation (Slices 1.2–1.4)

---

## 1. System Overview

Phase 1 implements **`casino`** as a **Modular Monolith** backend (Java 21, Spring Boot 4.2.0, Gradle 9.9.3) backed by **PostgreSQL**, paired with a **TypeScript + React** web SPA.

Each business capability (`player`, `wallet`, `lobby`) lives in its own feature package with strict ArchUnit-enforced boundaries, so any module can be extracted into a standalone service later without rewriting domain logic.

```mermaid
flowchart LR
    Browser["Web Browser (React + TypeScript)"]
    API["casino Backend (Spring Boot 4.2.0)"]
    DB[("PostgreSQL (Flyway Migrations)")]

    Browser -- "HTTPS / REST (JSON + JWT)" --> API
    API -- "JDBC / JPA (ACID)" --> DB
```

---

## 2. Package Blueprint (`com.gnovoab.casino`)

```text
com.gnovoab.casino
├── player
│   ├── controller        # Auth & Player REST controllers
│   ├── service           # Registration (18+, self-exclusion, GAMSTOP), login, BCrypt, JWT issuing
│   ├── compliance        # GamstopPort + simulated GamstopAdapter (timeout, retries, circuit breaker, fail-closed)
│   ├── domain            # Player, SelfExclusion, ComplianceAuditLog, DTO records
│   └── repository        # PlayerRepository, SelfExclusionRepository, ComplianceAuditRepository
├── wallet
│   ├── controller        # Wallet balance, deposit, withdraw, history controllers
│   ├── service           # Atomic ledger service, idempotency handling
│   ├── domain            # Wallet, LedgerEntry, IdempotencyRecord, DTO records
│   └── repository        # WalletRepository (with pessimistic lock), LedgerRepository
├── lobby
│   ├── controller        # Lobby game catalog endpoint (Phase 1 static/config catalog)
│   └── domain            # GameCatalogItem record
└── shared
    ├── security          # JWT filter, SecurityConfig, PasswordEncoder
    ├── error             # GlobalExceptionHandler (RFC 7807 ProblemDetail)
    └── web               # Correlation ID, rate-limit headers, OpenAPI config
```

**Dependency & Fitness Function Rules (enforced by ArchUnit in `./gradlew check`):**
- `controller` → `service` → `repository` (never `controller` → `repository`).
- `player` may invoke `wallet` via a narrow `WalletProvisioningPort` interface on registration; `wallet` must not depend on `player` controllers/services.
- `domain` records have zero dependency on `controller` or Spring MVC.
- **No remote calls inside DB transactions (Vlad Mihalcea):** Methods annotated with `@Transactional` must **not** call `GamstopPort` or any `*.compliance.*` / external HTTP adapter. Run `GamstopPort` before opening `@Transactional` for local DB writes.
- **Deterministic time (Dave Farley):** Classes in `player`, `wallet`, and `compliance` must **not** call `LocalDate.now()` or `Instant.now()` directly—always use the injected `java.time.Clock` bean.

---

## 3. Data Model & Concurrency Flow

### Core Tables (PostgreSQL + Flyway)
- **`players`**: `id (UUID PK)`, `first_name`, `last_name`, `date_of_birth (DATE)`, `address_line1`, `city`, `postcode`, `country CHAR(2)`, `email (UNIQUE)`, `username (UNIQUE)`, `password_hash`, `status VARCHAR(24)` (`ACTIVE`, `SELF_EXCLUDED`), `failed_login_attempts INT DEFAULT 0`, `locked_until TIMESTAMP NULLABLE`, `last_login_at TIMESTAMP NULLABLE`, `created_at`
- **`refresh_tokens`**: `id (UUID PK)`, `player_id (UUID FK)`, `token_hash VARCHAR(64) UNIQUE` (SHA-256), `family_id (UUID)`, `expires_at`, `revoked_at TIMESTAMP NULLABLE`, `created_at`
- **`self_exclusions`**: `id (UUID PK)`, `player_id (UUID FK)`, `email_normalized`, `identity_hash` (HMAC-SHA256 with server pepper of normalized `firstName|lastName|dob|postcode`), `duration VARCHAR(24)`, `starts_at`, `expires_at TIMESTAMP NULLABLE`, `active BOOLEAN`, `created_at`
- **`compliance_audit_logs`**: `id (UUID PK)`, `correlation_id`, `check_type` (`INTERNAL_SELF_EXCLUSION`, `GAMSTOP`), `outcome` (`NOT_EXCLUDED`, `EXCLUDED`, `PREVIOUSLY_EXCLUDED`, `UNAVAILABLE`), `player_id (UUID NULLABLE)`, `created_at`
- **`wallets`**: `id (UUID PK)`, `player_id (UUID UNIQUE FK)`, `balance NUMERIC(19,2) CHECK (balance >= 0)`, `currency VARCHAR(16) DEFAULT 'PLAY'`, `version BIGINT`, `updated_at`
- **`ledger_entries`**: `id (UUID PK)`, `wallet_id (UUID FK)`, `type VARCHAR(24)` (`DEPOSIT`, `WITHDRAWAL`), `amount NUMERIC(19,2)`, `balance_after NUMERIC(19,2)`, `idempotency_key VARCHAR(128)`, `created_at`
- **`idempotency_records`**: `wallet_id (UUID)`, `idempotency_key VARCHAR(128)`, `request_hash`, `response_status`, `response_body (JSONB)`, `created_at`, `expires_at TIMESTAMP NOT NULL` (`created_at + 24h`, indexed for scheduled cleanup), `PRIMARY KEY (wallet_id, idempotency_key)`

**Persistence & Indexing Hygiene:**
- Always set `spring.jpa.hibernate.ddl-auto=validate` (never `update`/`create`); all schema changes via versioned Flyway migrations.
- Required indexes: `ledger_entries(wallet_id, created_at DESC)`, `self_exclusions(email_normalized)`, `self_exclusions(identity_hash)`, `refresh_tokens(player_id)`, and `idempotency_records(expires_at)`.

### Atomic Idempotent Withdrawal & Lock Ordering Sequence

To prevent deadlocks and close the self-exclusion vs. wallet mutation race (`AC-SE-8`, `AC-WAL-9`), all services acquire row locks in a **strict global order**: **`players` FIRST → `wallets` SECOND**.

```mermaid
sequenceDiagram
    participant C as Client
    participant WC as WalletController
    participant WS as WalletService
    participant DB as PostgreSQL

    C->>WC: POST /v1/wallets/me/withdrawals (Idempotency-Key: K2)
    WC->>WS: withdraw(playerId, amount, K2)
    WS->>DB: BEGIN TX
    WS->>DB: SELECT * FROM players WHERE id = ? FOR UPDATE
    alt player.status != ACTIVE
        WS->>DB: ROLLBACK
        WS-->>C: 403 Forbidden (SELF_EXCLUDED)
    else player.status == ACTIVE
        WS->>DB: SELECT * FROM wallets WHERE player_id = ? FOR UPDATE
        WS->>DB: SELECT * FROM idempotency_records WHERE wallet_id = ? AND key = K2 AND expires_at > now
        alt Already processed with matching request_hash
            DB-->>WS: Stored response
            WS->>DB: COMMIT
            WS-->>C: 200 OK (original response, same transactionId)
        else Already processed with DIFFERENT request_hash
            WS->>DB: ROLLBACK
            WS-->>C: 409 Conflict (IDEMPOTENCY_KEY_CONFLICT)
        else New request (or key expired > 24h)
            alt balance < amount
                WS->>DB: ROLLBACK
                WS-->>C: 422 Unprocessable Entity (INSUFFICIENT_FUNDS)
            else balance >= amount
                WS->>DB: UPDATE wallets SET balance = balance - amount
                WS->>DB: INSERT INTO ledger_entries (...)
                WS->>DB: UPSERT idempotency_records (..., expires_at = now + 24h)
                WS->>DB: COMMIT
                WS-->>C: 200 OK (updated balance + transactionId)
            end
        end
    end
```

---

## 4. Architecture Decision Records (ADRs)

### ADR-001: Modular Monolith for `casino` Core Platform
- **Context:** Phase 1 needs Player, Wallet, and Lobby. Microservices add deployment and distributed-transaction overhead before any game exists.
- **Decision:** Build `casino` as a single Spring Boot Modular Monolith with strict feature packages (`player`, `wallet`, `lobby`) enforced by ArchUnit.
- **Alternatives Considered:** Separate `player-service` and `wallet-service` microservices (rejected: premature distributed complexity for Phase 1).
- **Consequences:** Single ACID transaction for registration + wallet creation; trivial local run via Docker Compose + `./gradlew bootRun`; clean extraction path later.

### ADR-002: Ordered Pessimistic Row Locking + 24h Idempotency Table for Wallet Mutations
- **Context:** Concurrent withdrawals, concurrent identical idempotency keys (`AC-WAL-9`), and self-exclusion racing an in-flight wallet mutation (`AC-SE-8`) must never produce negative balances, double debits/credits, or post-exclusion mutations.
- **Decision:** Acquire `SELECT ... FOR UPDATE` in strict global order (**`players` first, then `wallets`**) inside a single ACID transaction. Self-exclusion locks the same `players` row when setting `status = SELF_EXCLUDED`. After verifying `ACTIVE` status, check non-expired `idempotency_records` (`expires_at > now`, 24-hour retention with scheduled batch cleanup), validate `balance >= amount`, update balance, append `ledger_entries`, and upsert `idempotency_records` atomically. Enforce `CHECK (balance >= 0)` at the database level as a final safety net.
- **Alternatives Considered:** Optimistic locking only (rejected: requires retry loops on contention for high-frequency game wagers in Phase 2+); locking `wallets` without `players` (rejected: leaves the `AC-SE-8` self-exclusion race open).
- **Consequences:** Deadlock-free, strictly linearizable per-player and per-wallet updates with zero negative balances and deterministic replay for concurrent identical keys.

### ADR-003: Stateless RS256 Signed JWT Authentication
- **Context:** Future sub-projects (`casino-games/*`, `virtual-sports/*`) will run as separate services and need to verify the logged-in player without coupling to `casino`'s session store or holding a shared signing secret.
- **Decision:** Issue short-lived **RS256** (asymmetric keypair) JWTs (`Authorization: Bearer <token>`) with `iss`, `aud`, `exp` (15–60 min TTL), `sub` (`playerId`), and `username`. `casino` signs with a private key loaded from environment/keystore (never committed); future services verify using only the public key / JWKS. Passwords hashed with BCrypt.
- **Alternatives Considered:** HS256 shared secret (rejected: expands blast radius if a game service is compromised); server-side Redis sessions (rejected: adds Redis dependency and couples services).
- **Consequences:** Clean stateless auth across all future services with minimal trust blast radius.

### ADR-004: Forward-Compatible Wallet ↔ Game Contract (Phase 2+ Readiness)
- **Context:** Phase 2 (`hi-low`) and Phases 3–5 (`slot-engine`, table games, virtual sports) will debit wagers and credit payouts against `casino`'s Wallet.
- **Decision:** Keep Wallet ledger types extensible (`DEPOSIT`, `WITHDRAWAL`, and future `WAGER`, `PAYOUT`) and plan synchronous REST calls with `Idempotency-Key`, timeouts, retries, and circuit breakers (`skills/backend/resilience-patterns.md`).
- **Consequences:** Zero schema rewrite when Phase 2 connects the first game.

### ADR-005: Frontend Auth and Session Storage
- **Date:** 2026-12-13
- **Status:** Accepted (code owner decision, 2026-12-13); revised 2026-12-13 to address Code Reviewer and Security Reviewer findings
- **Context:** ADR-003 establishes short-lived RS256 JWT access tokens (`Authorization: Bearer <token>`) and rotating opaque refresh tokens (`refresh_tokens` table with SHA-256 `token_hash`). Under `AC-LOG-7` (`specs/player-login.md`), refresh rotation revokes the old token immediately and presenting any revoked refresh token revokes **all** active refresh tokens for the player (zero grace window). The React + TypeScript SPA needs a browser storage, refresh, and multi-tab synchronization strategy that protects player sessions and wallet operations against XSS token exfiltration and CSRF without breaking local dev, triggering false-positive `AC-LOG-7` revocations, or blocking future multi-service deployments.
- **Decision Drivers:**
  - Strongest backend-enforced security against XSS token theft (refresh token must not be readable by JavaScript).
  - Defense-in-depth CSRF protection on cookie-authenticated endpoints without allowing cross-site cookie clearing.
  - Clean session continuity across page reloads and multiple browser tabs without tripping `AC-LOG-7` reuse detection.
  - Alignment with `casino/openapi-phase-1.yaml` (`/v1/auth/login`, `/v1/auth/refresh`, `/v1/auth/logout`, `/v1/players/me/self-exclusions`).
- **Options Considered:**
  - **Option A — `HttpOnly; Secure; SameSite=Strict` Refresh Cookie + In-Memory Access Token (Selected):** Backend sets the refresh token in a host-only `__Secure-casino_rt` cookie (`HttpOnly; Secure; SameSite=Strict; Path=/v1/auth; Max-Age=604800`) on `POST /v1/auth/login`, rotates it on `POST /v1/auth/refresh`, and omits `refreshToken` from JSON bodies. `POST /v1/auth/logout` revokes only the presented refresh token and emits `ClearCookie`; reuse detection under `AC-LOG-7` revokes **all** active refresh tokens for the player. The SPA keeps the short-lived RS256 access token strictly in JavaScript memory (never `localStorage` or `sessionStorage`), sends it via `Authorization: Bearer <token>`, serializes refreshes within and across tabs, and propagates auth state via `BroadcastChannel`.
  - **Option B — Both Tokens in JS Memory / Web Storage + JSON Body Refresh (Rejected):** Simpler CORS/cookie setup, but any XSS vulnerability can exfiltrate the 7-day refresh token from JavaScript memory or Web Storage (and memory-only breaks hard reloads). Rejected by the code owner in favor of Option A's stronger backend security.
- **Decision:** Adopt **Option A** (selected by the code owner for strongest backend security).
- **Cookie & Session Mechanics:**
  - **Cookie attributes:** Name is `__Secure-casino_rt` everywhere, host-only (**no `Domain` attribute**), with `HttpOnly; Secure; SameSite=Strict; Path=/v1/auth; Max-Age=604800` (matching `refresh-token-ttl-days: 7`). `Secure` is **always** set and is **not** toggled by configuration in any profile. For local development, use `http://localhost` in Chromium and Firefox (both treat `localhost` as a potentially trustworthy origin for `Secure` cookies), or the Vite HTTPS dev server for Safari.
  - **`Path=/v1/auth` trade-off:** Scoping the cookie to `/v1/auth` (rather than `/v1/auth/refresh`) ensures `POST /v1/auth/logout` receives `__Secure-casino_rt` and can revoke that specific token; the trade-off is that `POST /v1/auth/login` and `POST /v1/auth/register` also receive an existing cookie if present, and must ignore it.
  - **Same-site & proxy constraint:** `SameSite=Strict` requires the frontend and API to be served on the **same site** (same eTLD+1, or same origin behind a reverse proxy). Any dev (Vite) or prod reverse proxy must preserve the `/v1/auth` path prefix so the browser attaches `__Secure-casino_rt`.
  - **Access token:** Returned in the JSON response body of `/v1/auth/login` and `/v1/auth/refresh`, held only in SPA memory, and attached as `Authorization: Bearer <token>` on API calls.
  - **Duplicate cookies & caching:** Reject requests carrying duplicate `__Secure-casino_rt` cookies as invalid (`401`) without rotating. Emit `Cache-Control: no-store` on all `/v1/auth/*` responses. Redact `Cookie`, `Set-Cookie`, and `Authorization` headers from structured logs, RFC 7807 error bodies, and OpenTelemetry spans.
  - **Single-flight & cross-tab refresh locking:** Within a tab, the SPA HTTP client coalesces concurrent `401` responses into a single in-flight `POST /v1/auth/refresh` promise (`credentials: 'include'`). Across tabs, the frontend serializes refresh with `navigator.locks.request('casino-auth-refresh', ...)` paired with a `BroadcastChannel` session update, so only one tab calls `POST /v1/auth/refresh` at a time and waiting tabs adopt the newly hydrated session instead of replaying the rotated cookie. On page reload, the SPA performs one silent `POST /v1/auth/refresh` under the same lock. Backend `AC-LOG-7` reuse detection stays **zero-grace-window** and unchanged.
  - **Logout & self-exclusion:** `POST /v1/auth/logout` is authenticated by the `__Secure-casino_rt` cookie plus the exact `Origin` and `X-Casino-Client` CSRF checks; `Authorization: Bearer` is **not** required so an expired access token cannot strand the cookie. Logout is idempotent: after CSRF checks pass, it revokes the presented token only (if valid and active) and returns `204 No Content` with `ClearCookie` even if the cookie is missing or already revoked. *(Spec follow-up: this changes the Bearer requirement in the logout flow; `business-analyst` must confirm `AC-LOG-8` wording in `specs/player-login.md`.)* `POST /v1/players/me/self-exclusions` `201 Created` also emits `ClearCookie` alongside revoking all active refresh tokens. Use same-origin `BroadcastChannel` to propagate `LOGOUT` and `SELF_EXCLUDED` events (without tokens) so all open tabs immediately clear in-memory access tokens and redirect.
- **CSRF, Check Order, `ClearCookie`, CORS & Edge Controls:**
  - **CSRF guard:** On cookie-authenticated endpoints (`POST /v1/auth/refresh`, `POST /v1/auth/logout`), `SameSite=Strict` is paired with an **exact `Origin` allowlist match** plus the custom header **`X-Casino-Client: web`**. Do **not** use a `Referer` fallback. Reject missing, blank, `null`, or wildcard `Origin` values and missing/invalid `X-Casino-Client` headers with `403 Forbidden`.
  - **Explicit request check order (`POST /v1/auth/refresh` and `POST /v1/auth/logout`):** (1) per-IP rate limit (`429`), (2) exact `Origin` allowlist (`403`), (3) `X-Casino-Client: web` (`403`), (4) cookie validation — rejecting duplicate `__Secure-casino_rt` cookies with `401` without rotating or revoking on both refresh and logout — followed by token rotation on refresh or idempotent revocation returning `204 No Content` with `ClearCookie` on logout (only after steps 1–3 pass).
  - **`ClearCookie` rules:** `ClearCookie` repeats the exact same cookie attributes (`__Secure-casino_rt=; Max-Age=0; Path=/v1/auth; HttpOnly; Secure; SameSite=Strict`, host-only with no `Domain`). It is emitted **only** on `POST /v1/auth/logout` `204` (after CSRF checks pass), `POST /v1/players/me/self-exclusions` `201`, `SELF_EXCLUDED` `403`, and authenticated `401` responses after the `Origin` and `X-Casino-Client` checks pass. It is **never** emitted on `Origin` or `X-Casino-Client` rejections.
  - **CORS:** Restrict `Access-Control-Allow-Origin` to the exact configured React frontend origin (never `*`) with `Access-Control-Allow-Credentials: true`, and set `Access-Control-Allow-Headers` to only the required headers (`Authorization`, `Content-Type`, `Idempotency-Key`, `X-Correlation-Id`, `X-Casino-Client`).
  - **Slice 1.4 edge controls (mandatory):** Enforce a strict `Content-Security-Policy` (no `unsafe-inline` and no `unsafe-eval`), `Strict-Transport-Security` (HSTS), and `Cross-Origin-Opener-Policy: same-origin` (COOP) at the frontend/API edge.
- **Consequences:**
  - **Positive:** Refresh tokens are inaccessible to JavaScript (mitigating XSS exfiltration); access tokens leave no persistent Web Storage footprint; `SameSite=Strict` + exact `Origin` + `X-Casino-Client: web` mitigates CSRF without cross-site cookie-clearing; `AC-LOG-7` remains zero-grace-window and unweakened.
  - **Negative / Follow-up:** Requires aligning `casino/openapi-phase-1.yaml` (cookie auth, `Set-Cookie` / `ClearCookie`, `X-Casino-Client`, and logout security), Spring Security CORS/CSRF/cookie/redaction configuration, local Vite proxy path preservation, and `business-analyst` confirmation of `AC-LOG-8` in `specs/player-login.md`.

---

## 5. Failure Modes & Operational Notes

- **DB unavailable:** Spring Boot Actuator `/actuator/health` reports `DOWN`; API returns `503 Service Unavailable` (`ProblemDetail`).
- **Duplicate/replayed requests:** Handled deterministically via `idempotency_records` keyed by `(wallet_id, idempotency_key)`.
- **Local development:** `docker-compose.yml` provides PostgreSQL; integration tests use **Testcontainers (PostgreSQL)** so tests verify real `FOR UPDATE` locking and `CHECK` constraints.

---

## 6. Security Controls & Hardening (Post-Security-Review & QA Alignment)
- **Idempotency integrity (`AC-WAL-9`):** Hash `(operationType, amount)` into `request_hash`; return `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`) if an existing non-expired `Idempotency-Key` is reused with a different payload. Keys expire after **24 hours** and are purged by a scheduled cleanup job.
- **Rate limiting (`AC-NFR-1`):** `/v1/auth/login`: 5 req/min per IP and per account; `/v1/auth/register`: 5 req/min per IP; `/v1/auth/refresh`: 20 req/min per IP; `POST /v1/auth/logout`: 20 req/min per IP (`429` is step (1) of the logout check order in `ADR-005`); `/v1/players/me/self-exclusions`: 5 req/min per player; wallet mutations (`/v1/wallets/me/deposits`, `/v1/wallets/me/withdrawals`): 30 req/min per player. Emit `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset` on all responses and return `429 Too Many Requests` with `Retry-After` when exceeded.
- **Login timing parity (`AC-LOG-9`):** Execute BCrypt comparison against a pre-computed dummy hash when `identifier` is not found so unknown accounts match wrong-password timing.
- **Irreversible self-exclusion (`AC-SE-7`):** Expose only `POST /v1/players/me/self-exclusions`; do not register any `PATCH`, `PUT`, or `DELETE` routes for self-exclusions.
- **Deterministic time:** Inject a single `java.time.Clock` bean (`Clock.systemUTC()`) across all services for deterministic age, lockout, exclusion expiry, and 24-hour idempotency checks.
- **Precision validation:** Enforce `@Digits(integer = 17, fraction = 2)` on all monetary amounts (`BigDecimal`), rejecting >2 decimals with `400 Bad Request`.
- **Production hygiene:** Restrict Swagger UI & `/v3/api-docs` strictly to the `dev` profile; restrict CORS to the exact React frontend origin; keep `/actuator/health` minimal outside `dev`; emit `Cache-Control: no-store` on all `/v1/auth/*` responses; never log passwords, tokens, PII, or `Cookie`, `Set-Cookie`, and `Authorization` headers (redacted from logs, error bodies, and OpenTelemetry spans).
- **Public vs. Protected routes:** `/v1/lobby/games`, `/v1/auth/register`, `/v1/auth/login`, and minimal `/actuator/health` are public; `/v1/auth/refresh` and `/v1/auth/logout` are cookie-authenticated (`__Secure-casino_rt`) with exact `Origin` allowlist and `X-Casino-Client: web` CSRF checks (no Bearer JWT required, per `ADR-005`); all other endpoints are deny-by-default and require a valid RS256 JWT belonging to an `ACTIVE` player (rejecting `SELF_EXCLUDED` players with `403`).

---

## 7. Observability & SLOs
- **Distributed Tracing (OpenTelemetry):** Propagate W3C Trace Context via `micrometer-tracing-bridge-otel`; record operation-level spans and span exceptions on GAMSTOP calls and wallet mutations.
- **Structured JSON Logging:** Correlate every log line with `traceId` and `spanId`; log expected `4xx` client validation/business rejections at `INFO`/`WARN` (never `ERROR`); strictly redact PII, passwords, and tokens.
- **Metrics & SLOs:** Export Micrometer RED metrics (Rate, Errors, Duration), HikariCP pool gauges, and Resilience4j circuit-breaker/retry metrics via `/actuator/prometheus` (dev/internal). Define symptom-based SLOs (e.g., `p99` wallet mutation latency < 250ms, `5xx` error rate < 0.1%).
