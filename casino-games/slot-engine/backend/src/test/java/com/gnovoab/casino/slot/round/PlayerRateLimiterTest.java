package com.gnovoab.casino.slot.round;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.testsupport.MutableClock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("PlayerRateLimiter — per-player fixed window")
class PlayerRateLimiterTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");

  @Test
  @DisplayName("Enforces the limit per player and exposes remaining/reset headers")
  void enforcesPerPlayerLimit() {
    MutableClock clock = new MutableClock(T0);
    PlayerRateLimiter limiter = new PlayerRateLimiter(clock, 2);
    UUID playerA = UUID.randomUUID();
    UUID playerB = UUID.randomUUID();

    PlayerRateLimiter.Decision first = limiter.tryAcquire(playerA);
    assertThat(first.allowed()).isTrue();
    assertThat(first.snapshot().limit()).isEqualTo(2);
    assertThat(first.snapshot().remaining()).isEqualTo(1);
    assertThat(first.snapshot().resetSeconds()).isEqualTo(60);

    PlayerRateLimiter.Decision second = limiter.tryAcquire(playerA);
    assertThat(second.allowed()).isTrue();
    assertThat(second.snapshot().remaining()).isZero();

    PlayerRateLimiter.Decision rejected = limiter.tryAcquire(playerA);
    assertThat(rejected.allowed()).isFalse();
    assertThat(rejected.snapshot().remaining()).isZero();
    assertThat(rejected.snapshot().resetSeconds()).isEqualTo(60);

    assertThat(limiter.tryAcquire(playerB).allowed()).isTrue();
  }

  @Test
  @DisplayName("Resets at the next fixed window boundary using the injected clock")
  void resetsAtWindowBoundary() {
    MutableClock clock = new MutableClock(T0);
    PlayerRateLimiter limiter = new PlayerRateLimiter(clock, 1, 10L);
    UUID player = UUID.randomUUID();
    assertThat(limiter.tryAcquire(player).allowed()).isTrue();
    assertThat(limiter.tryAcquire(player).allowed()).isFalse();

    clock.advanceSeconds(9);
    PlayerRateLimiter.Decision stillBlocked = limiter.tryAcquire(player);
    assertThat(stillBlocked.allowed()).isFalse();
    assertThat(stillBlocked.snapshot().resetSeconds()).isEqualTo(1);

    clock.advanceSeconds(1);
    PlayerRateLimiter.Decision reset = limiter.tryAcquire(player);
    assertThat(reset.allowed()).isTrue();
    assertThat(reset.snapshot().remaining()).isZero();
    assertThat(reset.snapshot().resetSeconds()).isEqualTo(10);
  }

  @Test
  @DisplayName("Prunes stale windows and bounds tracked players with oldest-entry eviction")
  void prunesAndBoundsTrackedPlayers() {
    MutableClock clock = new MutableClock(T0);
    PlayerRateLimiter limiter = new PlayerRateLimiter(clock, 1, 60L, 2);
    UUID a = UUID.fromString("00000000-0000-0000-0000-000000000001");
    UUID b = UUID.fromString("00000000-0000-0000-0000-000000000002");
    UUID c = UUID.fromString("00000000-0000-0000-0000-000000000003");

    assertThat(limiter.tryAcquire(a).allowed()).isTrue();
    assertThat(limiter.tryAcquire(b).allowed()).isTrue();
    assertThat(limiter.trackedPlayers()).isEqualTo(2);
    // At capacity, adding c evicts oldest a; c gets a fresh window.
    assertThat(limiter.tryAcquire(c).allowed()).isTrue();
    assertThat(limiter.trackedPlayers()).isEqualTo(2);
    assertThat(limiter.tryAcquire(a).allowed()).isTrue();
    assertThat(limiter.trackedPlayers()).isEqualTo(2);
    assertThat(limiter.tryAcquire(a).allowed()).isFalse();

    // At next window rollover stale entries are pruned back to only active players.
    clock.advanceSeconds(60);
    assertThat(limiter.tryAcquire(a).allowed()).isTrue();
    assertThat(limiter.trackedPlayers()).isEqualTo(1);
  }

  @Test
  @DisplayName("Rejects non-positive limit and window")
  void rejectsInvalidConfiguration() {
    MutableClock clock = new MutableClock(T0);
    assertThatThrownBy(() -> new PlayerRateLimiter(clock, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PlayerRateLimiter(clock, -1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PlayerRateLimiter(clock, 10, 0))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PlayerRateLimiter(clock, 10, -2))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PlayerRateLimiter(clock, 10, 60, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
