# Configuration Reference (`OQ-FB-01` baseline values)

Configuration is environment-variable driven; defaults in `application*.yml` are safe local
values or fail-closed toggles. Numeric tuning values below are baseline defaults from
`architecture.md` §10 (`OQ-FB-01`) and may be tuned without changing requirements ACs.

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
| `engine.snapshot.rate-limit-per-minute` | `120` | Per-reader default rate limit |
| `engine.snapshot.readers.virtual-football-sportsbook.public-keys` | `${SNAPSHOT_READER_VIRTUAL_FOOTBALL_SPORTSBOOK_PUBLIC_KEYS:}` | Multi-`kid` public key set; no private key on Engine |

## Sportsbook Auth and Wallet Client

| Property | Default | Purpose |
| --- | --- | --- |
| `football.auth.jwks-uri` | `${CASINO_JWKS_URI:http://localhost:8080/.well-known/jwks.json}` | Cached `casino` JWKS (`max-age=300`, `ETag`/`304`) |
| `football.auth.issuer` | `${CASINO_JWT_ISSUER:https://casino.gnovoab.com}` | Required player JWT `iss` |
| `football.auth.audience` | `casino-api` | Required player JWT single-string `aud` |
| `football.wallet.base-url` | `${CASINO_INTERNAL_BASE_URL:http://localhost:8080}` | `casino` internal ADR-006/ADR-007 base URL |
| `football.wallet.game-id` / `allowed-game-ids` | `virtual-football` / `virtual-football` | Literal `gameId` sent on every wallet call |
| `football.wallet.rate-limits.{wager,payout,refund,lookup}-per-minute` | `480` each (`FOOTBALL_WALLET_*_RATE_PER_MINUTE`) | Paced peak = 80% of `casino`'s `600 req/min` per-operation budget (`OQ-FB-10` mirror; keep aligned in deployment) |

## Ops and OQ-FB-01 Numeric Defaults

Slice 1 uses retained history (no automatic purge job) and `30s`/`60s`-style cadence values are
deferred to Slice 2 (`OQ-FB-01`); the scaffold fixes `lock_timeout=5000ms`, Snapshot reader
`120 req/min`, wallet pacing `<= 480 req/min` per operation, topic partitions `6/3/6`, and
retention `7d`. Quarantine replay ops SLA remains `< 20h` with a documented runbook procedure
([`runbooks/quarantine-replay.md`](runbooks/quarantine-replay.md)) and no Slice 1 replay HTTP API.
