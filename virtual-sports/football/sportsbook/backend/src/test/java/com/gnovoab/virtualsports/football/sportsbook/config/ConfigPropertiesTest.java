package com.gnovoab.virtualsports.football.sportsbook.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class ConfigPropertiesTest {

  private static void invalid(Runnable runnable) {
    assertThatThrownBy(runnable::run).isInstanceOf(IllegalArgumentException.class);
  }

  private static WalletProperties.ServiceJwt jwt(
      String issuer, String subject, String audience, String kid, String key, Duration ttl) {
    return new WalletProperties.ServiceJwt(issuer, subject, audience, kid, key, ttl);
  }

  private static WalletProperties wallet(
      URI baseUrl,
      String gameId,
      List<String> allowed,
      WalletProperties.RateLimits limits,
      WalletProperties.Timeouts timeouts,
      WalletProperties.Retry retry,
      Duration grace,
      Duration finalizeWindow,
      WalletProperties.ServiceJwt serviceJwt) {
    return new WalletProperties(
        baseUrl, gameId, allowed, limits, timeouts, retry, grace, finalizeWindow, serviceJwt);
  }

  private static WalletProperties validWallet() {
    return new WalletProperties(
        URI.create("http://localhost:8080"),
        "virtual-football",
        List.of("virtual-football"),
        new WalletProperties.RateLimits(480, 480, 480, 480),
        new WalletProperties.Timeouts(
            Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
        new WalletProperties.Retry(4, Duration.ofMillis(200), Duration.ofSeconds(2)),
        Duration.ofSeconds(60),
        Duration.ofMinutes(10),
        new WalletProperties.ServiceJwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid",
            "",
            Duration.ofSeconds(60)));
  }

  @Test
  void defaultsFillNestedWalletRecords() {
    WalletProperties props =
        wallet(
            URI.create("http://localhost"),
            "virtual-football",
            List.of("virtual-football"),
            null,
            null,
            null,
            Duration.ofSeconds(60),
            Duration.ofMinutes(10),
            null);
    assertThat(props.rateLimits().wagerPerMinute()).isEqualTo(480);
    assertThat(props.timeouts().wagerRead()).isEqualTo(Duration.ofSeconds(3));
    assertThat(props.retry().maxAttempts()).isEqualTo(4);
    assertThat(props.serviceJwt().kid()).isEqualTo("virtual-football-2026-01");
    assertThat(props.serviceJwt().privateKey()).isEmpty();
    assertThat(props.concurrency().maxConcurrentCalls()).isEqualTo(4);
  }

  @Test
  void validatesWalletBaseConfig() {
    WalletProperties base = validWallet();
    invalid(() ->
        wallet(
            null,
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            URI.create("/relative"),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            null,
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "other",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            null,
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of(),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            null,
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            Duration.ZERO,
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            Duration.ofSeconds(-1),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            Duration.ofSeconds(21),
            base.finalizeWindow(),
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            null,
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            Duration.ZERO,
            base.serviceJwt()));
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            base.inFlightGrace(),
            Duration.ofSeconds(-1),
            base.serviceJwt()));
    // exactly equal to envelope + lock timeout is not strictly greater -> rejected
    invalid(() ->
        wallet(
            base.baseUrl(),
            "virtual-football",
            List.of("virtual-football"),
            base.rateLimits(),
            base.timeouts(),
            base.retry(),
            Duration.ofMillis(27000),
            base.finalizeWindow(),
            base.serviceJwt()));
  }

  @Test
  void validatesWalletRateLimitsTimeoutsRetryAndServiceJwt() {
    for (int bad : new int[] {0, 601}) {
      invalid(() -> new WalletProperties.RateLimits(bad, 480, 480, 480));
      invalid(() -> new WalletProperties.RateLimits(480, bad, 480, 480));
      invalid(() -> new WalletProperties.RateLimits(480, 480, bad, 480));
      invalid(() -> new WalletProperties.RateLimits(480, 480, 480, bad));
    }
    invalid(() ->
        new WalletProperties.Timeouts(Duration.ZERO, Duration.ofSeconds(3), Duration.ofSeconds(6)));
    invalid(() ->
        new WalletProperties.Timeouts(Duration.ofSeconds(1), Duration.ZERO, Duration.ofSeconds(6)));
    invalid(
        () -> new WalletProperties.Timeouts(Duration.ofSeconds(1), Duration.ofSeconds(3), null));
    invalid(() -> new WalletProperties.Retry(0, Duration.ofMillis(1), Duration.ofMillis(2)));
    invalid(() -> new WalletProperties.Retry(7, Duration.ofMillis(1), Duration.ofMillis(2)));
    invalid(() -> new WalletProperties.Retry(4, Duration.ZERO, Duration.ofMillis(2)));
    invalid(() -> new WalletProperties.Retry(4, Duration.ofMillis(1), null));
    invalid(() -> new WalletProperties.Retry(4, Duration.ofMillis(5), Duration.ofMillis(2)));
    WalletProperties.Retry retry =
        new WalletProperties.Retry(4, Duration.ofMillis(100), Duration.ofMillis(150));
    assertThat(retry.delayForAttempt(0)).isEqualTo(Duration.ofMillis(100));
    assertThat(retry.delayForAttempt(5)).isEqualTo(Duration.ofMillis(150));
    Duration envelope =
        WalletProperties.worstCaseWagerEnvelope(
            new WalletProperties.Timeouts(
                Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
            retry);
    assertThat(envelope).isEqualTo(Duration.ofSeconds(16).plusMillis(450));

    invalid(() -> new WalletProperties.Concurrency(0));
    invalid(() -> new WalletProperties.Concurrency(65));
    assertThat(new WalletProperties.Concurrency(4).maxConcurrentCalls()).isEqualTo(4);

    invalid(() ->
        jwt(
            "other",
            "virtual-football",
            "casino-wallet-internal",
            "kid",
            "",
            Duration.ofSeconds(60)));
    invalid(() ->
        jwt(null, "virtual-football", "casino-wallet-internal", "kid", "", Duration.ofSeconds(60)));
    invalid(() ->
        jwt(
            "virtual-football",
            "other",
            "casino-wallet-internal",
            "kid",
            "",
            Duration.ofSeconds(60)));
    invalid(() ->
        jwt("virtual-football", null, "casino-wallet-internal", "kid", "", Duration.ofSeconds(60)));
    invalid(() ->
        jwt("virtual-football", "virtual-football", "other", "kid", "", Duration.ofSeconds(60)));
    invalid(
        () -> jwt("virtual-football", "virtual-football", null, "kid", "", Duration.ofSeconds(60)));
    invalid(() ->
        jwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            " ",
            "",
            Duration.ofSeconds(60)));
    invalid(() ->
        jwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            null,
            "",
            Duration.ofSeconds(60)));
    invalid(() ->
        jwt("virtual-football", "virtual-football", "casino-wallet-internal", "kid", "", null));
    invalid(() ->
        jwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid",
            "",
            Duration.ZERO));
    invalid(() ->
        jwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid",
            "",
            Duration.ofSeconds(-1)));
    invalid(() ->
        jwt(
            "virtual-football",
            "virtual-football",
            "casino-wallet-internal",
            "kid",
            "",
            Duration.ofSeconds(301)));
    assertThat(
            jwt(
                    "virtual-football",
                    "virtual-football",
                    "casino-wallet-internal",
                    "kid",
                    null,
                    Duration.ofSeconds(60))
                .privateKey())
        .isEmpty();
    assertThat(
            jwt(
                    "virtual-football",
                    "virtual-football",
                    "casino-wallet-internal",
                    "kid",
                    "abc",
                    Duration.ofSeconds(60))
                .privateKey())
        .isEqualTo("abc");
  }

  @Test
  void validatesAuthProperties() {
    invalid(() ->
        new AuthProperties(
            null,
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("/rel"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            " ",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            null,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            null,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            null,
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ZERO,
            Duration.ofSeconds(1),
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ZERO,
            100,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            10,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            70000,
            Duration.ZERO));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            4096,
            null));
    invalid(() ->
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            4096,
            Duration.ofSeconds(-1)));
    AuthProperties ok =
        new AuthProperties(
            URI.create("http://x"),
            "iss",
            "aud",
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            Duration.ofSeconds(1),
            4096,
            Duration.ZERO);
    assertThat(ok.audience()).isEqualTo("aud");
  }

  @Test
  void validatesRateLimitProperties() {
    assertThat(new RateLimitProperties(30, 120).placementPerMinute()).isEqualTo(30);
    invalid(() -> new RateLimitProperties(0, 120));
    invalid(() -> new RateLimitProperties(60001, 120));
    invalid(() -> new RateLimitProperties(30, 0));
    invalid(() -> new RateLimitProperties(30, 60001));
  }

  @Test
  void validatesSettlementProperties() {
    validSettlement();
    invalid(() ->
        settlement(
            0,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1001,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            0,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            65,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ZERO,
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            0,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ZERO,
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofMillis(500),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ZERO,
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(2),
            Duration.ofHours(2),
            List.of(Duration.ofSeconds(1))));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            null));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of()));
    invalid(() ->
        settlement(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ZERO)));
    invalid(() ->
        new SettlementProperties(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1)),
            Duration.ZERO,
            20));
    invalid(() ->
        new SettlementProperties(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1)),
            Duration.ofSeconds(60),
            0));
    invalid(() ->
        new SettlementProperties(
            1,
            4,
            Duration.ofSeconds(1),
            1,
            Duration.ofSeconds(1),
            Duration.ofSeconds(2),
            Duration.ofHours(1),
            Duration.ofHours(20),
            List.of(Duration.ofSeconds(1)),
            Duration.ofSeconds(60),
            1001));
  }

  private static SettlementProperties validSettlement() {
    return settlement(
        20,
        4,
        Duration.ofSeconds(60),
        1000,
        Duration.ofSeconds(5),
        Duration.ofSeconds(30),
        Duration.ofHours(1),
        Duration.ofHours(20),
        List.of(Duration.ofSeconds(30)));
  }

  private static SettlementProperties settlement(
      int batch,
      int workers,
      Duration lease,
      long poll,
      Duration retryBase,
      Duration retryMax,
      Duration warn,
      Duration halt,
      List<Duration> backoff) {
    return new SettlementProperties(
        batch,
        workers,
        lease,
        poll,
        retryBase,
        retryMax,
        warn,
        halt,
        backoff,
        Duration.ofSeconds(60),
        20);
  }

  @Test
  void validatesFeedProperties() {
    FeedProperties ok =
        new FeedProperties(
            "t", "d", true, 1, 1, 1, 1, Duration.ofSeconds(1), URI.create("http://x"), false, null);
    assertThat(ok.snapshotBearerToken()).isEmpty();
    assertThat(
            new FeedProperties(
                    "t",
                    "d",
                    true,
                    1,
                    1,
                    1,
                    1,
                    Duration.ofSeconds(1),
                    URI.create("http://x"),
                    false,
                    "tok")
                .snapshotBearerToken())
        .isEqualTo("tok");
    invalid(() -> feed(" ", "d", 1, 1, 1, 1, Duration.ofSeconds(1), URI.create("http://x")));
    invalid(() -> feed("t", null, 1, 1, 1, 1, Duration.ofSeconds(1), URI.create("http://x")));
    invalid(() -> feed("t", "d", 0, 1, 1, 1, Duration.ofSeconds(1), URI.create("http://x")));
    invalid(() -> feed("t", "d", 1, 1, 1, 0, Duration.ofSeconds(1), URI.create("http://x")));
    invalid(() -> feed("t", "d", 1, 0, 1, 1, Duration.ofSeconds(1), URI.create("http://x")));
    invalid(() -> feed("t", "d", 1, 1, 0, 1, Duration.ofSeconds(1), URI.create("http://x")));
    invalid(() -> feed("t", "d", 1, 1, 1, 1, Duration.ZERO, URI.create("http://x")));
    invalid(() -> feed("t", "d", 1, 1, 1, 1, Duration.ofSeconds(1), URI.create("/rel")));
    invalid(() -> feed("t", "d", 1, 1, 1, 1, Duration.ofSeconds(1), null));
  }

  private static FeedProperties feed(
      String topic,
      String dlq,
      int relayBatch,
      long relayPoll,
      long replayPoll,
      int replayBatch,
      Duration lease,
      URI base) {
    return new FeedProperties(
        topic, dlq, true, relayBatch, relayPoll, replayPoll, replayBatch, lease, base, false, "");
  }
}
