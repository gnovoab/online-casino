package com.gnovoab.virtualsports.football.engine.snapshot.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotRateLimiter.RateLimitDecision;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import com.gnovoab.virtualsports.football.engine.testsupport.NullValues;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SnapshotRateLimiter — per-reader fixed one-minute window")
class SnapshotRateLimiterTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));

  private SnapshotRateLimiter limiter(int limit) {
    SnapshotProperties props = new SnapshotProperties(false, "aud", 60, limit, 0, Map.of());
    return new SnapshotRateLimiter(props, clock);
  }

  @Test
  @DisplayName("allows requests up to the limit and denies the next with Retry-After reset")
  void enforcesLimitAndReportsRemaining() {
    SnapshotRateLimiter limiter = limiter(2);

    RateLimitDecision first = limiter.tryAcquire("reader-a");
    RateLimitDecision second = limiter.tryAcquire("reader-a");
    RateLimitDecision third = limiter.tryAcquire("reader-a");
    RateLimitDecision otherReader = limiter.tryAcquire("reader-b");

    assertThat(first).isEqualTo(new RateLimitDecision(true, 2, 1, 60));
    assertThat(second).isEqualTo(new RateLimitDecision(true, 2, 0, 60));
    assertThat(third).isEqualTo(new RateLimitDecision(false, 2, 0, 60));
    assertThat(otherReader.allowed()).isTrue();
  }

  @Test
  @DisplayName("resets exactly at the minute boundary and counts down reset seconds")
  void resetsAtExactWindowBoundary() {
    SnapshotRateLimiter limiter = limiter(1);
    clock.setInstant(Instant.parse("2026-12-17T12:00:59Z"));
    assertThat(limiter.tryAcquire("reader").resetSeconds()).isEqualTo(1);
    assertThat(limiter.tryAcquire("reader").allowed()).isFalse();

    clock.setInstant(Instant.parse("2026-12-17T12:01:00Z"));
    RateLimitDecision nextWindow = limiter.tryAcquire("reader");
    assertThat(nextWindow.allowed()).isTrue();
    assertThat(nextWindow.remaining()).isZero();
    assertThat(nextWindow.resetSeconds()).isEqualTo(60);

    clock.setInstant(Instant.parse("2026-12-17T12:01:59Z"));
    assertThat(limiter.tryAcquire("reader").allowed()).isFalse();
    assertThat(limiter.tryAcquire("reader").resetSeconds()).isEqualTo(1);
  }

  @Test
  @DisplayName("rejects blank reader identifiers")
  void rejectsBlankReaderId() {
    SnapshotRateLimiter limiter = limiter(2);
    assertThatThrownBy(() -> limiter.tryAcquire(" ")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> limiter.tryAcquire(NullValues.nullString()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
