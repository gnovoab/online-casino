package com.gnovoab.virtualsports.football.engine.snapshot.security;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/** Per-reader fixed one-minute window rate limiter driven by the injected {@link Clock}. */
public final class SnapshotRateLimiter {

  private static final long WINDOW_SECONDS = 60L;

  private final int limit;
  private final Clock clock;
  private final ConcurrentHashMap<String, WindowState> windows = new ConcurrentHashMap<>();

  public SnapshotRateLimiter(SnapshotProperties properties, Clock clock) {
    this.limit = properties.rateLimitPerMinute();
    this.clock = clock;
  }

  public RateLimitDecision tryAcquire(String readerId) {
    if (readerId == null || readerId.isBlank()) {
      throw new IllegalArgumentException("readerId must not be blank");
    }
    long nowSecond = clock.instant().getEpochSecond();
    long windowIndex = Math.floorDiv(nowSecond, WINDOW_SECONDS);
    long resetSeconds = ((windowIndex + 1) * WINDOW_SECONDS) - nowSecond;
    WindowState state = windows.computeIfAbsent(readerId, key -> new WindowState());
    synchronized (state) {
      if (state.windowIndex != windowIndex) {
        state.windowIndex = windowIndex;
        state.count = 0;
      }
      if (state.count >= limit) {
        return new RateLimitDecision(false, limit, 0, resetSeconds);
      }
      state.count++;
      return new RateLimitDecision(true, limit, limit - state.count, resetSeconds);
    }
  }

  public record RateLimitDecision(boolean allowed, int limit, int remaining, long resetSeconds) {}

  private static final class WindowState {
    private long windowIndex = Long.MIN_VALUE;
    private int count;
  }
}
