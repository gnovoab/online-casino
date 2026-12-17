package com.gnovoab.virtualsports.football.sportsbook.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.config.RateLimitProperties;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class PlayerRateLimiterTest {

  private final PlayerRateLimiter limiter = new PlayerRateLimiter(new RateLimitProperties(2, 3));
  private final UUID player = UUID.randomUUID();
  private final UUID other = UUID.randomUUID();

  @Test
  void enforcesPerPlayerPerBucketFixedWindowWithResetSeconds() {
    Instant now = Instant.parse("2026-12-17T12:00:30Z");
    PlayerRateLimiter.Decision first =
        limiter.check(PlayerRateLimiter.Bucket.PLACEMENT, player, now);
    assertThat(first.allowed()).isTrue();
    assertThat(first.limit()).isEqualTo(2);
    assertThat(first.remaining()).isEqualTo(1);
    assertThat(first.resetSeconds()).isEqualTo(30);
    PlayerRateLimiter.Decision second =
        limiter.check(PlayerRateLimiter.Bucket.PLACEMENT, player, now);
    assertThat(second.allowed()).isTrue();
    assertThat(second.remaining()).isZero();
    PlayerRateLimiter.Decision third =
        limiter.check(PlayerRateLimiter.Bucket.PLACEMENT, player, now);
    assertThat(third.allowed()).isFalse();
    assertThat(third.remaining()).isZero();
    // other bucket and other player are isolated
    assertThat(limiter.check(PlayerRateLimiter.Bucket.READS, player, now).allowed()).isTrue();
    assertThat(limiter.check(PlayerRateLimiter.Bucket.PLACEMENT, other, now).allowed()).isTrue();
    // next window resets
    Instant nextMinute = Instant.parse("2026-12-17T12:01:00Z");
    PlayerRateLimiter.Decision reset =
        limiter.check(PlayerRateLimiter.Bucket.PLACEMENT, player, nextMinute);
    assertThat(reset.allowed()).isTrue();
    assertThat(reset.resetSeconds()).isEqualTo(60);
  }

  @Test
  void readsBucketUsesReadLimit() {
    PlayerRateLimiter.Decision decision =
        limiter.check(
            PlayerRateLimiter.Bucket.READS, player, Instant.parse("2026-12-17T12:00:59Z"));
    assertThat(decision.limit()).isEqualTo(3);
    assertThat(decision.remaining()).isEqualTo(2);
    assertThat(decision.resetSeconds()).isEqualTo(1);
  }
}
