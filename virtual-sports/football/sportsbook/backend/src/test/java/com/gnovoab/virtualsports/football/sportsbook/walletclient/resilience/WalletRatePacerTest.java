package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.config.WalletProperties;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class WalletRatePacerTest {

  @Test
  void enforcesFixedWindowLimitAndResetsOnWindowBoundary() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:59Z"));
    WalletRatePacer pacer = new WalletRatePacer(2, clock);
    assertThat(pacer.requestsPerMinute()).isEqualTo(2);
    assertThat(pacer.tryAcquire()).isTrue();
    assertThat(pacer.tryAcquire()).isTrue();
    assertThat(pacer.tryAcquire()).isFalse();
    clock.advance(Duration.ofSeconds(1));
    assertThat(pacer.tryAcquire()).isTrue();
  }

  @Test
  void rejectsNonPositiveLimit() {
    assertThatThrownBy(() -> new WalletRatePacer(0, new MutableClock(Instant.now())))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void registryProvidesSeparatePacersPerOperation() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
    WalletProperties props =
        new WalletProperties(
            java.net.URI.create("http://localhost:8080"),
            "virtual-football",
            List.of("virtual-football"),
            new WalletProperties.RateLimits(1, 1, 1, 1),
            new WalletProperties.Timeouts(
                Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6)),
            new WalletProperties.Retry(4, Duration.ofMillis(200), Duration.ofSeconds(2)),
            Duration.ofSeconds(60),
            Duration.ofMinutes(10),
            new WalletProperties.ServiceJwt(
                "virtual-football",
                "virtual-football",
                "casino-wallet-internal",
                "kid-1",
                "",
                Duration.ofSeconds(60)));
    WalletPacerRegistry registry = new WalletPacerRegistry(props, clock);
    assertThat(registry.wager().tryAcquire()).isTrue();
    assertThat(registry.wager().tryAcquire()).isFalse();
    assertThat(registry.payout().tryAcquire()).isTrue();
    assertThat(registry.refund().tryAcquire()).isTrue();
    assertThat(registry.lookup().tryAcquire()).isTrue();
  }

  @Test
  void sleepersAreSafe() {
    List<Duration> slept = new ArrayList<>();
    Sleeper recording = slept::add;
    recording.sleep(Duration.ofMillis(5));
    assertThat(slept).containsExactly(Duration.ofMillis(5));
    Sleeper.noOp().sleep(Duration.ofSeconds(1));
    new ThreadSleeper().sleep(Duration.ZERO);
    new ThreadSleeper().sleep(Duration.ofMillis(-1));
    long start = System.nanoTime();
    new ThreadSleeper().sleep(Duration.ofMillis(15));
    assertThat(java.time.Duration.ofNanos(System.nanoTime() - start))
        .isGreaterThanOrEqualTo(Duration.ofMillis(10));
    Thread.currentThread().interrupt();
    new ThreadSleeper().sleep(Duration.ofMillis(1));
    assertThat(Thread.interrupted()).isTrue();
  }
}
