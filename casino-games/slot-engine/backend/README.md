# Slot Engine Backend (`casino-games/slot-engine/backend`)

Walking-skeleton backend for the server-authoritative play-money slot engine (`slot-engine`).
**Stack:** Java 21 / Spring Boot 4.2.0 / Gradle 9.9.3 / PostgreSQL 16 + Flyway

## Quick Start

### Prerequisites

- **JDK 21** (Gradle toolchain targets `--release 21`; in IntelliJ set **Gradle JVM** to JDK 21)
- **Docker** (Testcontainers PostgreSQL 16 integration tests and local Postgres)
  - On macOS with Colima set `DOCKER_HOST` for your shell (never commit machine-specific paths):
    ```bash
    export DOCKER_HOST="unix://${HOME}/.colima/default/docker.sock"
    export TESTCONTAINERS_RYUK_DISABLED=true
    ```

### Run Locally

1. Start the slot-engine PostgreSQL database from `casino-games/slot-engine/`:
   ```bash
   cd casino-games/slot-engine
   docker compose up -d postgres
   ```
   The compose stack provisions **only** the dedicated `slot_engine` database and its two roles
   via `docker/postgres/init/01-slot-engine-bootstrap.sql`; it exposes port `5433` by default
   (override with `SLOT_DB_PORT`) so it can coexist with `casino`'s PostgreSQL on `5432`.
2. Start the backend from `casino-games/slot-engine/backend/`:
   ```bash
   ./gradlew bootRun
   ```
   `bootRun` activates the `dev` profile by default (colored logs, Swagger UI, OpenAPI docs,
   Prometheus, health details). Flyway runs with the separate migration role before the app role
   starts serving requests.

