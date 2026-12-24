package com.gnovoab.casino.shared.web;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fixed-window hit counter shared by the per-IP and per-account rate limiters.
 *
 * <p>A window never moves backwards: a late request that observed an older clock reading is counted
 * in the newer window already stored for the key, so a boundary race cannot reset a budget.
 */
public final class FixedWindowCounter {

  private final Clock clock;
  private final long windowSeconds;
  private final ConcurrentHashMap<String, WindowCounter> counters = new ConcurrentHashMap<>();
  private final AtomicLong lastCleanupWindow = new AtomicLong(Long.MIN_VALUE);

  public FixedWindowCounter(Clock clock, long windowSeconds) {
    this.clock = clock;
    this.windowSeconds = windowSeconds;
  }

  /** Result of one hit: the count in the key's current window and seconds until it resets. */
  public record Hit(int count, long resetSeconds) {}

  public Hit hit(String key) {
    long nowEpochSec = clock.instant().getEpochSecond();
    long windowStart = (nowEpochSec / windowSeconds) * windowSeconds;

    evictExpiredWindowsIfRolledOver(windowStart);

    WindowCounter counter =
        counters.compute(
            key,
            (k, existing) ->
                existing == null || existing.windowStart() < windowStart
                    ? new WindowCounter(windowStart, 1)
                    : new WindowCounter(existing.windowStart(), existing.count() + 1));
    long resetSeconds = Math.max(1L, (counter.windowStart() + windowSeconds) - nowEpochSec);
    return new Hit(counter.count(), resetSeconds);
  }

  public void reset() {
    counters.clear();
    lastCleanupWindow.set(Long.MIN_VALUE);
  }

  public int size() {
    return counters.size();
  }

  private void evictExpiredWindowsIfRolledOver(long currentWindowStart) {
    long previous = lastCleanupWindow.get();
    if (currentWindowStart > previous
        && lastCleanupWindow.compareAndSet(previous, currentWindowStart)) {
      counters.entrySet().removeIf(entry -> entry.getValue().windowStart() < currentWindowStart);
    }
  }

  private record WindowCounter(long windowStart, int count) {}
}
