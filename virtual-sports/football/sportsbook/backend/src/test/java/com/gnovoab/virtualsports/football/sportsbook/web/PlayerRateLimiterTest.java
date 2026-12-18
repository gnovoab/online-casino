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

  @Test
  void prunesPriorMinuteEntriesEvenWhenRequestIsDenied() {
    PlayerRateLimiter single = new PlayerRateLimiter(new RateLimitProperties(1, 1));
    Instant minute0 = Instant.parse("2026-12-17T12:00:30Z");
    for (int i = 0; i < 3; i++) {
      assertThat(
              single
                  .check(PlayerRateLimiter.Bucket.PLACEMENT, UUID.randomUUID(), minute0)
                  .allowed())
          .isTrue();
    }
    assertThat(single.trackedKeys()).isEqualTo(3);
    Instant minute1 = Instant.parse("2026-12-17T12:01:00Z");
    assertThat(single.check(PlayerRateLimiter.Bucket.PLACEMENT, player, minute1).allowed())
        .isTrue();
    PlayerRateLimiter.Decision denied =
        single.check(PlayerRateLimiter.Bucket.PLACEMENT, player, minute1);
    assertThat(denied.allowed()).isFalse();
    // Prior-minute keys were pruned before the denied decision was evaluated.
    assertThat(single.trackedKeys()).isEqualTo(1);
  }

  @Test
  void hardCapsTrackedKeysUnderSameMinuteBurst() {
    Instant now = Instant.parse("2026-12-17T12:00:10Z");
    for (int i = 0; i < PlayerRateLimiter.MAX_TRACKED_KEYS + 25; i++) {
      assertThat(limiter.check(PlayerRateLimiter.Bucket.READS, UUID.randomUUID(), now).allowed())
          .isTrue();
    }
    assertThat(limiter.trackedKeys()).isEqualTo(PlayerRateLimiter.MAX_TRACKED_KEYS);
    // Existing active player still behaves deterministically within the minute.
    assertThat(limiter.check(PlayerRateLimiter.Bucket.READS, player, now).allowed()).isTrue();
    assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(PlayerRateLimiter.MAX_TRACKED_KEYS);
  }
}