**Local URLs (`dev` profile):**
- [Swagger UI](http://localhost:8080/swagger-ui/index.html)
- [OpenAPI JSON](http://localhost:8080/v3/api-docs) · [OpenAPI YAML](http://localhost:8080/v3/api-docs.yaml)
- [Health Endpoint](http://localhost:8080/actuator/health)
- `GET /v1/slots/info` — temporary `dev`-only scaffold probe (not part of the §6 public route contract)

## Database Isolation & Least-Privilege Roles

`slot-engine` owns a dedicated `slot_engine` PostgreSQL database, an independent Flyway history,
and separate least-privilege roles (ADR-SL-01):

| Role | Created by | Privileges |
| --- | --- | --- |
| `slot_engine_flyway` | Compose init / environment provisioning | Owns `slot_engine` and the `public` schema; runs Flyway DDL migrations |
| `slot_engine_app` | Compose init / environment provisioning | Runtime login role; `CONNECT` on `slot_engine`, `USAGE` on `public`, and `SELECT/INSERT/UPDATE/DELETE` on `game_rounds` only. No DDL, no `flyway_schema_history` access, no explicit grants on any other database |

- The runtime datasource (`spring.datasource.*`, env `DB_URL`, `DB_USER`, `DB_PASSWORD`) connects
  only as `slot_engine_app` to `slot_engine`.
- Flyway (`spring.flyway.user`/`password`, env `FLYWAY_DB_USER`, `FLYWAY_DB_PASSWORD`) uses a
  separate ephemeral connection as `slot_engine_flyway`; the runtime Hikari pool never holds DDL
  credentials.
- `V1__create_game_rounds.sql` creates the single owned table `game_rounds` and grants DML on that
  table only to `slot_engine_app`. Deployed environments must provision the equivalent roles before
  the first migration.
- **Exception, hosted UAT only: a single role.** `slot_engine_app` owns the `slot_engine` database and
  runs both Flyway and the application, so the runtime pool does hold DDL rights there. This is covered
  by the owner waiver ai-task-board#245, renewed to 2027-01-05 for the casino and Slots databases.
  Create the role **by SQL**, not through the Neon console or API (those add it to `neon_superuser`):
  ```sql
  CREATE ROLE slot_engine_app LOGIN PASSWORD '<secret>';
  GRANT slot_engine_app TO CURRENT_USER; -- needed to assign ownership to it
  CREATE DATABASE slot_engine OWNER slot_engine_app;
  REVOKE ALL ON DATABASE slot_engine FROM PUBLIC;
  -- connected to slot_engine:
  REVOKE ALL ON SCHEMA public FROM PUBLIC;
  ```
  Also revoke `PUBLIC` `CONNECT`/`TEMP` on every other database on the same server, after confirming
  that each role which needs one of them (including casino's) has its own explicit grant.
- The local compose stack runs a dedicated PostgreSQL instance/port and never creates or references
  a `casino` database, tables, or credentials, so there is no casino database to reach from it.
- **Shared-server precondition:** PostgreSQL grants `PUBLIC` `CONNECT`/`TEMP` on newly created
  databases by default. The bootstrap revokes `PUBLIC` on `slot_engine` and the bootstrap `postgres`
  database and grants nothing on any other database. If slot-engine shares a PostgreSQL server with
  other databases (for example `casino`), database owners/operators must also revoke `PUBLIC`
  `CONNECT`/`TEMP`/`CREATE` on non-slot databases and must never grant privileges there to
  `slot_engine_app`; only then is cluster-wide zero-connect guaranteed.
- Local-only default development credentials live in `docker-compose.yml`, the bootstrap SQL, and
  `application-dev.yml`; deployments inject secrets via environment variables.

### Verify Isolation Locally

```bash
cd casino-games/slot-engine
docker compose up -d postgres

# Runtime role and database identity (works before migrations)
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "SELECT current_database(), current_user"

# Apply Flyway V1 once before table-specific checks. Run this in another terminal and
# Ctrl-C after startup (or keep bootRun running):
#   cd backend && ./gradlew bootRun

# Runtime role can DML the owned table after Flyway V1 has run
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "SELECT count(*) FROM game_rounds"

# Runtime role has no DDL or Flyway history access (both must fail)
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "CREATE TABLE should_fail (id integer)"
docker compose exec postgres psql -U slot_engine_app -d slot_engine \
  -c "SELECT * FROM flyway_schema_history"

# No casino database exists in the slot-engine stack (connection must fail)
docker compose exec postgres psql -U slot_engine_app -d casino -c "SELECT 1"
```

`DatabaseIsolationIntegrationTest` repeats these guarantees against Testcontainers PostgreSQL 16,
including creating a decoy `casino` database/table in the same instance. It intentionally does not
revoke `PUBLIC` itself: it asserts `slot_engine_app` has no explicit database/table grants and cannot
`SELECT`, `DELETE`, or `CREATE` there (see the shared-server precondition above).
`FlywayMigrationIntegrationTest` verifies the migration role, `game_rounds`
columns/constraints/indexes, check-constraint rejection paths, and bootstrap idempotency.

### Configuration Variables

| Variable | Purpose | Local dev default (`application-dev.yml`) |
| --- | --- | --- |
| `DB_URL` | Runtime JDBC URL | `jdbc:postgresql://localhost:5433/slot_engine` |
| `DB_USER` | Runtime DB role | `slot_engine_app` |
| `DB_PASSWORD` | Runtime DB password | `slot_engine_app_dev` |
| `FLYWAY_DB_USER` | Migration DB role | `slot_engine_flyway` |
| `FLYWAY_DB_PASSWORD` | Migration DB password | `slot_engine_flyway_dev` |
| `SLOT_LOCK_TIMEOUT_MS` | PostgreSQL session `lock_timeout` | `5000` |
| `SLOT_MATH_MAX_WAGER_MINOR_UNITS` | Effective per-service max wager ceiling (minor units, `<= 1,000,000` global; keep in sync with casino, TENSION T-6) | `1000000` |
| `SLOT_MATH_MAX_PAYOUT_MINOR_UNITS` | Effective per-service max payout ceiling (minor units, `<= 100,000,000` global; keep in sync with casino, TENSION T-6) | `100000000` |
| `SLOT_AUTH_ISSUER` | Pinned player JWT `iss` (exact match) | `https://casino.gnovoab.com` |
| `SLOT_AUTH_AUDIENCE` | Player JWT `aud` (single string, exact match) | `casino-api` |
| `SLOT_JWKS_URL` | `casino` JWKS endpoint consumed by the verifier | `http://localhost:8080/.well-known/jwks.json` |
| `SLOT_JWKS_CONNECT_TIMEOUT_MS` | JWKS HTTP connect timeout | `1000` |
| `SLOT_JWKS_READ_TIMEOUT_MS` | JWKS HTTP request/read timeout | `2000` |
| `SLOT_JWKS_MAX_AGE_SECONDS` | Fallback JWKS cache TTL when `Cache-Control` has no `max-age` (also used for `max-age<=0` so per-request refreshes cannot exceed casino rate limits) | `300` |
| `SLOT_JWKS_UNKNOWN_KID_COOLDOWN_SECONDS` | Minimum interval between bounded unknown-`kid`/failed-cache refreshes | `30` |
| `SLOT_AUTH_MAX_TOKEN_LENGTH` | Maximum accepted raw Bearer token length | `8192` |
| `SLOT_JWKS_STARTUP_PREFETCH` | Best-effort JWKS warmup at startup | `true` |
| `SLOT_SYNC_WAGER_GRACE_SECONDS` | `INITIATED` in-flight lease/grace before stale sweeper recovery | `120` |
| `SLOT_SYNC_PAYOUT_GRACE_SECONDS` | Creator lease grace written on `PAYOUT_PENDING` | `60` |
| `SLOT_INITIAL_WAGER_BACKOFF_SECONDS` | Compatibility alias for the entry backoff due time; validated at startup to equal stage 0 of the shared `round.saga` backoff schedule (`30s`) | `30` |
| `SLOT_POLL_RETRY_AFTER_SECONDS` | `Retry-After` value for `202`/`ROUND_IN_PROGRESS` polling | `2` |
| `SLOT_POST_ROUNDS_RATE_LIMIT_PER_MINUTE` | Per-verified-player `POST /rounds` fixed-window limit (process-local per replica; stale windows pruned and tracked-player map bounded to 10,000 per process, oldest evicted at cap) | `120` |
| `SLOT_SWEEPER_ENABLED` | Enables the multi-replica leased reconciliation sweeper and scheduling; must equal `SLOT_WALLET_ENABLED` (symmetric fail-fast guard in all profiles). Default disabled | `false` |
| `SLOT_SWEEPER_POLL_INTERVAL` | Sweeper poll fixed delay | `30s` |
| `SLOT_SWEEPER_LEASE_DURATION` | Per-claim lease (`locked_until`) written before any HTTP call. When both wallet and sweeper are enabled, startup requires this to be at least the configured wallet lookup/payout retry budget: `max-attempts × (connect-timeout + max(payout-read-timeout, lookup-read-timeout)) + (max-attempts − 1) × retry-max-backoff` (default budget 34s) | `5m` |
| `SLOT_SWEEPER_WAGER_CONFIRMATION_WINDOW` | Stale-`INITIATED` revocation confirmation wait after lookup `404` before a confirmation `404` may mark synthetic `FAILED` | `60s` |
| `SLOT_SWEEPER_BATCH_SIZE` | Bounded claim batch per sweep arm (`1..100`) | `20` |
| `SLOT_SWEEPER_CONCURRENCY` | Bounded sweeper worker concurrency (`1..16`) | `4` |
| `SLOT_WALLET_ENABLED` | Enables outbound casino wallet composition; default disabled returns fail-closed `UnconfiguredWalletPort` and requires no secrets. Must equal `SLOT_SWEEPER_ENABLED` (symmetric fail-fast guard in all profiles); production activation requires validated deployment configuration and release approval | `false` |
| `SLOT_WALLET_BASE_URL` | Casino internal wallet base URL; HTTPS required, except plain HTTP loopback in non-prod `dev`/`test` profiles; userinfo/query/fragment rejected and redirects never followed | `http://localhost:8080` |
| `SLOT_WALLET_ISSUER` | Service JWT `iss`/`sub` (exact `slot-engine`) | `slot-engine` |
| `SLOT_WALLET_AUDIENCE` | Service JWT `aud` (exact `casino-wallet-internal`) | `casino-wallet-internal` |
| `SLOT_WALLET_SIGNING_KEY_ID` | Service JWT header `kid` (`^[A-Za-z0-9_-]{1,128}$`) | `slot-engine-2026-01` |
| `SLOT_WALLET_JWT_TTL_SECONDS` | Service JWT TTL, strictly `1..60` seconds | `60` |
| `SLOT_WALLET_SIGNING_PRIVATE_KEY_PEM` | PKCS#8 RSA `>=2048`/`e>=65537` private key PEM; validated at startup only when enabled, never logged or exposed through accessors | empty |
| `SLOT_WALLET_SIGNING_PUBLIC_KEY_PEM` | Optional X.509 RSA public key PEM cross-checked against the private key | empty |
| `SLOT_WALLET_MAX_ATTEMPTS` | Total attempts per wallet call, `1..5` (default 4 = 3 retries on transient failures only) | `4` |
| `SLOT_WALLET_RETRY_BASE_BACKOFF` | Exponential retry backoff base | `200ms` |
| `SLOT_WALLET_RETRY_MAX_BACKOFF` | Retry backoff cap and `Retry-After` clamp (`<=30s`) | `2s` |
| `SLOT_WALLET_MAX_CONCURRENT_CALLS` | Per-instance Resilience4j bulkhead concurrency (`1..64`) | `4` |
| `SLOT_WALLET_CONNECT_TIMEOUT` | Outbound wallet connect timeout | `1s` |
| `SLOT_WALLET_WAGER_READ_TIMEOUT` | Synchronous `wallet-wager` read timeout | `3s` |
| `SLOT_WALLET_PAYOUT_READ_TIMEOUT` | `wallet-payout` read timeout | `6s` |
| `SLOT_WALLET_LOOKUP_READ_TIMEOUT` | `wallet-lookup` read timeout | `6s` |

**Wallet/sweeper activation and rollback runbook note:** `slot.wallet.enabled` and
`slot.sweeper.enabled` both default to `false`. Startup fails fast in all profiles when the two
flags differ (`wallet=true, sweeper=false` or `sweeper=true, wallet=false`); enabling both is
deployment configuration that requires validated production config and release approval. Disabled
(or rolled back) mode returns fail-closed `UnconfiguredWalletPort` and requires no secrets; the
scheduler is not registered and `@EnableScheduling` is not activated.

**Drain before switching the wallet off.** Turning the flags off does not release in-flight spins.
Unresolved `INITIATED`/`WAGER_UNKNOWN`/`PAYOUT_PENDING` rows keep holding the player's active-round
guard for as long as the sweeper is off: the 20h halt is applied by the sweeper, so it does not run
either. First stop players spinning, leave wallet and sweeper on until this returns `0`, then switch
both off:

```sql
SELECT count(*) FROM game_rounds
 WHERE status IN ('INITIATED', 'WAGER_UNKNOWN', 'PAYOUT_PENDING');
```

If rows are already stuck, re-enable both so the sweeper can reconcile them; rows older than 20h go to
`RECONCILIATION_REQUIRED` for manual follow-up.

**Sweeper runbook notes:** the sweeper reads due `WAGER_UNKNOWN`/`PAYOUT_PENDING` rows and stale
`INITIATED` rows (`FOR UPDATE SKIP LOCKED`, deterministic due-time/id order, fresh DB
`gen_random_uuid()` `lease_token` committed before any HTTP call; `lease_owner` is diagnostics
only). It reconciles wagers read-only via `wallet-lookup` (never re-POSTs `WAGER`), retries
`PAYOUT` with the same deterministic `payout:{roundId}` key, and finishes every transition through
the shared `round.saga` status+lease-token guarded methods (zero rows re-read, never overwrite).
`slot.sweeper.lease-duration` must cover the configured wallet lookup/payout worst-case retry
budget whenever both features are enabled (fail-fast at startup; default 5m lease vs default 34s
budget).
A stale-`INITIATED` `404 LEDGER_ENTRY_NOT_FOUND` first moves to `WAGER_UNKNOWN` with
`next_retry_at = now + wagerConfirmationWindow`; only a confirmation `404` at/after that due marks
synthetic `FAILED` (`WAGER_NOT_COMMITTED`/503). `Unavailable` (`401`/`403`/`404 PLAYER_NOT_FOUND`)
stays unresolved as `WAGER_UNKNOWN` with an ERROR log and no RNG/FAILED/re-POST. Backoff follows the
shared `round.saga` schedule `30s → 1m → 2m → 5m → 15m` cap (`attempt_count` supplied by guarded
finishes); unresolved age is measured from `created_at` through the injected `Clock` (`> 1h` WARN +
`slot.sweeper.stuck_over_1h` metric, retries continue; `>= 20h` halts to
`RECONCILIATION_REQUIRED` + `slot.sweeper.reconciliation_required` metric + ERROR log, checked
before HTTP). The positive-allowlist active-round index excludes `RECONCILIATION_REQUIRED`, so the
player can start a new spin immediately with a new key. Sweeper metrics carry only bounded exact
outcome labels (`slot.sweeper.outcomes`), never player/round tags or PII.

## Architecture at a Glance

Base package: `com.gnovoab.casino.slot` (architecture blueprint §3).

| Package | Contents |
| --- | --- |
| `math` | `RngPort`, production `SecureRandomRngAdapter`; `math.kernel` pure exact-integer evaluator & immutable records; `math.config` strict loaders, canonical `mathHash`, fail-fast validator gates 1–8, catalogs and verification report I/O |
| `auth` | Stateless RS256 player JWT verification (`PlayerJwtVerifier`), strict JWKS parser (`JwksDocument`), conditional ETag/max-age in-memory `JwksCache` with bounded unknown-`kid` refresh, `HttpJwksFetcher`, and `PlayerJwtAuthenticationFilter` (`ROLE_PLAYER`, 401/503 fail-closed) |
| `round` | `RoundService` (config, create/replay/read, lookup-before-conflict decision table, synchronous saga), strict `SpinRequestParser`, canonical request hash, per-player `PlayerRateLimiter`, response mapping/`StepJsonCodec`; `round.persistence` exclusive `game_rounds` owner (`RoundPersistence` guarded SQL + `ClaimedRound` + `GameRoundEntity`/`GameRoundRepository`); `round.saga` shared guarded transitions/single-commit RNG/backoff schedule; `round.sweeper` leased multi-replica reconciliation (`RoundSweeper`, `SweeperProperties`/`SweeperSettings`) |
| `walletclient` | `WalletPort` typed outcomes (`wager`/`payout`/`lookupWager`) carrying a pre-attempt `WagerAttemptGuard` lease fence (must be called before every WAGER send/retry; denial returns `WagerOutcome.LeaseLost` with no send), fail-closed `UnconfiguredWalletPort` fallback, and the per-service RS256 Service-JWT `CasinoWalletClient` with separate `wallet-wager`/`wallet-payout`/`wallet-lookup` Resilience4j policies, bounded streaming response parsing, sticky ambiguity, and bounded metrics (composition in `config.WalletConfig`/`WalletProperties`, activation guarded until Slice 3) |
| `config` | `Clock` bean (UTC), security/JWK/round/rate-limit/sweeper properties and beans, symmetric wallet/sweeper activation guard, conditional `@EnableScheduling` sweeper wiring, OpenAPI 3.1 config, Flyway runner, math/observability beans |
| `shared` | `CorrelationIdFilter` (strict `X-Correlation-Id`, silent UUID fallback, MDC + echo), `SensitiveHeaderObservationFilter`, `ApiErrorCode`/`ApiException` RFC 7807 model, bounded `SlotMetrics`, `TracePropagation` |
| `web` | Public REQ-SL-001 `SlotApiController` routes, `web.error.ApiExceptionHandler` (`application/problem+json`, retry/rate-limit headers, non-leaking catch-all `503 SERVICE_UNAVAILABLE` for unexpected server/DB failures), dev-only `/v1/slots/info` probe; actuator health/metrics |

### Architectural Invariants (Enforced by `ArchitectureRulesTest`)

1. **Injected UTC `Clock`:** production code must not call `Instant.now()`, `LocalDate.now()`, or
   `LocalDateTime.now()`.
2. **Centralized unbiased randomness:** production code must not call `Math.random()`,
   `new Random()`, `ThreadLocalRandom`, or `SplittableRandom`; `SecureRandom` is only permitted
   behind `RngPort` in `SecureRandomRngAdapter`.
3. **Math kernel purity:** `math.kernel` must not depend on Spring, JPA, servlet, or Jackson types; `math.config` may use Jackson but not Spring/JPA/servlet.
4. **Filter hygiene:** servlet filters are constructed in `SecurityConfig`, never annotated
   `@Component`/`@Service`, and never call raw `getRequestURI()`.
5. **Web layering:** `web` must not depend on repositories, persistence, sweepers, wallet clients,
   JPA, JDBC, or transaction APIs.
6. **Round/auth/walletclient layering:** `round` must not call HTTP clients directly (wallet calls
   go through `WalletPort`, and no DB transaction spans a remote call); `auth` stays independent of
   `round`/`walletclient`/JPA; `walletclient` stays independent of `round`/`auth`/`web`/JPA.
7. **Sweeper isolation and single write path:** `round.sweeper` must not depend on `web`, `auth`,
   JPA, JDBC, transaction APIs, or direct HTTP clients, and `RoundSweeper` must depend on
   `round.saga` so every settlement/backoff/failure/halt uses the shared guarded write path.
8. **Non-vacuous rules:** every rule scope is asserted non-empty and each Clock/randomness/filter,
   web/round/saga/sweeper layering rule has a negative fixture proving it fails on a real
   violation.

## Profiles, Endpoints & Configuration

**Hosted UAT (`SPRING_PROFILES_ACTIVE=uat`, `application-uat.yml`).** `SlotUatStartupValidator`
refuses to start on a missing or unsafe value. Required variables: `DB_URL` (direct Neon host,
database `slot_engine`, `sslmode=verify-full`,
`sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory`), `DB_USER` and `FLYWAY_DB_USER` (both
`slot_engine_app`), `DB_PASSWORD` and `FLYWAY_DB_PASSWORD` (same secret), `SLOT_AUTH_ISSUER`,
`SLOT_AUTH_AUDIENCE`, `SLOT_JWKS_URL`, `SLOT_WALLET_BASE_URL`. `PORT` defaults to `8080`.

**The wallet and sweeper are locked off in hosted UAT** (owner condition: the switches stay off until
the controls are built and reviewed). Startup is refused unless `slot.wallet.enabled` and
`slot.sweeper.enabled` are `false`, or if either signing key PEM is supplied. A later, reviewed pull
request lifts this pin; no environment variable does.

| Endpoint | Auth | Response contract (`dev` and prod) |
| --- | --- | --- |
| `GET /v1/slots/{gameId}/config` | Player RS256 JWT | `200` active config JSON (`Cache-Control: private, max-age=60`); `400 VALIDATION_ERROR`; `404 GAME_NOT_FOUND`; `401 UNAUTHORIZED`; `503 SERVICE_UNAVAILABLE` (JWKS unavailable, fail closed) |
| `POST /v1/slots/{gameId}/rounds` | Player RS256 JWT + `Idempotency-Key` | `200` `SETTLED`/`PAYOUT_PENDING`/`RECONCILIATION_REQUIRED` or verbatim replay; `202` `WAGER_UNKNOWN`; `400 VALIDATION_ERROR`; `401`; `403 SELF_EXCLUDED`; `404 GAME_NOT_FOUND`; `409 IDEMPOTENCY_KEY_CONFLICT`/`ROUND_IN_PROGRESS`/`ACTIVE_ROUND_IN_PROGRESS`; `422 INSUFFICIENT_FUNDS`; `429 RATE_LIMIT_EXCEEDED` (+ `Retry-After`, `RateLimit-*`); `503 WAGER_NOT_COMMITTED`/`SERVICE_UNAVAILABLE` |
| `GET /v1/slots/{gameId}/rounds/latest` | Player RS256 JWT | `200` most recent round (any status); `204` when none; `404 GAME_NOT_FOUND`; `401`; `503` |
| `GET /v1/slots/{gameId}/rounds/{roundId}` | Player RS256 JWT | `200` ownership-scoped round; `400` invalid UUID; `404 ROUND_NOT_FOUND` (non-owned/missing/wrong game); `401`; `503` |
| `GET /v1/slots/info` | dev: none; prod: JWT required | `200` service identity in `dev` (temporary scaffold probe); `401` in prod (probe not loaded; outside §6 contract) |
| `GET /actuator/health` | none | `200 UP` (`dev`: with details; prod: no details) |
| `GET /actuator/health/liveness` | none | `200 UP` |
| `GET /actuator/health/readiness` | none | `200 UP` |
| `GET /v3/api-docs`, `/v3/api-docs.yaml`, `/swagger-ui/index.html` | dev: none; prod: blocked | `200` in `dev`; `403` in prod (disabled) |
| `GET /actuator/prometheus` | dev: none; prod: not exposed | `200` Prometheus metrics in `dev`; `401` unauthenticated outside `dev` |

All `/v1/slots/**` responses echo validated `X-Correlation-Id`; errors are RFC 7807
`application/problem+json` with `errorCode`, `Cache-Control: no-store`, and no tokens/PII.
Unexpected server/DB failures return a static non-leaking `503 SERVICE_UNAVAILABLE` (`Retry-After: 2`)
while only the exception class and correlation id are logged; servlet `ERROR` dispatches are permitted
so container error handling is not masked as `401`, while direct external `/error` stays protected.
Auth parsing is skipped on non-`/v1/slots/**` paths (for example actuator health/docs).

**Rate-limit budget limitation:** `PlayerRateLimiter` is a process-local in-memory fixed 60-second
window keyed by verified JWT `sub`; there is no shared store. Across `N` replicas the effective
aggregate budget can be up to `N × 120` requests/minute per player, and windows are aligned to epoch
boundaries per process. Stale windows are pruned at window rollover and the tracked-player map is
bounded (10,000 entries per process; oldest entry evicted at capacity) so memory cannot grow without
bound.

- `src/main/resources/application.yml` — base config (`ddl-auto: validate`, `open-in-view: false`,
  ECS structured JSON logging, OpenTelemetry tracing, graceful shutdown, health-only actuator,
  `slot.auth` issuer/audience/JWKS/cache bounds, `slot.rounds` lease/grace/retry timings,
  `slot.rate-limit.post-rounds-per-minute`, `slot.sweeper` leased reconciliation bounds, and
  `slot.wallet` outbound wallet settings).
- `src/main/resources/application-dev.yml` — enables Swagger UI, `/v3/api-docs` (OpenAPI 3.1),
  Prometheus, health details, console trace/span logging, and local DB role credentials.
- `src/main/resources/db/migration/V1__create_game_rounds.sql` — Flyway baseline for `game_rounds`
  (architecture §5: columns, status/next_retry_at/lease/in-flight-marker checks, idempotency +
  positive-allowlist active-round unique indexes, sweeper due-scan, stale-INITIATED and ownership
  indexes, runtime DML grant).
- `../docker-compose.yml` — local PostgreSQL 16 for `slot_engine` only.
- `../docker/postgres/init/01-slot-engine-bootstrap.sql` — creates dedicated migration/runtime roles,
  `slot_engine` database, schema ownership, and connection isolation.

## Quality Gates & Testing

Run the full verification suite (Docker required; set `DOCKER_HOST` per the prerequisites if using
Colima):

```bash
./gradlew spotlessApply check --no-build-cache
```

This runs:

1. **Spotless** (`googleJavaFormat`, unused imports, trailing whitespace) — auto-fix with `./gradlew spotlessApply`.
2. **Checkstyle** (`config/checkstyle/checkstyle.xml`, 0 warnings allowed).
3. **Error Prone + NullAway** (compile-time bug and null-safety checks on `com.gnovoab.casino`).
4. **Tests** (JUnit 5 + AssertJ + ArchUnit + Testcontainers PostgreSQL 16):
   - `ObservabilityAndOpenApiTest` — dev health/probes, service info, correlation ID echo/fallback,
     OpenAPI 3.1 JSON/YAML, Swagger UI, Prometheus, Clock/RngPort wiring, no default in-memory user,
     and live sensitive-header observation filter wiring.
   - `OpenApiDisabledInProdTest` — docs return `403`, metrics unexposed, health minimal,
     unauthenticated `/v1/slots/**` returns `401` with echoed correlation ID, ECS logging and
     springdoc-disabled defaults outside `dev`.
   - `LogTraceCorrelationTest` — `traceId`/`spanId` MDC propagation and dev console pattern.
   - `FlywayMigrationIntegrationTest` — V1 applied by `slot_engine_flyway`; columns, indexes,
     constraints, unique/partial-index behavior, and check-constraint rejection.
   - `DatabaseIsolationIntegrationTest` — current database/user, DML-only grants, no DDL/Flyway
     history access, and no access to a decoy `casino` database/table.
   - `SlotApiIntegrationTest` — MockMvc + Testcontainers PostgreSQL + local JWKS server covering
     AC-RND-3..11 and CONC-RND-1..3: config/unknown-game 404, pre-persistence validation, full
     idempotency matrix (settled/pending/reconciliation replay, hash mismatch, `FAILED` mappings
     including synthetic `WAGER_NOT_COMMITTED`, in-flight `ROUND_IN_PROGRESS` with
     `roundId`/`roundStatus`/`Retry-After`, active-round conflict, terminal/reconciliation release),
     ownership-scoped round reads/204 latest, 401 auth failures and bounded unknown-`kid` refresh,
     120/min rate limit with headers, Cache-Control/correlation/no-PII logs/bounded metrics,
     persistence guards/entity mapping, and latch-synchronized concurrency scenarios.
   - `SlotSweeperIntegrationTest` — Testcontainers PostgreSQL sweeper coverage: leased two-arm
     claims (`FOR UPDATE SKIP LOCKED`, deterministic order, per-arm batch, fresh tokens committed
     before HTTP), CONC-RND-4..8, crash before/after `WAGER`, stale-`INITIATED` confirmation
     window, T-4 `Unavailable` interim posture, read-only lookup mismatch/not-found (no RNG),
     same-key `PAYOUT` retry/non-retryable halt, backoff schedule, 1h WARN / 20h halt Clock
     boundaries, same-replica re-claim fencing, and synthetic `FAILED` replay.
   - `AuthJwksOutageIntegrationTest` — fail-closed `503 SERVICE_UNAVAILABLE` on unreachable JWKS
     with zero DB/wallet side effects; missing/malformed tokens still `401`; correlation fallback.
   - `ServerErrorIntegrationTest` — unhandled persistence/datasource `RuntimeException` returns
     static non-leaking `503 SERVICE_UNAVAILABLE` ProblemDetail with headers; direct `/error` stays
     protected while servlet `ERROR` dispatch is permitted; permitted non-API paths skip auth parsing.
   - `ArchitectureRulesTest` — Clock, RngPort/randomness, math purity, filter, auth/round/walletclient
     layering, and controller-purity rules with non-vacuous scope assertions and negative fixtures.
   - Unit tests for auth (`HttpJwksFetcher`, `JwksCache`, `JwksDocument`,
     `JwksPlayerJwtVerifier`, `PlayerJwtAuthenticationFilter`), round
     (`RoundService`, `SpinRequestParser`, `PlayerRateLimiter`, `RoundResponseMapper`,
     `StepJsonCodec`, `CanonicalRequestHash`, `RoundPersistence`), web (`SlotApiController`, `ApiExceptionHandler`),
     shared (`CorrelationIdFilter`, `SensitiveHeaderObservationFilter`, `SlotMetrics`,
     `MicrometerTracePropagation`, `ApiException`), walletclient, `SecureRandomRngAdapter`, and
     `ServiceInfoController`.
5. **JaCoCo** — 85% line / 80% branch on gated feature/logic packages (`slot.auth*`, `slot.math*`,
   `slot.round*` incl. `round.persistence`, `slot.shared*`, `slot.walletclient*`, `slot.web*`) with
   `verifyJacocoScope` failing if any include matches no measured lines. Spring config wiring
   classes (`config`: `SecurityConfig`, `AuthConfig`, `RoundConfig`, `FlywayConfig`, etc.) are
   exercised by integration tests but intentionally excluded from coverage/mutation gating,
   mirroring the `casino/backend` domain-package gate convention.

Mutation testing:

```bash
./gradlew pitest --no-build-cache
```

Targets the same gated production feature/logic classes (`slot.auth.*`, `slot.math.*`,
`slot.round.*`, `slot.shared.*`, `slot.walletclient.*`, `slot.web.*`) with an 80% mutation
threshold.

### Math Certification (`./gradlew verifySlotMath`)

`./gradlew verifySlotMath` is a cacheable task that loads every Game Descriptor + referenced Math
Pack, validates gates 1–7, runs the production `PaylineSlotEvaluator` through:
1. an exact 100% combinatorial enumeration when the stop space is <= 10,000,000 combinations
   (`classic-3reel`: 32^3 = 32,768 boards; exact RTP `9597.47314453125` bps),
2. deterministic sharded 10,000,000-spin Monte Carlo (fixed default seed `2026121701`, 8 shards,
   ordered reduction, byte-identical metrics for the same seed/shard count), and
3. gate-8 report parity: candidate reports are written to `build/verification/` and compared
   byte-for-byte with the committed classpath reports under `src/main/resources/slots/verification/`.

The committed `classic-3reel` v1.0.0 report is
`src/main/resources/slots/verification/classic-3reel/1.0.0.json` (`status = PASSED`,
`mathHash = 16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58`, report SHA-256
`ad677c9ca3682e75acfd56cc3d77c501bcbdef63a6fe1a4cee1db320f24d5029`). The task never overwrites
committed reports: an edited immutable pack whose canonical `mathHash` no longer matches the
committed report fails fast and requires a SemVer bump + re-certification. For a brand-new SemVer
whose committed report does not exist yet, explicitly opt in with
`./gradlew verifySlotMath -Pslot.math.verify.allowNewReport=true` to generate a candidate under
`build/verification/`, then copy/commit it and rerun without the flag.
The 10M-spin run stays out of `./gradlew check`; `check` runs strict artifact validation, golden
spins, WILD/SCATTER kernel fixtures, a fast seeded smoke simulation, and report-parity tests.

## Dependency Management

- Versions are centralized in `gradle/libs.versions.toml` (no dynamic `+` versions).
- Dependency locking is enabled (`gradle.lockfile`, `settings-gradle.lockfile`). After adding or
  upgrading dependencies, regenerate locks with:
  ```bash
  ./gradlew dependencies --write-locks
  ```
- Gradle Build Cache, Configuration Cache, and parallel execution are enabled in `gradle.properties`.
