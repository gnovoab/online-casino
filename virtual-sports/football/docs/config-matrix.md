# Configuration Binding Matrix — Engine & Sportsbook (`WI-FB-005-PREV-1`, #142)

Property → default → invariant/bounds → binding/startup test mapping for every
`@ConfigurationProperties` record in `engine/backend` and `sportsbook/backend` (see
[`../configuration.md`](../configuration.md) for operational context and [`../architecture.md`](../architecture.md)
for the config invariants).

Tests bind **real Spring properties** through `ApplicationContextRunner` — no property records are
constructed by hand:

- Engine: `engine/backend/src/test/java/com/gnovoab/virtualsports/football/engine/config/EngineConfigurationBindingTest.java`
- Sportsbook: `sportsbook/backend/src/test/java/com/gnovoab/virtualsports/football/sportsbook/config/SportsbookConfigurationBindingTest.java`

Within each module section, test references use `NestedGroup > methodName`; top-level test methods
are referenced as `methodName` (Engine rows map to `EngineConfigurationBindingTest`, Sportsbook
rows map to `SportsbookConfigurationBindingTest`). Every rejection test asserts that invalid bound
properties **fail application context startup** (context refresh failure whose cause chain
contains the invariant's rejection).

## Non-vacuous mutation proof

Each invariant check below was removed in a temporary local production-code mutation in the slice
worktree, the mapped binding/startup test was run, the failing test was recorded, and the mutation
was reverted before committing (no mutation is committed). Summary: 24/24 Engine mutations and
58/58 Sportsbook mutations were killed by the mapped tests; the exact failing-test evidence is
recorded in the slice PR body (linked to board `#142`).

## Engine (`engine/backend`)

Binding setup: `EngineConfigurationBindingTest.EngineBindings` enables
`LeagueProperties`, `SchedulerProperties`, `OutboxRelayProperties`, `ErrorProperties`, and
`SnapshotProperties`. Startup tests add `SnapshotSecurityConfig` + `Clock`.

### `engine.league` — `LeagueProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `engine.league.code` | `virtual-league-s1` | Regex `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$` | `LeagueConfig > leagueCodeRejectsInvalidPattern` |
| `engine.league.name` | `Virtual Soccer League — Slice 1` | Non-blank, length ≤ 128 | `LeagueConfig > leagueNameRejectsBlankOrOverlong` |
| `engine.league.season` | `2026` | Non-blank, length ≤ 64 | `LeagueConfig > leagueSeasonRejectsBlankOrOverlong` |
| all above | defaults | Valid identifiers bind and preserve values | `LeagueConfig > validLeagueBinds`, `Defaults > defaultsBindDocumentedValues` |

### `engine.scheduler` — `SchedulerProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `engine.scheduler.enabled` | `false` | Toggle only (no validation) | `Defaults > defaultsBindDocumentedValues` |
| `engine.scheduler.replica-id` | `engine-local` | Non-blank, length 1..128 | `SchedulerConfig > replicaIdRejectsBlankOrOverlong` |
| `engine.scheduler.match-duration-minutes` | `90` | Positive (`> 0`) | `SchedulerConfig > matchDurationMustBePositive` |
| `engine.scheduler.fixture-lead-minutes` | `90` | Positive and `<= match-duration-minutes` (cross-field; equal accepted) | `SchedulerConfig > fixtureLeadMustNotExceedMatchDuration` |
| `engine.scheduler.lease-ttl-seconds` | `30` | Positive | `SchedulerConfig > leaseTtlMustBePositive` |
| `engine.scheduler.odds-refresh-seconds` | `30` | Positive | `SchedulerConfig > oddsRefreshMustBePositive` |
| `engine.scheduler.odds-validity-seconds` | `60` | Positive | `SchedulerConfig > oddsValidityMustBePositive` |
| `engine.scheduler.claim-batch-size` | `10` | 1..100 | `SchedulerConfig > claimBatchSizeBounds` |
| `engine.scheduler.poll-interval-ms` | `1000` | 1..10000 | `SchedulerConfig > pollIntervalBounds` |

### `engine.relay` — `OutboxRelayProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `engine.relay.enabled` | `false` | Toggle only (no validation) | `Defaults > defaultsBindDocumentedValues` |
| `engine.relay.batch-size` | `100` | 1..1000 | `RelayConfig > batchSizeBounds` |
| `engine.relay.ack-timeout-ms` | `10000` | Positive | `RelayConfig > ackTimeoutMustBePositive` |
| `engine.relay.retry-initial-delay-ms` | `1000` | Positive and `<= retry-max-delay-ms` | `RelayConfig > retryDelaysOrderedAndCapped` |
| `engine.relay.retry-max-delay-ms` | `30000` | `>= retry-initial-delay-ms` and ≤ 300000 (cross-field/cap) | `RelayConfig > retryDelaysOrderedAndCapped` |
| `engine.relay.poll-interval-ms` | `1000`† | Not bound to `OutboxRelayProperties` (read via `@Scheduled` placeholder in `KafkaOutboxRelayRunner`); no record invariant | Out of scope (no record invariant to bind) |

† Documented operational value; evaluated by `@Scheduled(fixedDelayString = "${engine.relay.poll-interval-ms:1000}")`.

### `engine.snapshot` — `SnapshotProperties` (+ reader key startup validation)

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `engine.snapshot.enabled` | `false` | Fail-closed toggle; when enabled reader keys must be valid (see startup rows) | `FailFastStartup > snapshotDisabledWithoutReadersStarts`, `snapshotEnabledWithValidKeyStarts` |
| `engine.snapshot.audience` | `virtual-football-engine-snapshot` | Non-blank | `SnapshotConfig > audienceMustNotBeBlank` |
| `engine.snapshot.max-token-ttl-seconds` | `60` | 1..300 | `SnapshotConfig > maxTokenTtlBounds` |
| `engine.snapshot.rate-limit-per-minute` | `120` | `>= 1` | `SnapshotConfig > rateLimitMustBeAtLeastOne` |
| `engine.snapshot.clock-skew-seconds` | `0` | 0..30 | `SnapshotConfig > clockSkewBounds` |
| `engine.snapshot.readers.<id>.enabled` | `true` | Optional map entry; implicit `@DefaultValue("true")` verified when only `public-keys` is configured | `SnapshotConfig > readersBindFromProperties` |
| `engine.snapshot.readers.<id>.public-keys` | `""` | Optional map entry; binds JSON string, default empty | `SnapshotConfig > readersBindFromProperties` |

Fail-fast startup invariants (`SnapshotSecurityConfig` → `SnapshotReaderVerifier` →
`SnapshotReaderKeyLoader`):

| Condition | Invariant | Test |
| --- | --- | --- |
| `engine.snapshot.enabled=true` with no configured readers | Context refresh fails (`engine.snapshot.readers must be configured when enabled`) | `FailFastStartup > snapshotEnabledWithoutReadersFailsStartup` |
| Enabled reader with empty `public-keys` | Context refresh fails (`has no configured public keys`) | `FailFastStartup > snapshotEnabledWithEnabledReaderWithoutKeysFailsStartup` |
| Reader `public-keys` contains private-key material | Context refresh fails (`public keys only`) | `FailFastStartup > snapshotEnabledWithPrivateKeyMaterialFailsStartup` |
| Enabled reader with valid ≥2048-bit RSA PEM SPKI JSON map | Context starts (verifier bean created) | `FailFastStartup > snapshotEnabledWithValidKeyStarts` |

### `football.errors` — `ErrorProperties`

| Property | Default | Invariant / normalization | Test |
| --- | --- | --- | --- |
| `football.errors.problem-type-base-uri` | `https://engine.gnovoab.com/errors` | Blank/whitespace falls back to default; single trailing `/` trimmed | `ErrorConfig > errorBaseUriNormalizesBoundValues` |

### Engine startup failure surfaced from binding

| Condition | Invariant | Test |
| --- | --- | --- |
| Invalid bound property (e.g. `engine.scheduler.poll-interval-ms=0`) | Context refresh aborts with root `IllegalArgumentException` and invariant message | `invalidBindingAbortsContextRefresh` |

## Sportsbook (`sportsbook/backend`)

Binding setup: `SportsbookConfigurationBindingTest.SportsbookBindings` enables `AuthProperties`,
`FeedProperties`, `RateLimitProperties`, `SettlementProperties`, and `WalletProperties`. Startup
tests wire the real config classes (`AuthConfig`, `ReadModelConfig`, `WalletClientConfig`) with
minimal `Clock`/`JsonMapper`/`MeterRegistry`/`Sleeper` test beans.

### `football.auth` — `AuthProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `football.auth.jwks-uri` | `http://localhost:8080/.well-known/jwks.json` | Absolute URI; plain `http` rejected outside `dev` unless `football.security.allow-insecure-http=true` | `AuthBinding > jwksUriMustBeAbsolute`, `FailFastStartup > plainHttpJwksUrlOutsideDevRejectsStartup` |
| `football.auth.issuer` | `https://casino.gnovoab.com` | Non-blank | `AuthBinding > issuerMustNotBeBlank` |
| `football.auth.audience` | `casino-api` (`CASINO_JWT_AUDIENCE`) | Non-blank | `AuthBinding > audienceMustNotBeBlank`; `LocalBaseConfigTest > audienceDefaultsToCasinoApi`, `audienceEnvOverridesBaseConfig` |
| `football.auth.connect-timeout` | `1s` | Positive | `AuthBinding > durationFieldsMustBePositive` |
| `football.auth.read-timeout` | `2s` | Positive | `AuthBinding > durationFieldsMustBePositive` |
| `football.auth.jwks-max-age` | `300s` | Positive | `AuthBinding > durationFieldsMustBePositive` |
| `football.auth.unknown-kid-refresh-interval` | `30s` | Positive | `AuthBinding > durationFieldsMustBePositive` |
| `football.auth.max-token-bytes` | `4096` | 256..65536 | `AuthBinding > maxTokenBytesBounds` |
| `football.auth.clock-skew` | `0s` | `>= 0` (not negative) | `AuthBinding > clockSkewMustNotBeNegative` |

### `football.feed` — `FeedProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `football.feed.topic` | `vs.soccer.match-events.v1` | Non-blank | `FeedConfig > topicNamesMustNotBeBlank` |
| `football.feed.dlq-topic` | `vs.soccer.sportsbook.dlq.v1` | Non-blank | `FeedConfig > topicNamesMustNotBeBlank` |
| `football.feed.consumer-auto-startup` | `true` | Toggle only (no validation) | `Defaults > defaultsBindDocumentedValues` |
| `football.feed.dlq-relay-batch-size` | `50` | `>= 1` | `FeedConfig > batchSizesMustBePositive` |
| `football.feed.dlq-relay-poll-interval-ms` | `1000` | `>= 1` | `FeedConfig > pollIntervalsMustBePositive` |
| `football.feed.replay-poll-interval-ms` | `2000` | `>= 1` | `FeedConfig > pollIntervalsMustBePositive` |
| `football.feed.replay-batch-size` | `10` | `>= 1` | `FeedConfig > batchSizesMustBePositive` |
| `football.feed.replay-lease-ttl` | `60s` | Positive | `FeedConfig > replayLeaseTtlMustBePositive` |
| `football.feed.snapshot-base-url` | `http://localhost:8081` | Absolute URI; plain `http` rejected outside `dev` unless opted in | `FeedConfig > snapshotBaseUrlMustBeAbsolute`, `FailFastStartup > plainHttpSnapshotBaseUrlOutsideDevRejectsStartup` |
| `football.feed.snapshot-enabled` | `false` | Toggle only (no validation) | `FeedConfig > snapshotBearerTokenBinds` |
| `football.feed.snapshot-bearer-token` | `""` | Optional; null-tolerant accessor returns empty | `FeedConfig > snapshotBearerTokenBinds`, `Defaults > defaultsBindDocumentedValues` |

### `football.rate-limits` — `RateLimitProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `football.rate-limits.placement-per-minute` | `30` | 1..60000 | `RateLimitConfig > placementBounds` |
| `football.rate-limits.reads-per-minute` | `120` | 1..60000 | `RateLimitConfig > readsBounds` |

### `football.settlement` — `SettlementProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `football.settlement.batch-size` | `20` | 1..1000 | `SettlementConfig > batchSizeBounds` |
| `football.settlement.worker-concurrency` | `4` | 1..64 | `SettlementConfig > workerConcurrencyBounds` |
| `football.settlement.lease-ttl` | `60s` | Positive | `SettlementConfig > leaseTtlAndPollIntervalMustBePositive` |
| `football.settlement.poll-interval-ms` | `1000` | `>= 1` | `SettlementConfig > leaseTtlAndPollIntervalMustBePositive` |
| `football.settlement.retry-base-backoff` | `5s` | Positive | `SettlementConfig > retryBaseBackoffMustBePositive` |
| `football.settlement.retry-max-backoff` | `900s` | Positive and `>= retry-base-backoff` (cross-field) | `SettlementConfig > retryMaxBackoffMustBePositiveAndOrdered` |
| `football.settlement.warn-after` | `1h` | Positive | `SettlementConfig > warnAndHaltMustBePositive` |
| `football.settlement.halt-before` | `20h` | Positive and strictly `> warn-after` (cross-field; equal rejected) | `SettlementConfig > warnAndHaltMustBePositive`, `haltBeforeMustExceedWarnAfter` |
| `football.settlement.reconcile-backoff` | `30s,1m,2m,5m,15m` | Non-empty list, each entry positive | `SettlementConfig > reconcileBackoffBindsAndValidates` |
| `football.settlement.reconcile-lease-ttl` | `60s` | Positive | `SettlementConfig > reconcileLeaseAndBatchBounds` |
| `football.settlement.reconcile-batch-size` | `20` | 1..1000 | `SettlementConfig > reconcileLeaseAndBatchBounds` |

### `football.wallet` — `WalletProperties`

| Property | Default | Invariant / bounds | Test |
| --- | --- | --- | --- |
| `football.wallet.base-url` | `http://localhost:8080` | Absolute URI; plain `http` rejected outside `dev` unless `football.security.allow-insecure-http=true` | `WalletConfig > baseUrlMustBeAbsolute`, `FailFastStartup > plainHttpWalletUrlOutsideDevRejectsStartup` |
| `football.wallet.game-id` | `virtual-football` | Must equal literal `virtual-football` | `WalletConfig > gameIdMustBeVirtualFootball` |
| `football.wallet.allowed-game-ids` | `virtual-football` | List must contain `game-id` (`virtual-football`) | `WalletConfig > allowedGameIdsMustContainGameId` |
| `football.wallet.rate-limits.wager-per-minute` | `480` | 1..600 | `WalletConfig > wagerRateLimitBounds` |
| `football.wallet.rate-limits.payout-per-minute` | `480` | 1..600 | `WalletConfig > payoutRateLimitBounds` |
| `football.wallet.rate-limits.refund-per-minute` | `480` | 1..600 | `WalletConfig > refundRateLimitBounds` |
| `football.wallet.rate-limits.lookup-per-minute` | `480` | 1..600 | `WalletConfig > lookupRateLimitBounds` |
| `football.wallet.timeouts.connect` | `1s` | Positive | `WalletConfig > timeoutsMustBePositive` |
| `football.wallet.timeouts.wager-read` | `3s` | Positive | `WalletConfig > timeoutsMustBePositive` |
| `football.wallet.timeouts.async-read` | `6s` | Positive | `WalletConfig > timeoutsMustBePositive` |
| `football.wallet.retry.max-attempts` | `4` | 1..6 | `WalletConfig > retryMaxAttemptsBounds` |
| `football.wallet.retry.base-backoff` | `200ms` | Positive | `WalletConfig > retryBackoffsPositiveAndOrdered` |
| `football.wallet.retry.max-backoff` | `2s` | Positive and `>= base-backoff` (cross-field) | `WalletConfig > retryBackoffsPositiveAndOrdered` |
| `football.wallet.concurrency.max-concurrent-calls` | `4` | 1..64 | `WalletConfig > concurrencyBounds` |
| `football.wallet.in-flight-grace` | `60s` | Positive and **strictly greater** than `maxAttempts × (connect + wager-read) + (maxAttempts − 1) × max-backoff + 5s` (casino `lock_timeout`); default minimum 27s | `WalletConfig > graceAndFinalizeWindowMustBePositive`, `inFlightGraceCrossFieldInvariant`, `inFlightGraceTracksNestedBoundValues`, `FailFastStartup > invalidWalletBindingAbortsStartup` |
| `football.wallet.finalize-window` | `10m` | Positive | `WalletConfig > graceAndFinalizeWindowMustBePositive` |
| `football.wallet.service-jwt.issuer` | `virtual-football` | Must equal `virtual-football` | `WalletConfig > serviceJwtFixedClaimsValidated` |
| `football.wallet.service-jwt.subject` | `virtual-football` | Must equal `virtual-football` | `WalletConfig > serviceJwtFixedClaimsValidated` |
| `football.wallet.service-jwt.audience` | `casino-wallet-internal` | Must equal `casino-wallet-internal` | `WalletConfig > serviceJwtFixedClaimsValidated` |
| `football.wallet.service-jwt.kid` | `virtual-football-2026-01` | Non-blank | `WalletConfig > serviceJwtFixedClaimsValidated` |
| `football.wallet.service-jwt.private-key` | `""` | Blank fails startup outside `dev`; invalid key material fails startup; in `dev` blank uses ephemeral key | `FailFastStartup > blankPrivateKeyOutsideDevRejectsStartup`, `blankPrivateKeyInDevStarts`, `invalidPrivateKeyRejectsStartup`, `validKeyAndHttpsUrlStarts` |
| `football.wallet.service-jwt.ttl` | `60s` | 1..300s | `WalletConfig > serviceJwtTtlBounds` |

### Sportsbook fail-fast startup

| Condition | Invariant | Test |
| --- | --- | --- |
| Blank `football.wallet.service-jwt.private-key` without `dev` profile | Context refresh fails (`must be configured outside dev`) | `FailFastStartup > blankPrivateKeyOutsideDevRejectsStartup` |
| Blank private key with `dev` profile | Context starts (ephemeral key) | `FailFastStartup > blankPrivateKeyInDevStarts` |
| Invalid private key material | Context refresh fails (`Service JWT private key is not valid base64`) | `FailFastStartup > invalidPrivateKeyRejectsStartup` |
| Valid key + `https` wallet URL | Context starts | `FailFastStartup > validKeyAndHttpsUrlStarts` |
| Plain `http` outbound URLs outside `dev` (`wallet.base-url`, `auth.jwks-uri`, `feed.snapshot-base-url`) | Context refresh fails with `must use https outside dev`, unless `football.security.allow-insecure-http=true` or `dev` profile | `FailFastStartup > plainHttpWalletUrlOutsideDevRejectsStartup`, `plainHttpJwksUrlOutsideDevRejectsStartup`, `plainHttpSnapshotBaseUrlOutsideDevRejectsStartup` |

## Properties without record invariants (documented for completeness)

These configuration keys are consumed via `@Value` or are plain toggles and have no
`@ConfigurationProperties` binding invariant in Slice 1:

- `football.kafka.match-events.{partitions,retention-ms}`, `football.kafka.control.partitions`
  (Engine `KafkaTopicConfig` `@Value`), `football.kafka.dlq.{partitions,retention-ms}`
  (Sportsbook `KafkaTopicConfig` `@Value`), `football.kafka.topics.auto-create`.
- `spring.kafka.properties.security.protocol` (base `application.yml`, default `PLAINTEXT` via
  `KAFKA_SECURITY_PROTOCOL`, applied to admin/producer/consumer clients) and
  `football.auth.audience` (`CASINO_JWT_AUDIENCE`, default `casino-api`) — local-first base-config
  plumbing (board `#441`) tested by each module's `LocalBaseConfigTest`.
- `engine.relay.poll-interval-ms` (`@Scheduled` placeholder, see Engine relay table).
- `football.workers.enabled`, `football.workers.scheduling-enabled` (worker scheduling switches).
- `football.security.allow-insecure-http` (outbound HTTP opt-in; its fail-fast rejection is covered
  in the startup tests above).
- Sportsbook `football.errors.problem-type-base-uri` (`RuntimeHints`/`@Value` in
  `GlobalExceptionHandler`).

## Overlap disposition with board `#140` item 7 (`SchedulerProperties` duration validation)

The Engine scheduler duration properties (`match-duration-minutes`, `lease-ttl-seconds`,
`odds-refresh-seconds`, `odds-validity-seconds`, and `fixture-lead-minutes`) are exercised here
through real binding to prove the **existing** positive-only / cross-field invariants. No new range
validation or production behaviour change is introduced by `#142`; any additional range policy
decided under `#140` item 7 remains with `#140` and would simply add cases to the existing mapped
tests.

## Related existing coverage (not duplicated)

- `#131` QA verification matrix (`../qa-verification-matrix.md`) owns end-to-end acceptance
  evidence across `REQ-FB-001`–`REQ-FB-032`.
- `#132` security review owns the threat-model/security findings report.
- Existing direct-construction unit tests (`PropertiesAndHelpersTest`, `ConfigPropertiesTest`,
  `ConfigBeansTest`, `SnapshotReaderKeyLoaderTest`) remain for null/defensive and bean-wiring edge
  coverage; these binding tests intentionally use real Spring binding/startup instead of hand-built
  property objects.
- **Engine `SnapshotReaderKeyLoader` rejection conditions** (existing `SnapshotReaderKeyLoaderTest`
  coverage, not duplicated by the binding tests):
  - Valid multi-`kid` PEM public key map loads → `SnapshotReaderKeyLoaderTest > loadsValidKeyMap`.
  - `engine.snapshot.enabled=false` skips reader key requirements → `disabledSnapshotSkipsValidation`.
  - Enabled snapshot with no readers, blank reader id, empty/malformed `public-keys` JSON, non-object
    or empty JSON, non-string value, private-key PEM, non-PEM value, invalid base64/DER, or invalid
    key material → `rejectsInvalidConfiguration`.
  - RSA key shorter than 2048 bits rejected → `rejectsWeakRsaKey`.
  - Disabled reader with invalid key material still fails fast → `disabledReaderWithKeysStillValidated`.
- **Sportsbook outbound HTTPS policy** (existing `OutboundHttpSecurityTest` coverage, not duplicated
  by the binding tests):
  - The `dev`-profile bypass of `OutboundHttpSecurity.requireHttps` (plain `http` allowed under
    active `dev` profile) and the `football.security.allow-insecure-http=true` opt-in branch →
    `OutboundHttpSecurityTest > requiresHttpsOutsideDevUnlessExplicitlyAllowed` (also referenced in
    `ConfigBeansTest`); redirect-free request factory → `requestFactoryNeverFollowsRedirects`.
