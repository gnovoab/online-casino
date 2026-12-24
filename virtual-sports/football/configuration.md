# Configuration Reference (`OQ-FB-01` baseline values)

Configuration is environment-variable driven; defaults in `application*.yml` are safe local
values or fail-closed toggles. Numeric tuning values below are baseline defaults from
`architecture.md` §10 (`OQ-FB-01`) and may be tuned without changing requirements ACs.

Property → default → invariant/bounds → real Spring binding/startup test mapping (and the
non-vacuous mutation proof summary) lives in [`docs/config-matrix.md`](docs/config-matrix.md)
(`WI-FB-005-PREV-1`, board `#142`).

## Services, Databases and Ports

| Service | Base package | Default port | Database | Runtime role (DML-only) | Flyway role (DDL) |
| --- | --- | --- | --- | --- | --- |
| Engine | `com.gnovoab.virtualsports.football.engine` | `8081` (`SERVER_PORT`) | `football_engine` | `football_engine_app` | `football_engine_flyway` |
| Sportsbook | `com.gnovoab.virtualsports.football.sportsbook` | `8082` (`SERVER_PORT`) | `football_sportsbook` | `football_sportsbook_app` | `football_sportsbook_flyway` |

Both services use `spring.jpa.hibernate.ddl-auto=validate` and HikariCP
`connection-init-sql: SET lock_timeout = '${FOOTBALL_LOCK_TIMEOUT_MS:5000}ms'`. Local Compose
exposes PostgreSQL on host port `5433`; tests use Testcontainers PostgreSQL + Kafka.

RFC 7807 problem `type` URIs use `football.errors.problem-type-base-uri`
(`${FOOTBALL_ERROR_TYPE_BASE_URI:<module default>}`) appended with the lowercased error code:
Engine defaults to `https://engine.gnovoab.com/errors` and Sportsbook defaults to
`https://online-casino.gnovoab.com/errors`.

## Kafka Topics (JSON Schema `schemaVersion = 1`, `BACKWARD_TRANSITIVE`)

| Topic | Key | Partitions (default) | Cleanup / retention | Provisioned by |
| --- | --- | --- | --- | --- |
| `vs.soccer.match-events.v1` | `seriesId` | 6 | `delete`, `604800000` ms (7d) | Engine `KafkaTopicConfig` / Compose init |
| `vs.soccer.control.v1` | `competitionId` | 3 | `compact` (Slice 2 reserved, no Slice 1 producer/consumer) | Engine `KafkaTopicConfig` / Compose init |
| `vs.soccer.sportsbook.dlq.v1` | `seriesId` | 6 | `delete`, `604800000` ms (7d) | Sportsbook `KafkaTopicConfig` / Compose init |

Producer defaults: `acks=all`, `enable.idempotence=true`, String serializers (JSON payloads on the
wire). Consumer defaults (Sportsbook): group `virtual-football-sportsbook-v1`,
`auto-offset-reset=earliest`, `enable-auto-commit=false`. Topic auto-creation by applications is
off by default (`KAFKA_ADMIN_AUTO_CREATE=false`, `KAFKA_TOPICS_AUTO_CREATE=false`); Compose
`kafka-init` provisions all three topics. Set both to `true` only against a throwaway broker.

## Engine Snapshot API (`ADR-FB-05`/`A2`)

| Property | Default | Purpose |
| --- | --- | --- |
| `engine.snapshot.enabled` | `false` (`ENGINE_SNAPSHOT_ENABLED`) | Fail-closed toggle; when false all Snapshot routes deny-all |
| `engine.snapshot.audience` | `virtual-football-engine-snapshot` | Required single-string `aud` |
| `engine.snapshot.max-token-ttl-seconds` | `60` (hard cap 300) | Reader Service JWT max `exp - iat` |
| `engine.snapshot.clock-skew-seconds` | `0` (`ENGINE_SNAPSHOT_CLOCK_SKEW_SECONDS`, hard cap 30) | Bounded skew applied consistently to `exp`, `nbf`, and future `iat` rejection |
| `engine.snapshot.rate-limit-per-minute` | `120` | Per-reader default rate limit |
| `engine.snapshot.readers.virtual-football-sportsbook.public-keys` | `${SNAPSHOT_READER_VIRTUAL_FOOTBALL_SPORTSBOOK_PUBLIC_KEYS:}` | JSON object mapping `kid` → PEM SPKI RSA public key (≥2048-bit); no private key on Engine. Startup fails when a reader is enabled with an invalid/missing key |

## Engine Feed Scheduler & Ordered Relay (`Slice 1`)

