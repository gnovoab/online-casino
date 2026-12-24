package com.gnovoab.virtualsports.football.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.engine.league.LeagueProperties;
import com.gnovoab.virtualsports.football.engine.league.SchedulerProperties;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxRelayProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotReaderVerifier;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotSecurityConfig;
import com.gnovoab.virtualsports.football.engine.testsupport.JwtTestSupport;
import java.security.KeyPair;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

/**
 * Real Spring {@code @ConfigurationProperties} binding tests for Engine config invariants
 * (WI-FB-005 prevention #142). Every property object is bound from Spring environment properties —
 * never constructed directly — so removing or weakening an invariant in production code breaks
 * these tests (mutation-proved, see docs/config-matrix.md).
 */
@DisplayName("Engine @ConfigurationProperties binding & invariants")
class EngineConfigurationBindingTest {

  private static ApplicationContextRunner runner() {
    return new ApplicationContextRunner().withUserConfiguration(EngineBindings.class);
  }

  private static ApplicationContextRunner snapshotStartupRunner() {
    return new ApplicationContextRunner()
        .withUserConfiguration(EngineBindings.class, SnapshotSecurityConfig.class, TestClock.class);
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
    throw new AssertionError(
        "Startup failure chain does not contain "
            + type.getSimpleName()
            + " with message containing: "
            + expectedMessage,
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
    LeagueProperties.class,
    SchedulerProperties.class,
    OutboxRelayProperties.class,
    ErrorProperties.class,
    SnapshotProperties.class
  })
  static class EngineBindings {}

