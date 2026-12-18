package com.gnovoab.casino.slot.round;

import com.gnovoab.casino.slot.shared.RateLimitSnapshot;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Per-verified-player fixed-window rate limiter keyed by the JWT {@code sub} (post-auth,
 * pre-persistence). Default 120 requests/minute; time comes from the injected {@link Clock}.
 *
 * <p>This budget is process-local/per replica (no shared store). Stale windows are pruned at window
 * rollover and the tracked-player map is bounded; at capacity the oldest entry is evicted.
 */
public final class PlayerRateLimiter {

  private static final int DEFAULT_MAX_TRACKED_PLAYERS = 10_000;

  private final Clock clock;
  private final int limitPerMinute;
  private final long windowSeconds;
  private final int maxTrackedPlayers;
  private final Map<UUID, WindowState> windows = new LinkedHashMap<>();
  private long lastPrunedWindowStart = Long.MIN_VALUE;

  public PlayerRateLimiter(Clock clock, int limitPerMinute) {
    this(clock, limitPerMinute, 60L, DEFAULT_MAX_TRACKED_PLAYERS);
  }

  public PlayerRateLimiter(Clock clock, int limitPerMinute, long windowSeconds) {
    this(clock, limitPerMinute, windowSeconds, DEFAULT_MAX_TRACKED_PLAYERS);
  }

  PlayerRateLimiter(Clock clock, int limitPerMinute, long windowSeconds, int maxTrackedPlayers) {
    if (limitPerMinute <= 0) {
      throw new IllegalArgumentException("limitPerMinute must be positive");
    }
    if (windowSeconds <= 0L) {
      throw new IllegalArgumentException("windowSeconds must be positive");
    }
    if (maxTrackedPlayers <= 0) {
      throw new IllegalArgumentException("maxTrackedPlayers must be positive");
    }
    this.clock = clock;
    this.limitPerMinute = limitPerMinute;
    this.windowSeconds = windowSeconds;
    this.maxTrackedPlayers = maxTrackedPlayers;
  }

  public synchronized Decision tryAcquire(UUID playerId) {
    long nowEpochSecond = clock.instant().getEpochSecond();
    long windowStart = nowEpochSecond - Math.floorMod(nowEpochSecond, windowSeconds);
    if (windowStart != lastPrunedWindowStart) {
      windows.entrySet().removeIf(entry -> entry.getValue().windowStart != windowStart);
      lastPrunedWindowStart = windowStart;
    }
    WindowState state = windows.get(playerId);
    if (state == null) {
      if (windows.size() >= maxTrackedPlayers) {
        UUID oldest = windows.keySet().iterator().next();
        windows.remove(oldest);
      }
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

  int trackedPlayers() {
    return windows.size();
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