The single-league scheduler and ordered outbox relay are opt-in so a bare scaffold/test context does
not create fixtures or publish events; enable both in a running feed deployment
(`ENGINE_SCHEDULER_ENABLED=true`, `ENGINE_RELAY_ENABLED=true`).

| Property | Default | Purpose |
| --- | --- | --- |
| `engine.league.code` / `name` / `season` | `virtual-league-s1` / `Virtual Soccer League — Slice 1` / `2026` | Single active Slice 1 league definition |
| `engine.scheduler.enabled` | `false` (`ENGINE_SCHEDULER_ENABLED`) | Enables the single-league scheduler |
| `engine.scheduler.replica-id` | `engine-local` (`ENGINE_REPLICA_ID`) | Writer lease owner id (single-writer fencing) |
| `engine.scheduler.match-duration-minutes` | `90` | Real-time match duration and deterministic simulation length/settlement cutoff |
| `engine.scheduler.fixture-lead-minutes` | `90` | Fixture creation lead before kickoff (must be <= `match-duration-minutes`) |
| `engine.scheduler.lease-ttl-seconds` | `30` | Match writer lease TTL |
| `engine.scheduler.odds-refresh-seconds` | `30` | Pre-match ODDS refresh cadence |
| `engine.scheduler.odds-validity-seconds` | `60` | Explicit `validUntil` grace on each ODDS snapshot |
| `engine.scheduler.claim-batch-size` / `poll-interval-ms` | `10` / `1000` | Scheduler batch and poll cadence (`poll-interval-ms` 1..10000; failure retries use capped exponential backoff capped at 30000 ms) |
| `engine.relay.enabled` | `false` (`ENGINE_RELAY_ENABLED`) | Enables the single-threaded ordered outbox relay |
| `engine.relay.batch-size` / `ack-timeout-ms` / `poll-interval-ms` | `100` / `10000` / `1000` | Ordered relay batch/ack/poll tuning |
| `engine.relay.retry-initial-delay-ms` / `retry-max-delay-ms` | `1000` / `30000` | Capped exponential backoff after relay failures |

## Sportsbook Auth and Wallet Client