  @TestConfiguration(proxyBeanMethods = false)
  static class TestClock {
    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }
  }

  @Nested
  @DisplayName("Defaults bound from @DefaultValue")
  class Defaults {

    @Test
    @DisplayName("all Engine config properties bind documented defaults")
    void defaultsBindDocumentedValues() {
      runner()
          .run(context -> {
            assertThat(context).hasNotFailed();

            LeagueProperties league = context.getBean(LeagueProperties.class);
            assertThat(league.code()).isEqualTo("virtual-league-s1");
            assertThat(league.name()).isEqualTo("Virtual Soccer League — Slice 1");
            assertThat(league.season()).isEqualTo("2026");

            SchedulerProperties scheduler = context.getBean(SchedulerProperties.class);
            assertThat(scheduler.enabled()).isFalse();
            assertThat(scheduler.replicaId()).isEqualTo("engine-local");
            assertThat(scheduler.matchDurationMinutes()).isEqualTo(90);
            assertThat(scheduler.fixtureLeadMinutes()).isEqualTo(90);
            assertThat(scheduler.leaseTtlSeconds()).isEqualTo(30);
            assertThat(scheduler.oddsRefreshSeconds()).isEqualTo(30);
            assertThat(scheduler.oddsValiditySeconds()).isEqualTo(60);
            assertThat(scheduler.claimBatchSize()).isEqualTo(10);
            assertThat(scheduler.pollIntervalMs()).isEqualTo(1000);

            OutboxRelayProperties relay = context.getBean(OutboxRelayProperties.class);
            assertThat(relay.enabled()).isFalse();
            assertThat(relay.batchSize()).isEqualTo(100);
            assertThat(relay.ackTimeoutMs()).isEqualTo(10000);
            assertThat(relay.retryInitialDelayMs()).isEqualTo(1000);
            assertThat(relay.retryMaxDelayMs()).isEqualTo(30000);

            ErrorProperties errors = context.getBean(ErrorProperties.class);
            assertThat(errors.problemTypeBaseUri()).isEqualTo("https://engine.gnovoab.com/errors");

            SnapshotProperties snapshot = context.getBean(SnapshotProperties.class);
            assertThat(snapshot.enabled()).isFalse();
            assertThat(snapshot.audience()).isEqualTo("virtual-football-engine-snapshot");
            assertThat(snapshot.maxTokenTtlSeconds()).isEqualTo(60);
            assertThat(snapshot.rateLimitPerMinute()).isEqualTo(120);
            assertThat(snapshot.clockSkewSeconds()).isZero();
            assertThat(snapshot.readers()).isEmpty();
          });
    }
  }

  @Nested
  @DisplayName("Engine league properties")
  class LeagueConfig {

    @Test
    @DisplayName("engine.league.code rejects invalid pattern")
    void leagueCodeRejectsInvalidPattern() {
      assertRejected("engine.league.code is invalid", "engine.league.code=bad code");
      assertRejected("engine.league.code is invalid", "engine.league.code=.hidden");
      assertRejected("engine.league.code is invalid", "engine.league.code=" + "a".repeat(65));
    }

    @Test
    @DisplayName("engine.league.name rejects blank or over-long values")
    void leagueNameRejectsBlankOrOverlong() {
      assertRejected("engine.league.name is invalid", "engine.league.name=   ");
      assertRejected("engine.league.name is invalid", "engine.league.name=" + "n".repeat(129));
    }

    @Test
    @DisplayName("engine.league.season rejects blank or over-long values")
    void leagueSeasonRejectsBlankOrOverlong() {
      assertRejected("engine.league.season is invalid", "engine.league.season=   ");
      assertRejected("engine.league.season is invalid", "engine.league.season=" + "s".repeat(65));
    }

    @Test
    @DisplayName("valid league identifiers bind and preserve values")
    void validLeagueBinds() {
      runner()
          .withPropertyValues(
              "engine.league.code=league-2",
              "engine.league.name=League Two",
              "engine.league.season=2027")
          .run(context -> {
            assertThat(context).hasNotFailed();
            LeagueProperties league = context.getBean(LeagueProperties.class);
            assertThat(league.code()).isEqualTo("league-2");
            assertThat(league.name()).isEqualTo("League Two");
            assertThat(league.season()).isEqualTo("2027");
          });
    }
  }

  @Nested
  @DisplayName("Engine scheduler properties")
  class SchedulerConfig {

    @Test
    @DisplayName("engine.scheduler.replica-id rejects blank or over-long values")
    void replicaIdRejectsBlankOrOverlong() {
      assertRejected(
          "engine.scheduler.replica-id must be 1..128 chars", "engine.scheduler.replica-id=   ");
      assertRejected(
          "engine.scheduler.replica-id must be 1..128 chars",
          "engine.scheduler.replica-id=" + "r".repeat(129));
    }

    @Test
    @DisplayName("engine.scheduler.match-duration-minutes must be positive")
    void matchDurationMustBePositive() {
      assertRejected(
          "engine.scheduler.match-duration-minutes must be positive",
          "engine.scheduler.match-duration-minutes=0",
          "engine.scheduler.fixture-lead-minutes=1");
      assertRejected(
          "engine.scheduler.match-duration-minutes must be positive",
          "engine.scheduler.match-duration-minutes=-1",
          "engine.scheduler.fixture-lead-minutes=1");
    }

    @Test
    @DisplayName("engine.scheduler.fixture-lead-minutes must be positive and <= duration")
    void fixtureLeadMustNotExceedMatchDuration() {
      assertRejected(
          "fixture-lead-minutes must be 1..match-duration-minutes",
          "engine.scheduler.fixture-lead-minutes=0");
      assertRejected(
          "fixture-lead-minutes must be 1..match-duration-minutes",
          "engine.scheduler.match-duration-minutes=60",
          "engine.scheduler.fixture-lead-minutes=61");
      runner()
          .withPropertyValues(
              "engine.scheduler.match-duration-minutes=60",
              "engine.scheduler.fixture-lead-minutes=60")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchedulerProperties.class).fixtureLeadMinutes())
                .isEqualTo(60);
          });
    }

    @Test
    @DisplayName("engine.scheduler.lease-ttl-seconds must be positive")
    void leaseTtlMustBePositive() {
      assertRejected(
          "engine.scheduler.lease-ttl-seconds must be positive",
          "engine.scheduler.lease-ttl-seconds=0");
      assertRejected(
          "engine.scheduler.lease-ttl-seconds must be positive",
          "engine.scheduler.lease-ttl-seconds=-1");
    }

    @Test
    @DisplayName("engine.scheduler.odds-refresh-seconds must be positive")
    void oddsRefreshMustBePositive() {
      assertRejected(
          "engine.scheduler.odds-refresh-seconds must be positive",
          "engine.scheduler.odds-refresh-seconds=0");
      assertRejected(
          "engine.scheduler.odds-refresh-seconds must be positive",
          "engine.scheduler.odds-refresh-seconds=-1");
    }

    @Test
    @DisplayName("engine.scheduler.odds-validity-seconds must be positive")
    void oddsValidityMustBePositive() {
      assertRejected(
          "engine.scheduler.odds-validity-seconds must be positive",
          "engine.scheduler.odds-validity-seconds=0");
      assertRejected(
          "engine.scheduler.odds-validity-seconds must be positive",
          "engine.scheduler.odds-validity-seconds=-1");
    }

    @Test
    @DisplayName("engine.scheduler.claim-batch-size must be within 1..100")
    void claimBatchSizeBounds() {
      assertRejected(
          "engine.scheduler.claim-batch-size must be 1..100",
          "engine.scheduler.claim-batch-size=0");
      assertRejected(
          "engine.scheduler.claim-batch-size must be 1..100",
          "engine.scheduler.claim-batch-size=101");
      runner()
          .withPropertyValues("engine.scheduler.claim-batch-size=1")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchedulerProperties.class).claimBatchSize()).isEqualTo(1);
          });
      runner()
          .withPropertyValues("engine.scheduler.claim-batch-size=100")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchedulerProperties.class).claimBatchSize()).isEqualTo(100);
          });
    }

    @Test
    @DisplayName("engine.scheduler.poll-interval-ms must be within 1..10000")
    void pollIntervalBounds() {
      assertRejected(
          "poll-interval-ms must be between 1 and 10000", "engine.scheduler.poll-interval-ms=0");
      assertRejected(
          "poll-interval-ms must be between 1 and 10000",
          "engine.scheduler.poll-interval-ms=10001");
      runner()
          .withPropertyValues("engine.scheduler.poll-interval-ms=1")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchedulerProperties.class).pollIntervalMs()).isEqualTo(1);
          });
      runner()
          .withPropertyValues("engine.scheduler.poll-interval-ms=10000")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SchedulerProperties.class).pollIntervalMs())
                .isEqualTo(10000);
          });
    }
  }

  @Nested
  @DisplayName("Engine outbox relay properties")
  class RelayConfig {

    @Test
    @DisplayName("engine.relay.batch-size must be within 1..1000")
    void batchSizeBounds() {
      assertRejected(
          "engine.relay.batch-size must be between 1 and 1000", "engine.relay.batch-size=0");
      assertRejected(
          "engine.relay.batch-size must be between 1 and 1000", "engine.relay.batch-size=1001");
      runner()
          .withPropertyValues("engine.relay.batch-size=1")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(OutboxRelayProperties.class).batchSize()).isEqualTo(1);
          });
      runner()
          .withPropertyValues("engine.relay.batch-size=1000")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(OutboxRelayProperties.class).batchSize()).isEqualTo(1000);
          });
    }

    @Test
    @DisplayName("engine.relay.ack-timeout-ms must be positive")
    void ackTimeoutMustBePositive() {
      assertRejected(
          "engine.relay.ack-timeout-ms must be positive", "engine.relay.ack-timeout-ms=0");
      assertRejected(
          "engine.relay.ack-timeout-ms must be positive", "engine.relay.ack-timeout-ms=-1");
    }

    @Test
    @DisplayName("engine.relay retry delays must be positive, ordered, and capped at 300000ms")
    void retryDelaysOrderedAndCapped() {
      assertRejected(
          "engine.relay retry delays must be positive, capped at 300000ms, and ordered",
          "engine.relay.retry-initial-delay-ms=0");
      assertRejected(
          "engine.relay retry delays must be positive, capped at 300000ms, and ordered",
          "engine.relay.retry-initial-delay-ms=2000",
          "engine.relay.retry-max-delay-ms=1000");
      assertRejected(
          "engine.relay retry delays must be positive, capped at 300000ms, and ordered",
          "engine.relay.retry-max-delay-ms=300001");
      runner()
          .withPropertyValues(
              "engine.relay.retry-initial-delay-ms=1000", "engine.relay.retry-max-delay-ms=300000")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(OutboxRelayProperties.class).retryMaxDelayMs())
                .isEqualTo(300000);
          });
    }
  }

  @Nested
  @DisplayName("Engine Snapshot properties")
  class SnapshotConfig {

    @Test
    @DisplayName("engine.snapshot.audience must not be blank")
    void audienceMustNotBeBlank() {
      assertRejected("engine.snapshot.audience must not be blank", "engine.snapshot.audience=   ");
    }

    @Test
    @DisplayName("engine.snapshot.max-token-ttl-seconds must be within 1..300")
    void maxTokenTtlBounds() {
      assertRejected(
          "engine.snapshot.max-token-ttl-seconds must be between 1 and 300",
          "engine.snapshot.max-token-ttl-seconds=0");
      assertRejected(
          "engine.snapshot.max-token-ttl-seconds must be between 1 and 300",
          "engine.snapshot.max-token-ttl-seconds=301");
      runner()
          .withPropertyValues("engine.snapshot.max-token-ttl-seconds=300")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SnapshotProperties.class).maxTokenTtlSeconds())
                .isEqualTo(300);
          });
    }

    @Test
    @DisplayName("engine.snapshot.rate-limit-per-minute must be at least 1")
    void rateLimitMustBeAtLeastOne() {
      assertRejected(
          "engine.snapshot.rate-limit-per-minute must be at least 1",
          "engine.snapshot.rate-limit-per-minute=0");
      runner()
          .withPropertyValues("engine.snapshot.rate-limit-per-minute=1")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SnapshotProperties.class).rateLimitPerMinute()).isEqualTo(1);
          });
    }

    @Test
    @DisplayName("engine.snapshot.clock-skew-seconds must be within 0..30")
    void clockSkewBounds() {
      assertRejected(
          "engine.snapshot.clock-skew-seconds must be between 0 and 30",
          "engine.snapshot.clock-skew-seconds=-1");
      assertRejected(
          "engine.snapshot.clock-skew-seconds must be between 0 and 30",
          "engine.snapshot.clock-skew-seconds=31");
      runner()
          .withPropertyValues("engine.snapshot.clock-skew-seconds=30")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SnapshotProperties.class).clockSkewSeconds()).isEqualTo(30);
          });
    }

    @Test
    @DisplayName("engine.snapshot.readers binds map entries and reader defaults")
    void readersBindFromProperties() {
      runner()
          .withPropertyValues(
              "engine.snapshot.readers.virtual-football-sportsbook.enabled=true",
              "engine.snapshot.readers.virtual-football-sportsbook.public-keys={\"kid\":\"pem\"}",
              "engine.snapshot.readers.passive.enabled=false",
              "engine.snapshot.readers.default-enabled.public-keys={\"kid\":\"pem-2\"}")
          .run(context -> {
            assertThat(context).hasNotFailed();
            Map<String, SnapshotProperties.Reader> readers =
                context.getBean(SnapshotProperties.class).readers();
            assertThat(readers)
                .containsOnlyKeys("virtual-football-sportsbook", "passive", "default-enabled");
            SnapshotProperties.Reader active =
                Objects.requireNonNull(readers.get("virtual-football-sportsbook"));
            assertThat(active.enabled()).isTrue();
            assertThat(active.publicKeys()).isEqualTo("{\"kid\":\"pem\"}");
            SnapshotProperties.Reader passive = Objects.requireNonNull(readers.get("passive"));
            assertThat(passive.enabled()).isFalse();
            assertThat(passive.publicKeys()).isEmpty();
            SnapshotProperties.Reader defaultEnabled =
                Objects.requireNonNull(readers.get("default-enabled"));
            assertThat(defaultEnabled.enabled()).isTrue();
            assertThat(defaultEnabled.publicKeys()).isEqualTo("{\"kid\":\"pem-2\"}");
          });
    }
  }

  @Nested
  @DisplayName("Engine error properties binding normalization")
  class ErrorConfig {

    @Test
    @DisplayName("blank base URI falls back to default and trailing slash is trimmed")
    void errorBaseUriNormalizesBoundValues() {
      runner()
          .withPropertyValues("football.errors.problem-type-base-uri=   ")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ErrorProperties.class).problemTypeBaseUri())
                .isEqualTo("https://engine.gnovoab.com/errors");
          });
      runner()
          .withPropertyValues("football.errors.problem-type-base-uri=https://example.test/errors/")
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ErrorProperties.class).problemTypeBaseUri())
                .isEqualTo("https://example.test/errors");
          });
    }
  }

  @Nested
  @DisplayName("Engine fail-fast startup validation")
  class FailFastStartup {

    @Test
    @DisplayName("snapshot enabled without configured readers rejects startup")
    void snapshotEnabledWithoutReadersFailsStartup() {
      assertRejectedWithCause(
          snapshotStartupRunner(),
          IllegalStateException.class,
          "engine.snapshot.readers must be configured when enabled",
          "engine.snapshot.enabled=true");
    }

    @Test
    @DisplayName("snapshot enabled with enabled reader without public keys rejects startup")
    void snapshotEnabledWithEnabledReaderWithoutKeysFailsStartup() {
      assertRejectedWithCause(
          snapshotStartupRunner(),
          IllegalStateException.class,
          "has no configured public keys",
          "engine.snapshot.enabled=true",
          "engine.snapshot.readers.virtual-football-sportsbook.enabled=true");
    }

    @Test
    @DisplayName("snapshot enabled with private key material rejects startup")
    void snapshotEnabledWithPrivateKeyMaterialFailsStartup() {
      assertRejectedWithCause(
          snapshotStartupRunner(),
          IllegalStateException.class,
          "public keys only",
          "engine.snapshot.enabled=true",
          "engine.snapshot.readers.virtual-football-sportsbook.public-keys="
              + "{\"kid\":\"-----BEGIN PRIVATE KEY-----\"}");
    }

    @Test
    @DisplayName("snapshot enabled with valid 2048-bit public key starts the context")
    void snapshotEnabledWithValidKeyStarts() {
      KeyPair keys = JwtTestSupport.rsaKeyPair();
      snapshotStartupRunner()
          .withPropertyValues(
              "engine.snapshot.enabled=true",
              "engine.snapshot.readers.virtual-football-sportsbook.enabled=true",
              "engine.snapshot.readers.virtual-football-sportsbook.public-keys="
                  + JwtTestSupport.publicKeysJson("kid-1", keys.getPublic()))
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SnapshotReaderVerifier.class)).isNotNull();
            SnapshotProperties props = context.getBean(SnapshotProperties.class);
            assertThat(props.enabled()).isTrue();
          });
    }

    @Test
    @DisplayName("snapshot disabled with no readers starts (fail-closed toggle)")
    void snapshotDisabledWithoutReadersStarts() {
      snapshotStartupRunner()
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SnapshotProperties.class).enabled()).isFalse();
            assertThat(context.getBean(SnapshotReaderVerifier.class)).isNotNull();
          });
    }
  }

  @Test
  @DisplayName("invalid binding failure is surfaced as application startup failure")
  void invalidBindingAbortsContextRefresh() {
    runner()
        .withPropertyValues("engine.scheduler.poll-interval-ms=0")
        .run(context -> {
          assertThat(context).hasFailed();
          assertFailureContains(
              Objects.requireNonNull(context.getStartupFailure()),
              IllegalArgumentException.class,
              "poll-interval-ms must be between 1 and 10000");
        });
  }
}
