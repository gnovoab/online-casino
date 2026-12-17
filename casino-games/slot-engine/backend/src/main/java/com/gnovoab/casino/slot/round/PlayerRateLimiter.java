package com.gnovoab.casino.slot.round;

import com.gnovoab.casino.slot.shared.RateLimitSnapshot;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Per-verified-player fixed-window rate limiter keyed by the JWT {@code sub} (post-auth,
 * pre-persistence). Default 120 requests/minute; time comes from the injected {@link Clock}.
 */
public final class PlayerRateLimiter {

  private final Clock clock;
  private final int limitPerMinute;
  private final long windowSeconds;
  private final Map<UUID, WindowState> windows = new HashMap<>();

  public PlayerRateLimiter(Clock clock, int limitPerMinute) {
    this(clock, limitPerMinute, 60L);
  }

  public PlayerRateLimiter(Clock clock, int limitPerMinute, long windowSeconds) {
    if (limitPerMinute <= 0) {
      throw new IllegalArgumentException("limitPerMinute must be positive");
    }
    if (windowSeconds <= 0L) {
      throw new IllegalArgumentException("windowSeconds must be positive");
    }
    this.clock = clock;
    this.limitPerMinute = limitPerMinute;
    this.windowSeconds = windowSeconds;
  }

  public synchronized Decision tryAcquire(UUID playerId) {
    long nowEpochSecond = clock.instant().getEpochSecond();
    long windowStart = nowEpochSecond - Math.floorMod(nowEpochSecond, windowSeconds);
    WindowState state = windows.get(playerId);
    if (state == null || state.windowStart != windowStart) {
      state = new WindowState(windowStart, 0);
      windows.put(playerId, state);
    }
    long secondsToReset = windowStart + windowSeconds - nowEpochSecond;
    int resetSeconds = (int) Math.max(0L, secondsToReset);
    if (state.count >= limitPerMinute) {
      return new Decision(false, new RateLimitSnapshot(limitPerMinute, 0, resetSeconds));
    }
    state.count++;
    int remaining = Math.max(0, limitPerMinute - state.count);
    return new Decision(true, new RateLimitSnapshot(limitPerMinute, remaining, resetSeconds));
  }

  public record Decision(boolean allowed, RateLimitSnapshot snapshot) {}

  private static final class WindowState {
    private final long windowStart;
    private int count;

    private WindowState(long windowStart, int count) {
      this.windowStart = windowStart;
      this.count = count;
    }
  }
}