| Property | Default | Purpose |
| --- | --- | --- |
| `football.auth.jwks-uri` | `${CASINO_JWKS_URI:http://localhost:8080/.well-known/jwks.json}` | Cached `casino` JWKS (`max-age=300`, `ETag`/`304`) |
| `football.auth.issuer` | `${CASINO_JWT_ISSUER:https://casino.gnovoab.com}` | Required player JWT `iss` |
| `football.auth.audience` | `casino-api` | Required player JWT single-string `aud` |
| `football.wallet.base-url` | `${CASINO_INTERNAL_BASE_URL:http://localhost:8080}` | `casino` internal ADR-006/ADR-007 base URL |
| `football.security.allow-insecure-http` | `false` | Opt-in for plain `http://` outbound wallet/JWKS/snapshot URLs outside `dev` (which allows local http); redirects are never followed |
| `football.wallet.game-id` / `allowed-game-ids` | `virtual-football` / `virtual-football` | Literal `gameId` sent on every wallet call |
| `football.wallet.rate-limits.{wager,payout,refund,lookup}-per-minute` | `480` each (`FOOTBALL_WALLET_*_RATE_PER_MINUTE`) | Paced peak = 80% of `casino`'s `600 req/min` per-operation budget (`OQ-FB-10` mirror; keep aligned in deployment) |
| `football.wallet.timeouts.{connect,wager-read,async-read}` | `1s` / `3s` / `6s` | Outbound wallet HTTP timeouts |
| `football.wallet.retry.{max-attempts,base-backoff,max-backoff}` | `4` / `200ms` / `2s` | Bounded retries (3 retries / 4 total attempts) with same deterministic key; jittered exponential backoff, `max-backoff` also bounds honored `Retry-After` |
| `football.wallet.concurrency.max-concurrent-calls` | `4` (`FOOTBALL_WALLET_MAX_CONCURRENT_CALLS`) | Separate Resilience4j bulkhead cap per wallet operation (wager/payout/refund/lookup) |
| `football.wallet.in-flight-grace` | `60s` (`FOOTBALL_WALLET_IN_FLIGHT_GRACE`) | Placement lease/in-flight grace; startup-validated strictly greater than worst-case WAGER retry envelope + casino `5s` lock timeout |
| `football.wallet.finalize-window` | `10m` (`FOOTBALL_BET_FINALIZE_WINDOW`) | Finalize deadline for confirmed late debits |
| `football.wallet.service-jwt.{issuer,subject,audience,kid,private-key,ttl}` | `virtual-football` / `virtual-football` / `casino-wallet-internal` / `virtual-football-2026-01` / `${FOOTBALL_SERVICE_JWT_PRIVATE_KEY:}` / `60s` | Per-service RS256 Service JWT for ADR-006/ADR-007 wallet calls; missing/invalid private key fails startup outside `dev` |
| `football.auth.clock-skew` | `0s` | Strict player JWT `exp`/`nbf` clock skew (fail-closed) |
| `football.auth.{connect-timeout,read-timeout,jwks-max-age,unknown-kid-refresh-interval}` | `1s` / `2s` / `300s` / `30s` | JWKS fetch/cache and bounded unknown-`kid` refresh knobs |
| `football.feed.consumer-auto-startup` | `true` (`football.feed.consumer-auto-startup`) | Kafka listener auto-startup toggle |
| `football.workers.enabled` / `football.workers.scheduling-enabled` | `true` / `true` | Worker scheduling master switches; tests disable scheduling for deterministic manual ticks |
| `football.settlement.{batch-size,worker-concurrency,lease-ttl,poll-interval-ms}` | `20` / `4` / `60s` / `1000` | Settlement dispatcher claims/leases |
| `football.settlement.{retry-base-backoff,retry-max-backoff,warn-after,halt-before}` | `5s` / `900s` / `1h` / `20h` | Retry backoff and inherited 1h WARN / <20h halt bounds |
| `football.settlement.reconcile-backoff` / `reconcile-lease-ttl` / `reconcile-batch-size` | `30s,1m,2m,5m,15m` / `60s` / `20` | `WAGER_UNKNOWN`/stale-`PENDING_WAGER` sweeper controls |
| `football.feed.{topic,dlq-topic}` | `vs.soccer.match-events.v1` / `vs.soccer.sportsbook.dlq.v1` | Feed/DLQ topic names |
| `football.feed.{dlq-relay-batch-size,dlq-relay-poll-interval-ms,replay-poll-interval-ms,replay-batch-size,replay-lease-ttl}` | `50` / `1000` / `2000` / `10` / `60s` | DLQ alert relay and ops replay worker tuning |
| `football.feed.{snapshot-base-url,snapshot-enabled,snapshot-bearer-token}` | `http://localhost:8081` / `false` / empty | Optional Engine Snapshot bootstrap/gap-recovery client |
| `football.rate-limits.{placement,reads}-per-minute` | `30` / `120` | Per-player placement/read rate limits with `RateLimit-*`/`Retry-After` |

## Hosted UAT profile (`uat`, board #441 / #435 item 8)

Both services ship a thin `application-uat.yml` overlay on the hardened base config, plus a
fail-closed `FootballUatStartupValidator` (one per service, registered via
`META-INF/spring.factories` as an `ApplicationEnvironmentPreparedEvent` listener) that runs before
any bean exists. Violation messages name properties only, never values. `uat` cannot combine with
`dev` or `preview`; `football.security.allow-insecure-http=true`, `springdoc.*` enabled, Prometheus
exposure, non-`health`-only management, non-direct/non-`verify-full` DB URLs, non-TLS/PLAINTEXT
Kafka, local brokers, auto-create, missing/invalid Service JWT key, non-https outbound URLs and
persisted snapshot enablement are all rejected. No secrets or hostnames live in
`application-uat.yml`; every environment-specific value comes from environment variables
(secrets are owner/Render env only).

