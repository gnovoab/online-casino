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

---

## 5. Failure Modes & Operational Notes

- **DB unavailable:** Spring Boot Actuator `/actuator/health` reports `DOWN`; API returns `503 Service Unavailable` (`ProblemDetail`).
- **Duplicate/replayed requests:** Handled deterministically via `idempotency_records` keyed by `(wallet_id, idempotency_key)`.
- **Local development:** `docker-compose.yml` provides PostgreSQL; integration tests use **Testcontainers (PostgreSQL)** so tests verify real `FOR UPDATE` locking and `CHECK` constraints.

---

## 6. Security Controls & Hardening (Post-Security-Review & QA Alignment)
- **Idempotency integrity (`AC-WAL-9`):** Hash `(operationType, amount)` into `request_hash`; return `409 Conflict` (`IDEMPOTENCY_KEY_CONFLICT`) if an existing non-expired `Idempotency-Key` is reused with a different payload. Keys expire after **24 hours** and are purged by a scheduled cleanup job.
- **Rate limiting (`AC-NFR-1`):** `/v1/auth/login`: 5 req/min per IP and per account; `/v1/auth/register`: 5 req/min per IP; `/v1/players/me/self-exclusions`: 5 req/min per player; wallet mutations (`/v1/wallets/me/deposits`, `/v1/wallets/me/withdrawals`): 30 req/min per player. Emit `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset` on all responses and return `429 Too Many Requests` with `Retry-After` when exceeded.
- **Login timing parity (`AC-LOG-9`):** Execute BCrypt comparison against a pre-computed dummy hash when `identifier` is not found so unknown accounts match wrong-password timing.
- **Irreversible self-exclusion (`AC-SE-7`):** Expose only `POST /v1/players/me/self-exclusions`; do not register any `PATCH`, `PUT`, or `DELETE` routes for self-exclusions.
- **Deterministic time:** Inject a single `java.time.Clock` bean (`Clock.systemUTC()`) across all services for deterministic age, lockout, exclusion expiry, and 24-hour idempotency checks.
- **Precision validation:** Enforce `@Digits(integer = 17, fraction = 2)` on all monetary amounts (`BigDecimal`), rejecting >2 decimals with `400 Bad Request`.
- **Production hygiene:** Restrict Swagger UI & `/v3/api-docs` strictly to the `dev` profile; restrict CORS to the exact React frontend origin; keep `/actuator/health` minimal outside `dev`; never log passwords, tokens, or PII.
- **Public vs. Protected routes:** Only `/v1/lobby/games`, `/v1/auth/register`, `/v1/auth/login`, `/v1/auth/refresh`, and minimal `/actuator/health` are public; all other endpoints are deny-by-default and require a valid RS256 JWT belonging to an `ACTIVE` player (rejecting `SELF_EXCLUDED` players with `403`).

---

## 7. Observability & SLOs
- **Distributed Tracing (OpenTelemetry):** Propagate W3C Trace Context via `micrometer-tracing-bridge-otel`; record operation-level spans and span exceptions on GAMSTOP calls and wallet mutations.
- **Structured JSON Logging:** Correlate every log line with `traceId` and `spanId`; log expected `4xx` client validation/business rejections at `INFO`/`WARN` (never `ERROR`); strictly redact PII, passwords, and tokens.
- **Metrics & SLOs:** Export Micrometer RED metrics (Rate, Errors, Duration), HikariCP pool gauges, and Resilience4j circuit-breaker/retry metrics via `/actuator/prometheus` (dev/internal). Define symptom-based SLOs (e.g., `p99` wallet mutation latency < 250ms, `5xx` error rate < 0.1%).
