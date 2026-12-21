package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.http.ServiceJwtMinter;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience.Sleeper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real Spring {@code @ConfigurationProperties} binding tests for Sportsbook config invariants
 * (WI-FB-005 prevention #142). Property records are bound from Spring environment properties —
 * never constructed directly — so removing or weakening an invariant in production code breaks
 * these tests (mutation-proved, see docs/config-matrix.md).
 */
@DisplayName("Sportsbook @ConfigurationProperties binding & invariants")
class SportsbookConfigurationBindingTest {

  private static final String VALID_PRIVATE_KEY =
      java.util.Base64.getEncoder().encodeToString(TestKeys.rsa().getPrivate().getEncoded());

  private static ApplicationContextRunner runner() {
    return new ApplicationContextRunner().withUserConfiguration(SportsbookBindings.class);
  }

  private static ApplicationContextRunner walletStartupRunner() {
    return new ApplicationContextRunner()
        .withUserConfiguration(WalletStartupConfig.class, WalletClientConfig.class);
  }

  private static ApplicationContextRunner authStartupRunner() {
    return new ApplicationContextRunner()
        .withUserConfiguration(AuthStartupConfig.class, AuthConfig.class);
  }

  private static ApplicationContextRunner readModelStartupRunner() {
    return new ApplicationContextRunner()
        .withUserConfiguration(ReadModelStartupConfig.class, ReadModelConfig.class);
  }

  private static void assertFailureContains(
      Throwable failure, Class<? extends Throwable> type, String expectedMessage) {
    Throwable current = failure;
    while (current != null) {
      if (type.isInstance(current)
          && current.getMessage() != null
          && current.getMessage().contains(expectedMessage)) {
        return;
      }
      current = current.getCause() == current ? null : current.getCause();
    }
    StringBuilder chain = new StringBuilder();
    Throwable trace = failure;
    while (trace != null) {
      chain.append("\n - ").append(trace.getClass().getName()).append(": ");
      chain.append(trace.getMessage());
      trace = trace.getCause() == trace ? null : trace.getCause();
    }
    throw new AssertionError(
        "Startup failure chain does not contain "
            + type.getSimpleName()
            + " with message containing: "
            + expectedMessage
            + "; actual chain:"
            + chain,
        failure);
  }

  private static void assertRejected(String expectedMessage, String... properties) {
    runner()
        .withPropertyValues(properties)
        .run(context -> {
          assertThat(context).hasFailed();
          assertFailureContains(
              Objects.requireNonNull(context.getStartupFailure()),
              IllegalArgumentException.class,
              expectedMessage);
        });
  }

  private static void assertRejectedWithCause(
      ApplicationContextRunner runner,
      Class<? extends Throwable> causeType,
      String expectedMessage,
      String... properties) {
    runner
        .withPropertyValues(properties)
        .run(context -> {
          assertThat(context).hasFailed();
          assertFailureContains(
              Objects.requireNonNull(context.getStartupFailure()), causeType, expectedMessage);
        });
  }

  @TestConfiguration(proxyBeanMethods = false)
  @EnableConfigurationProperties({
    AuthProperties.class,
    FeedProperties.class,
    RateLimitProperties.class,
    SettlementProperties.class,
    WalletProperties.class
  })
  static class SportsbookBindings {}

  @TestConfiguration(proxyBeanMethods = false)
  @EnableConfigurationProperties(AuthProperties.class)
  static class AuthStartupConfig {
    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  @EnableConfigurationProperties(FeedProperties.class)
  static class ReadModelStartupConfig {
    @Bean
    Sleeper sleeper() {
      return Sleeper.noOp();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  @EnableConfigurationProperties(WalletProperties.class)
  static class WalletStartupConfig {
    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }

    @Bean
    JsonMapper jsonMapper() {
      return JsonMapper.builder().build();
    }

    @Bean
    MeterRegistry meterRegistry() {
      return new SimpleMeterRegistry();
    }
  }

  @Nested
  @DisplayName("Defaults bound from @DefaultValue")
  class Defaults {

    @Test
    @DisplayName("all Sportsbook config properties bind documented defaults")
    void defaultsBindDocumentedValues() {
      runner()
          .run(context -> {
            assertThat(context).hasNotFailed();

            AuthProperties auth = context.getBean(AuthProperties.class);
            assertThat(auth.jwksUri().toString())
                .isEqualTo("http://localhost:8080/.well-known/jwks.json");
            assertThat(auth.issuer()).isEqualTo("https://casino.gnovoab.com");
            assertThat(auth.audience()).isEqualTo("casino-api");
            assertThat(auth.connectTimeout()).isEqualTo(Duration.ofSeconds(1));
            assertThat(auth.readTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(auth.jwksMaxAge()).isEqualTo(Duration.ofMinutes(5));
            assertThat(auth.unknownKidRefreshInterval()).isEqualTo(Duration.ofSeconds(30));
            assertThat(auth.maxTokenBytes()).isEqualTo(4096);
            assertThat(auth.clockSkew()).isZero();

            FeedProperties feed = context.getBean(FeedProperties.class);
            assertThat(feed.topic()).isEqualTo("vs.soccer.match-events.v1");
            assertThat(feed.dlqTopic()).isEqualTo("vs.soccer.sportsbook.dlq.v1");
            assertThat(feed.consumerAutoStartup()).isTrue();
            assertThat(feed.dlqRelayBatchSize()).isEqualTo(50);
            assertThat(feed.dlqRelayPollIntervalMs()).isEqualTo(1000);
            assertThat(feed.replayPollIntervalMs()).isEqualTo(2000);
            assertThat(feed.replayBatchSize()).isEqualTo(10);
            assertThat(feed.replayLeaseTtl()).isEqualTo(Duration.ofSeconds(60));
            assertThat(feed.snapshotBaseUrl().toString()).isEqualTo("http://localhost:8081");
            assertThat(feed.snapshotEnabled()).isFalse();
            assertThat(feed.snapshotBearerToken()).isEmpty();

            RateLimitProperties rateLimits = context.getBean(RateLimitProperties.class);
            assertThat(rateLimits.placementPerMinute()).isEqualTo(30);
            assertThat(rateLimits.readsPerMinute()).isEqualTo(120);

            SettlementProperties settlement = context.getBean(SettlementProperties.class);
            assertThat(settlement.batchSize()).isEqualTo(20);
            assertThat(settlement.workerConcurrency()).isEqualTo(4);
            assertThat(settlement.leaseTtl()).isEqualTo(Duration.ofSeconds(60));
            assertThat(settlement.pollIntervalMs()).isEqualTo(1000);
            assertThat(settlement.retryBaseBackoff()).isEqualTo(Duration.ofSeconds(5));
            assertThat(settlement.retryMaxBackoff()).isEqualTo(Duration.ofMinutes(15));
            assertThat(settlement.warnAfter()).isEqualTo(Duration.ofHours(1));
            assertThat(settlement.haltBefore()).isEqualTo(Duration.ofHours(20));
            assertThat(settlement.reconcileBackoff())
                .containsExactly(
                    Duration.ofSeconds(30),
                    Duration.ofMinutes(1),
                    Duration.ofMinutes(2),
                    Duration.ofMinutes(5),
                    Duration.ofMinutes(15));
            assertThat(settlement.reconcileLeaseTtl()).isEqualTo(Duration.ofSeconds(60));
            assertThat(settlement.reconcileBatchSize()).isEqualTo(20);

            WalletProperties wallet = context.getBean(WalletProperties.class);
            assertThat(wallet.baseUrl().toString()).isEqualTo("http://localhost:8080");
            assertThat(wallet.gameId()).isEqualTo("virtual-football");
            assertThat(wallet.allowedGameIds()).containsExactly("virtual-football");
            assertThat(wallet.rateLimits().wagerPerMinute()).isEqualTo(480);
            assertThat(wallet.rateLimits().payoutPerMinute()).isEqualTo(480);
            assertThat(wallet.rateLimits().refundPerMinute()).isEqualTo(480);
            assertThat(wallet.rateLimits().lookupPerMinute()).isEqualTo(480);
            assertThat(wallet.timeouts().connect()).isEqualTo(Duration.ofSeconds(1));
            assertThat(wallet.timeouts().wagerRead()).isEqualTo(Duration.ofSeconds(3));
            assertThat(wallet.timeouts().asyncRead()).isEqualTo(Duration.ofSeconds(6));
            assertThat(wallet.retry().maxAttempts()).isEqualTo(4);
            assertThat(wallet.retry().baseBackoff()).isEqualTo(Duration.ofMillis(200));
            assertThat(wallet.retry().maxBackoff()).isEqualTo(Duration.ofSeconds(2));
            assertThat(wallet.concurrency().maxConcurrentCalls()).isEqualTo(4);
            assertThat(wallet.inFlightGrace()).isEqualTo(Duration.ofSeconds(60));
            assertThat(wallet.finalizeWindow()).isEqualTo(Duration.ofMinutes(10));
            assertThat(wallet.serviceJwt().issuer()).isEqualTo("virtual-football");
            assertThat(wallet.serviceJwt().subject()).isEqualTo("virtual-football");
            assertThat(wallet.serviceJwt().audience()).isEqualTo("casino-wallet-internal");
            assertThat(wallet.serviceJwt().kid()).isEqualTo("virtual-football-2026-01");
            assertThat(wallet.serviceJwt().privateKey()).isEmpty();
            assertThat(wallet.serviceJwt().ttl()).isEqualTo(Duration.ofSeconds(60));
          });
    }

    @Test
    @DisplayName("partially configured wallet binds nested defaults through real binding")
    void partialWalletBindsNestedDefaults() {
      runner()
          .withPropertyValues("football.wallet.base-url=https://casino.internal.example")
          .run(context -> {
            assertThat(context).hasNotFailed();
            WalletProperties wallet = context.getBean(WalletProperties.class);
            assertThat(wallet.baseUrl().toString()).isEqualTo("https://casino.internal.example");
            assertThat(wallet.rateLimits().lookupPerMinute()).isEqualTo(480);
            assertThat(wallet.timeouts().asyncRead()).isEqualTo(Duration.ofSeconds(6));
            assertThat(wallet.retry().maxAttempts()).isEqualTo(4);
            assertThat(wallet.concurrency().maxConcurrentCalls()).isEqualTo(4);
            assertThat(wallet.serviceJwt().kid()).isEqualTo("virtual-football-2026-01");
          });
    }
  }

  @Nested
  @DisplayName("Sportsbook auth properties")
  class AuthBinding {

    @Test
    @DisplayName("football.auth.jwks-uri must be an absolute URI")
    void jwksUriMustBeAbsolute() {
      assertRejected(
          "football.auth.jwks-uri must be an absolute URI", "football.auth.jwks-uri=/relative");
    }

    @Test
    @DisplayName("football.auth.issuer must not be blank")
    void issuerMustNotBeBlank() {
      assertRejected("football.auth.issuer must not be blank", "football.auth.issuer=   ");
    }

    @Test
    @DisplayName("football.auth.audience must not be blank")
    void audienceMustNotBeBlank() {
      assertRejected("football.auth.audience must not be blank", "football.auth.audience=");
    }

    @Test
    @DisplayName("football.auth duration fields must be positive")
    void durationFieldsMustBePositive() {
      assertRejected(
          "football.auth.connect-timeout must be positive", "football.auth.connect-timeout=0s");
      assertRejected(
          "football.auth.read-timeout must be positive", "football.auth.read-timeout=0s");
      assertRejected(
          "football.auth.jwks-max-age must be positive", "football.auth.jwks-max-age=0s");
      assertRejected(
          "football.auth.unknown-kid-refresh-interval must be positive",
          "football.auth.unknown-kid-refresh-interval=0s");
      runner()
          .withPropertyValues(
              "football.auth.connect-timeout=250ms",
              "football.auth.read-timeout=1s",
              "football.auth.jwks-max-age=1s",
              "football.auth.unknown-kid-refresh-interval=250ms")
          .run(context -> {
            assertThat(context).hasNotFailed();
            AuthProperties auth = context.getBean(AuthProperties.class);
            assertThat(auth.connectTimeout()).isEqualTo(Duration.ofMillis(250));
            assertThat(auth.unknownKidRefreshInterval()).isEqualTo(Duration.ofMillis(250));
          });
    }

    @Test
    @DisplayName("football.auth.max-token-bytes must be within 256..65536")
    void maxTokenBytesBounds() {
      assertRejected(
          "football.auth.max-token-bytes is out of range", "football.auth.max-token-bytes=255");
      assertRejected(
          "football.auth.max-token-bytes is out of range", "football.auth.max-token-bytes=65537");
      runner()
          .withPropertyValues("football.auth.max-token-bytes=256")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AuthProperties.class).maxTokenBytes()).isEqualTo(256);
          });
      runner()
          .withPropertyValues("football.auth.max-token-bytes=65536")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AuthProperties.class).maxTokenBytes()).isEqualTo(65536);
          });
    }

    @Test
    @DisplayName("football.auth.clock-skew must not be negative")
    void clockSkewMustNotBeNegative() {
      assertRejected(
          "football.auth.clock-skew must not be negative", "football.auth.clock-skew=-1s");
      runner()
          .withPropertyValues("football.auth.clock-skew=0s")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AuthProperties.class).clockSkew()).isZero();
          });
    }
  }

  @Nested
  @DisplayName("Sportsbook feed properties")
  class FeedConfig {

    @Test
    @DisplayName("football.feed topic names must not be blank")
    void topicNamesMustNotBeBlank() {
      assertRejected("football.feed topic names must not be blank", "football.feed.topic=   ");
      assertRejected("football.feed topic names must not be blank", "football.feed.dlq-topic=   ");
    }

    @Test
    @DisplayName("football.feed batch sizes must be positive")
    void batchSizesMustBePositive() {
      assertRejected(
          "football.feed batch sizes must be positive", "football.feed.dlq-relay-batch-size=0");
      assertRejected(
          "football.feed batch sizes must be positive", "football.feed.replay-batch-size=0");
      runner()
          .withPropertyValues(
              "football.feed.dlq-relay-batch-size=1", "football.feed.replay-batch-size=1")
          .run(context -> {
            assertThat(context).hasNotFailed();
            FeedProperties feed = context.getBean(FeedProperties.class);
            assertThat(feed.dlqRelayBatchSize()).isEqualTo(1);
            assertThat(feed.replayBatchSize()).isEqualTo(1);
          });
    }

    @Test
    @DisplayName("football.feed poll intervals must be positive")
    void pollIntervalsMustBePositive() {
      assertRejected(
          "football.feed poll intervals must be positive",
          "football.feed.dlq-relay-poll-interval-ms=0");
      assertRejected(
          "football.feed poll intervals must be positive",
          "football.feed.replay-poll-interval-ms=0");
      runner()
          .withPropertyValues(
              "football.feed.dlq-relay-poll-interval-ms=1",
              "football.feed.replay-poll-interval-ms=1")
          .run(context -> {
            assertThat(context).hasNotFailed();
            FeedProperties feed = context.getBean(FeedProperties.class);
            assertThat(feed.dlqRelayPollIntervalMs()).isEqualTo(1);
            assertThat(feed.replayPollIntervalMs()).isEqualTo(1);
          });
    }

    @Test
    @DisplayName("football.feed.replay-lease-ttl must be positive")
    void replayLeaseTtlMustBePositive() {
      assertRejected(
          "football.feed.replay-lease-ttl must be positive", "football.feed.replay-lease-ttl=0s");
    }

    @Test
    @DisplayName("football.feed.snapshot-base-url must be absolute")
    void snapshotBaseUrlMustBeAbsolute() {
      assertRejected(
          "football.feed.snapshot-base-url must be absolute",
          "football.feed.snapshot-base-url=/relative");
    }

    @Test
    @DisplayName("football.feed snapshot bearer token binds optional value safely")
    void snapshotBearerTokenBinds() {
      runner()
          .withPropertyValues(
              "football.feed.snapshot-enabled=true",
              "football.feed.snapshot-bearer-token=reader-token")
          .run(context -> {
            assertThat(context).hasNotFailed();
            FeedProperties feed = context.getBean(FeedProperties.class);
            assertThat(feed.snapshotEnabled()).isTrue();
            assertThat(feed.snapshotBearerToken()).isEqualTo("reader-token");
          });
    }
  }

  @Nested
  @DisplayName("Sportsbook rate-limit properties")
  class RateLimitConfig {

    @Test
    @DisplayName("football.rate-limits.placement-per-minute must be within 1..60000")
    void placementBounds() {
      assertRejected(
          "football.rate-limits.placement-per-minute is out of range",
          "football.rate-limits.placement-per-minute=0");
      assertRejected(
          "football.rate-limits.placement-per-minute is out of range",
          "football.rate-limits.placement-per-minute=60001");
      runner()
          .withPropertyValues("football.rate-limits.placement-per-minute=60000")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RateLimitProperties.class).placementPerMinute())
                .isEqualTo(60000);
          });
    }

    @Test
    @DisplayName("football.rate-limits.reads-per-minute must be within 1..60000")
    void readsBounds() {
      assertRejected(
          "football.rate-limits.reads-per-minute is out of range",
          "football.rate-limits.reads-per-minute=0");
      assertRejected(
          "football.rate-limits.reads-per-minute is out of range",
          "football.rate-limits.reads-per-minute=60001");
      runner()
          .withPropertyValues("football.rate-limits.reads-per-minute=60000")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RateLimitProperties.class).readsPerMinute())
                .isEqualTo(60000);
          });
    }
  }

  @Nested
  @DisplayName("Sportsbook settlement properties")
  class SettlementConfig {

    @Test
    @DisplayName("football.settlement.batch-size must be within 1..1000")
    void batchSizeBounds() {
      assertRejected(
          "football.settlement.batch-size is out of range", "football.settlement.batch-size=0");
      assertRejected(
          "football.settlement.batch-size is out of range", "football.settlement.batch-size=1001");
      runner()
          .withPropertyValues("football.settlement.batch-size=1000")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SettlementProperties.class).batchSize()).isEqualTo(1000);
          });
    }

    @Test
    @DisplayName("football.settlement.worker-concurrency must be within 1..64")
    void workerConcurrencyBounds() {
      assertRejected(
          "football.settlement.worker-concurrency is out of range",
          "football.settlement.worker-concurrency=0");
      assertRejected(
          "football.settlement.worker-concurrency is out of range",
          "football.settlement.worker-concurrency=65");
      runner()
          .withPropertyValues("football.settlement.worker-concurrency=64")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SettlementProperties.class).workerConcurrency())
                .isEqualTo(64);
          });
    }

    @Test
    @DisplayName("football.settlement.lease-ttl and poll-interval-ms must be positive")
    void leaseTtlAndPollIntervalMustBePositive() {
      assertRejected(
          "football.settlement.lease-ttl must be positive", "football.settlement.lease-ttl=0s");
      assertRejected(
          "football.settlement.poll-interval-ms must be positive",
          "football.settlement.poll-interval-ms=0");
    }

    @Test
    @DisplayName("football.settlement retry base backoff must be positive")
    void retryBaseBackoffMustBePositive() {
      assertRejected(
          "football.settlement.retry-base-backoff must be positive",
          "football.settlement.retry-base-backoff=0s");
    }

    @Test
    @DisplayName("football.settlement retry max backoff must be positive and >= base")
    void retryMaxBackoffMustBePositiveAndOrdered() {
      assertRejected(
          "football.settlement.retry-max-backoff must be positive",
          "football.settlement.retry-max-backoff=0s");
      assertRejected(
          "football.settlement.retry-max-backoff must be >= retry-base-backoff",
          "football.settlement.retry-base-backoff=10s",
          "football.settlement.retry-max-backoff=5s");
      runner()
          .withPropertyValues(
              "football.settlement.retry-base-backoff=5s",
              "football.settlement.retry-max-backoff=5s")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SettlementProperties.class).retryMaxBackoff())
                .isEqualTo(Duration.ofSeconds(5));
          });
    }

    @Test
    @DisplayName("football.settlement warn-after and halt-before must be positive")
    void warnAndHaltMustBePositive() {
      assertRejected(
          "football.settlement.warn-after must be positive", "football.settlement.warn-after=0s");
      assertRejected(
          "football.settlement.halt-before must be positive", "football.settlement.halt-before=0s");
    }

    @Test
    @DisplayName("football.settlement.halt-before must be strictly greater than warn-after")
    void haltBeforeMustExceedWarnAfter() {
      assertRejected(
          "football.settlement.halt-before must be greater than warn-after",
          "football.settlement.warn-after=2h",
          "football.settlement.halt-before=2h");
      assertRejected(
          "football.settlement.halt-before must be greater than warn-after",
          "football.settlement.warn-after=2h",
          "football.settlement.halt-before=1h");
      runner()
          .withPropertyValues(
              "football.settlement.warn-after=1h", "football.settlement.halt-before=19h")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SettlementProperties.class).haltBefore())
                .isEqualTo(Duration.ofHours(19));
          });
    }

    @Test
    @DisplayName("football.settlement.reconcile-backoff binds list entries and rejects empty/zero")
    void reconcileBackoffBindsAndValidates() {
      assertRejected(
          "football.settlement.reconcile-backoff must not be empty",
          "football.settlement.reconcile-backoff=");
      assertRejected(
          "football.settlement.reconcile-backoff entry must be positive",
          "football.settlement.reconcile-backoff=30s,0s,2m");
      runner()
          .withPropertyValues("football.settlement.reconcile-backoff=30s,1m,2m")
          .run(context -> {
            assertThat(context).hasNotFailed();
            List<Duration> backoff = context.getBean(SettlementProperties.class).reconcileBackoff();
            assertThat(backoff)
                .containsExactly(
                    Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2));
          });
    }

    @Test
    @DisplayName("football.settlement reconcile lease and batch size bounds")
    void reconcileLeaseAndBatchBounds() {
      assertRejected(
          "football.settlement.reconcile-lease-ttl must be positive",
          "football.settlement.reconcile-lease-ttl=0s");
      assertRejected(
          "football.settlement.reconcile-batch-size is out of range",
          "football.settlement.reconcile-batch-size=0");
      assertRejected(
          "football.settlement.reconcile-batch-size is out of range",
          "football.settlement.reconcile-batch-size=1001");
    }
  }

  @Nested
  @DisplayName("Sportsbook wallet properties")
  class WalletConfig {

    @Test
    @DisplayName("football.wallet.base-url must be an absolute URI")
    void baseUrlMustBeAbsolute() {
      assertRejected(
          "football.wallet.base-url must be an absolute URI", "football.wallet.base-url=/relative");
    }

    @Test
    @DisplayName("football.wallet.game-id must be virtual-football")
    void gameIdMustBeVirtualFootball() {
      assertRejected(
          "football.wallet.game-id must be virtual-football", "football.wallet.game-id=other-game");
    }

    @Test
    @DisplayName("football.wallet.allowed-game-ids must contain virtual-football")
    void allowedGameIdsMustContainGameId() {
      assertRejected(
          "football.wallet.allowed-game-ids must contain virtual-football",
          "football.wallet.allowed-game-ids=other-game");
      runner()
          .withPropertyValues("football.wallet.allowed-game-ids=other-game,virtual-football")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WalletProperties.class).allowedGameIds())
                .containsExactly("other-game", "virtual-football");
          });
    }

    @Test
    @DisplayName("football.wallet.rate-limits wager-per-minute must be within 1..600")
    void wagerRateLimitBounds() {
      assertRejected(
          "football.wallet.rate-limits.wager-per-minute must be within 1..600",
          "football.wallet.rate-limits.wager-per-minute=0");
      assertRejected(
          "football.wallet.rate-limits.wager-per-minute must be within 1..600",
          "football.wallet.rate-limits.wager-per-minute=601");
      runner()
          .withPropertyValues("football.wallet.rate-limits.wager-per-minute=600")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WalletProperties.class).rateLimits().wagerPerMinute())
                .isEqualTo(600);
          });
    }

    @Test
    @DisplayName("football.wallet.rate-limits payout-per-minute must be within 1..600")
    void payoutRateLimitBounds() {
      assertRejected(
          "football.wallet.rate-limits.payout-per-minute must be within 1..600",
          "football.wallet.rate-limits.payout-per-minute=0");
      assertRejected(
          "football.wallet.rate-limits.payout-per-minute must be within 1..600",
          "football.wallet.rate-limits.payout-per-minute=601");
    }

    @Test
    @DisplayName("football.wallet.rate-limits refund-per-minute must be within 1..600")
    void refundRateLimitBounds() {
      assertRejected(
          "football.wallet.rate-limits.refund-per-minute must be within 1..600",
          "football.wallet.rate-limits.refund-per-minute=0");
      assertRejected(
          "football.wallet.rate-limits.refund-per-minute must be within 1..600",
          "football.wallet.rate-limits.refund-per-minute=601");
    }

    @Test
    @DisplayName("football.wallet.rate-limits lookup-per-minute must be within 1..600")
    void lookupRateLimitBounds() {
      assertRejected(
          "football.wallet.rate-limits.lookup-per-minute must be within 1..600",
          "football.wallet.rate-limits.lookup-per-minute=0");
      assertRejected(
          "football.wallet.rate-limits.lookup-per-minute must be within 1..600",
          "football.wallet.rate-limits.lookup-per-minute=601");
    }

    @Test
    @DisplayName("football.wallet timeouts must all be positive")
    void timeoutsMustBePositive() {
      assertRejected("connect must be positive", "football.wallet.timeouts.connect=0s");
      assertRejected("wager-read must be positive", "football.wallet.timeouts.wager-read=0s");
      assertRejected("async-read must be positive", "football.wallet.timeouts.async-read=0s");
    }

    @Test
    @DisplayName("football.wallet.retry.max-attempts must be within 1..6")
    void retryMaxAttemptsBounds() {
      assertRejected(
          "football.wallet.retry.max-attempts must be within 1..6",
          "football.wallet.retry.max-attempts=0");
      assertRejected(
          "football.wallet.retry.max-attempts must be within 1..6",
          "football.wallet.retry.max-attempts=7");
    }

    @Test
    @DisplayName("football.wallet.retry backoffs must be positive and ordered")
    void retryBackoffsPositiveAndOrdered() {
      assertRejected("base-backoff must be positive", "football.wallet.retry.base-backoff=0ms");
      assertRejected("max-backoff must be positive", "football.wallet.retry.max-backoff=0ms");
      assertRejected(
          "max-backoff must be >= base-backoff",
          "football.wallet.retry.base-backoff=500ms",
          "football.wallet.retry.max-backoff=100ms");
      runner()
          .withPropertyValues(
              "football.wallet.retry.base-backoff=200ms",
              "football.wallet.retry.max-backoff=200ms",
              "football.wallet.in-flight-grace=60s")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WalletProperties.class).retry().maxBackoff())
                .isEqualTo(Duration.ofMillis(200));
          });
    }

    @Test
    @DisplayName("football.wallet.concurrency.max-concurrent-calls must be within 1..64")
    void concurrencyBounds() {
      assertRejected(
          "football.wallet.concurrency.max-concurrent-calls must be within 1..64",
          "football.wallet.concurrency.max-concurrent-calls=0");
      assertRejected(
          "football.wallet.concurrency.max-concurrent-calls must be within 1..64",
          "football.wallet.concurrency.max-concurrent-calls=65");
      runner()
          .withPropertyValues("football.wallet.concurrency.max-concurrent-calls=64")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WalletProperties.class).concurrency().maxConcurrentCalls())
                .isEqualTo(64);
          });
    }

    @Test
    @DisplayName("football.wallet.service-jwt fixed claims are validated")
    void serviceJwtFixedClaimsValidated() {
      assertRejected(
          "football.wallet.service-jwt.issuer must be virtual-football",
          "football.wallet.service-jwt.issuer=other");
      assertRejected(
          "football.wallet.service-jwt.subject must be virtual-football",
          "football.wallet.service-jwt.subject=other");
      assertRejected(
          "football.wallet.service-jwt.audience must be casino-wallet-internal",
          "football.wallet.service-jwt.audience=other");
      assertRejected(
          "football.wallet.service-jwt.kid must not be blank",
          "football.wallet.service-jwt.kid=   ");
    }

    @Test
    @DisplayName("football.wallet.service-jwt.ttl must be within 1..300s")
    void serviceJwtTtlBounds() {
      assertRejected(
          "football.wallet.service-jwt.ttl must be within 1..300s",
          "football.wallet.service-jwt.ttl=0s");
      assertRejected(
          "football.wallet.service-jwt.ttl must be within 1..300s",
          "football.wallet.service-jwt.ttl=301s");
      runner()
          .withPropertyValues("football.wallet.service-jwt.ttl=300s")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WalletProperties.class).serviceJwt().ttl())
                .isEqualTo(Duration.ofMinutes(5));
          });
    }

    @Test
    @DisplayName("football.wallet.in-flight-grace and finalize-window must be positive")
    void graceAndFinalizeWindowMustBePositive() {
      assertRejected(
          "football.wallet.in-flight-grace must be positive", "football.wallet.in-flight-grace=0s");
      assertRejected(
          "football.wallet.finalize-window must be positive", "football.wallet.finalize-window=0s");
    }

    @Test
    @DisplayName("in-flight-grace must be strictly greater than worst-case WAGER envelope + 5s")
    void inFlightGraceCrossFieldInvariant() {
      // Defaults: 4 attempts * (1s connect + 3s wager-read) + 3 * 2s max-backoff + 5s lock = 27s.
      assertRejected(
          "football.wallet.in-flight-grace must be strictly greater than worst-case WAGER",
          "football.wallet.in-flight-grace=27s");
      runner()
          .withPropertyValues("football.wallet.in-flight-grace=27001ms")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WalletProperties.class).inFlightGrace())
                .isEqualTo(Duration.ofMillis(27001));
          });
      runner()
          .withPropertyValues("football.wallet.in-flight-grace=60s")
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("in-flight-grace bound tracks bound timeouts, attempts, and backoff values")
    void inFlightGraceTracksNestedBoundValues() {
      // connect 2s: 4 * (2s + 3s) + 3 * 2s + 5s = 31s minimum.
      assertRejected(
          "football.wallet.in-flight-grace must be strictly greater than worst-case WAGER",
          "football.wallet.timeouts.connect=2s",
          "football.wallet.in-flight-grace=30s");
      // max-attempts 2: 2 * (1s + 3s) + 1 * 2s + 5s = 15s minimum.
      assertRejected(
          "football.wallet.in-flight-grace must be strictly greater than worst-case WAGER",
          "football.wallet.retry.max-attempts=2",
          "football.wallet.in-flight-grace=15s");
      runner()
          .withPropertyValues(
              "football.wallet.retry.max-attempts=2", "football.wallet.in-flight-grace=15001ms")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WalletProperties.class).inFlightGrace())
                .isEqualTo(Duration.ofMillis(15001));
          });
      // max-backoff 5s (4 attempts): 4 * (1s + 3s) + 3 * 5s + 5s = 36s minimum.
      assertRejected(
          "football.wallet.in-flight-grace must be strictly greater than worst-case WAGER",
          "football.wallet.retry.max-backoff=5s",
          "football.wallet.in-flight-grace=35s");
    }
  }

  @Nested
  @DisplayName("Sportsbook fail-fast startup validation")
  class FailFastStartup {

    @Test
    @DisplayName("blank Service JWT private key outside dev rejects application startup")
    void blankPrivateKeyOutsideDevRejectsStartup() {
      assertRejectedWithCause(
          walletStartupRunner(),
          IllegalStateException.class,
          "football.wallet.service-jwt.private-key must be configured outside dev");
    }

    @Test
    @DisplayName("blank Service JWT private key in dev profile starts with ephemeral key")
    void blankPrivateKeyInDevStarts() {
      walletStartupRunner()
          .withInitializer(context -> context.getEnvironment().setActiveProfiles("dev"))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ServiceJwtMinter.class)).isNotNull();
          });
    }

    @Test
    @DisplayName("invalid Service JWT private key material rejects application startup")
    void invalidPrivateKeyRejectsStartup() {
      walletStartupRunner()
          .withPropertyValues(
              "football.wallet.service-jwt.private-key=not-a-valid-key",
              "football.wallet.base-url=https://casino.internal.example")
          .run(context -> {
            assertThat(context).hasFailed();
            assertFailureContains(
                Objects.requireNonNull(context.getStartupFailure()),
                IllegalArgumentException.class,
                "Service JWT private key is not valid base64");
          });
    }

    @Test
    @DisplayName("valid Service JWT private key and https wallet URL starts the context")
    void validKeyAndHttpsUrlStarts() {
      walletStartupRunner()
          .withPropertyValues(
              "football.wallet.service-jwt.private-key=" + VALID_PRIVATE_KEY,
              "football.wallet.base-url=https://casino.internal.example")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ServiceJwtMinter.class)).isNotNull();
          });
    }

    @Test
    @DisplayName("plain http wallet URL outside dev rejects startup unless explicitly opted in")
    void plainHttpWalletUrlOutsideDevRejectsStartup() {
      assertRejectedWithCause(
          walletStartupRunner(),
          IllegalStateException.class,
          "football.wallet.base-url must use https outside dev",
          "football.wallet.service-jwt.private-key=" + VALID_PRIVATE_KEY);
      walletStartupRunner()
          .withPropertyValues(
              "football.wallet.service-jwt.private-key=" + VALID_PRIVATE_KEY,
              "football.security.allow-insecure-http=true")
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("invalid wallet cross-field binding aborts startup before beans are created")
    void invalidWalletBindingAbortsStartup() {
      walletStartupRunner()
          .withPropertyValues(
              "football.wallet.service-jwt.private-key=" + VALID_PRIVATE_KEY,
              "football.wallet.in-flight-grace=27s")
          .run(context -> {
            assertThat(context).hasFailed();
            assertFailureContains(
                Objects.requireNonNull(context.getStartupFailure()),
                IllegalArgumentException.class,
                "in-flight-grace must be strictly greater");
          });
    }

    @Test
    @DisplayName("plain http JWKS URL outside dev rejects startup unless explicitly opted in")
    void plainHttpJwksUrlOutsideDevRejectsStartup() {
      assertRejectedWithCause(
          authStartupRunner(),
          IllegalStateException.class,
          "football.auth.jwks-uri must use https outside dev");
      authStartupRunner()
          .withPropertyValues("football.security.allow-insecure-http=true")
          .run(context -> assertThat(context).hasNotFailed());
      authStartupRunner()
          .withPropertyValues(
              "football.auth.jwks-uri=https://casino.internal.example/.well-known/jwks.json")
          .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    @DisplayName("plain http Snapshot base URL outside dev rejects startup unless opted in")
    void plainHttpSnapshotBaseUrlOutsideDevRejectsStartup() {
      assertRejectedWithCause(
          readModelStartupRunner(),
          IllegalStateException.class,
          "football.feed.snapshot-base-url must use https outside dev");
      readModelStartupRunner()
          .withPropertyValues("football.security.allow-insecure-http=true")
          .run(context -> assertThat(context).hasNotFailed());
      readModelStartupRunner()
          .withPropertyValues("football.feed.snapshot-base-url=https://engine.internal.example")
          .run(context -> assertThat(context).hasNotFailed());
    }
  }
}