| Service | Env var | UAT value / requirement |
| --- | --- | --- |
| Both | `SPRING_PROFILES_ACTIVE` | `uat` only |
| Both | `PORT` | Render port binding (`server.port`: `${PORT:8081}` Engine / `${PORT:8082}` Sportsbook; takes precedence over base `SERVER_PORT`) |
| Both | `DB_URL` | `jdbc:postgresql://ep-*.aws.neon.tech/<db>?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory` (direct non-pooler Neon, no userinfo, allowlisted unique params) |
| Both | `DB_USER` / `DB_PASSWORD` | `football_engine_app`/`football_engine_flyway` or `football_sportsbook_app`/`football_sportsbook_flyway` roles; password secret |
| Both | `FLYWAY_USER` / `FLYWAY_PASSWORD` | matching service Flyway role; password secret; no `spring.flyway.url` or alternate datasource URL |
| Both | `FOOTBALL_LOCK_TIMEOUT_MS` | positive ms kept in `connection-init-sql` (default `5000`) |
| Both | `KAFKA_BOOTSTRAP_SERVERS` | non-local external `host:port[,host:port]` brokers |
| Both | `KAFKA_SECURITY_PROTOCOL` | `SASL_SSL` (UAT default) or `SSL`; `PLAINTEXT` rejected |
| Both | `KAFKA_SASL_MECHANISM` | `SCRAM-SHA-256` or `SCRAM-SHA-512` (SASL protocols only) |
| Both | `KAFKA_SASL_JAAS_CONFIG` | secret JAAS config; required for SASL; never logged |
| Both | `KAFKA_ADMIN_AUTO_CREATE` / `KAFKA_TOPICS_AUTO_CREATE` | both `false`; topics pre-created |
| Both | `FOOTBALL_ERROR_TYPE_BASE_URI` | https problem-type base URI (required in `uat`; no hostname default in overlay) |
| Both | Hikari cold-start | `initialization-fail-timeout=90000`, `connection-timeout=30000`, `maximum-pool-size=5`, `minimum-idle=0` |
| Both | Management | exposure `health` only, health `show-details=never`, probes enabled, Springdoc API docs/Swagger disabled |
| Engine | `ENGINE_SCHEDULER_ENABLED` / `ENGINE_RELAY_ENABLED` | both `true` |
| Engine | `ENGINE_REPLICA_ID` | non-blank, not `engine-local` (UAT default `engine-uat-1`) |
| Engine | `ENGINE_MATCH_DURATION_MINUTES` / `ENGINE_FIXTURE_LEAD_MINUTES` | `1..15` each, lead `<=` duration (UAT defaults `5`/`5`) |
| Engine | `ENGINE_ODDS_REFRESH_SECONDS` / `ENGINE_ODDS_VALIDITY_SECONDS` | positive (UAT defaults `10`/`30`) |
| Engine | `ENGINE_SCHEDULER_CLAIM_BATCH_SIZE` | positive (UAT default `5`) |
| Engine | `ENGINE_SNAPSHOT_ENABLED` | `false` (Snapshot API fail-closed off) |
| Sportsbook | `ENGINE_SNAPSHOT_CLIENT_ENABLED` | `false` (client disabled) |
| Sportsbook | `ENGINE_SNAPSHOT_BASE_URL` | **required https URL even while snapshot is off** (no hostname default in overlay) |
| Sportsbook | `ENGINE_SNAPSHOT_READER_TOKEN` | must be empty in UAT (static reader token rejected) |
| Sportsbook | `CASINO_JWT_ISSUER` / `CASINO_JWT_AUDIENCE` | `casino-uat` / `casino-uat-api` (audience env-configurable via `${CASINO_JWT_AUDIENCE:casino-api}`; non-UAT default stays `casino-api`) |
| Sportsbook | `CASINO_JWKS_URI` | https JWKS URL (required; no loopback default) |
| Sportsbook | `CASINO_INTERNAL_BASE_URL` | https casino internal wallet base URL (required) |
| Sportsbook | `FOOTBALL_SERVICE_JWT_KID` | non-blank kid (e.g. `virtual-football-2026-01`) |
| Sportsbook | `FOOTBALL_SERVICE_JWT_PRIVATE_KEY` | secret base64/PEM PKCS#8 RSA private key, >=2048-bit; blank/invalid rejected |
| Sportsbook | `FOOTBALL_WALLET_{WAGER,PAYOUT,REFUND,LOOKUP}_RATE_PER_MINUTE` | `1..480` each (direct budget `480`; UAT guard rejects >480) |
| Sportsbook | `FOOTBALL_WALLET_*` / `football.wallet.game-id` | game id and allowed game ids are `virtual-football` only |
| Sportsbook | `FOOTBALL_FEED_TOPIC` / `FOOTBALL_FEED_DLQ_TOPIC` | `vs.soccer.match-events.v1` / `vs.soccer.sportsbook.dlq.v1` |

## Ops and OQ-FB-01 Numeric Defaults

Slice 1 uses retained history (no automatic purge job); concrete live cadence/grace numbers for
Slice 2 remain deferred (`OQ-FB-01`, `OD-2`). The Slice 1 defaults fix `lock_timeout=5000ms`,
Snapshot reader `120 req/min`, wallet pacing `<= 480 req/min` per operation, topic partitions
`6/3/6`, and retention `7d`. Quarantine replay ops SLA remains `< 20h` with a documented runbook
procedure ([`runbooks/quarantine-replay.md`](runbooks/quarantine-replay.md)) and no Slice 1 replay
HTTP API. The ops runbook SQL preconditions are unchanged (`replay_state='REQUESTED'`); the
in-process replay worker claims requested rows with a fenced lease and clears quarantine only when
no unreplayed buffered rows remain.
