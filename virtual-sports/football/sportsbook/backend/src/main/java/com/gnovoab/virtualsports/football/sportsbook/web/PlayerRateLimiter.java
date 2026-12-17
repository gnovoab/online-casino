package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.config.RateLimitProperties;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Fixed-window per-player rate limiter using the injected Clock (in-memory per replica). */
@Component
public class PlayerRateLimiter {

  public enum Bucket {
    PLACEMENT,
    READS
  }

  public record Decision(boolean allowed, int limit, int remaining, int resetSeconds) {}

  /** Hard cap on tracked (bucket, player) keys so a burst cannot grow memory without bound. */
  static final int MAX_TRACKED_KEYS = 10_000;

  private final RateLimitProperties properties;
  private final Map<String, Window> windows = new LinkedHashMap<>(16, 0.75f, true);
  private long lastPrunedMinute = Long.MIN_VALUE;

  public PlayerRateLimiter(RateLimitProperties properties) {
    this.properties = properties;
  }

  public synchronized Decision check(Bucket bucket, UUID playerId, Instant now) {
    int limit =
        bucket == Bucket.PLACEMENT ? properties.placementPerMinute() : properties.readsPerMinute();
    long minute = Math.floorDiv(now.getEpochSecond(), 60L);
    if (minute != lastPrunedMinute) {
      pruneExpired(minute);
      lastPrunedMinute = minute;
    }
    String key = bucket.name() + ":" + playerId;
    Window current = windows.get(key);
    Window updated =
        current == null || current.minute() != minute
            ? new Window(minute, 1)
            : new Window(minute, current.count() + 1);
    windows.put(key, updated);
    if (windows.size() > MAX_TRACKED_KEYS) {
      pruneExpired(minute);
      evictToCap();
    }
    int remaining = Math.max(0, limit - updated.count());
    int resetSeconds = (int) (60L - Math.floorMod(now.getEpochSecond(), 60L));
    boolean allowed = updated.count() <= limit;
    return new Decision(allowed, limit, remaining, resetSeconds);
  }

  /** Test/diagnostic visibility into the bounded tracked-key map. */
  synchronized int trackedKeys() {
    return windows.size();
  }

  private void pruneExpired(long minute) {
    Iterator<Map.Entry<String, Window>> iterator = windows.entrySet().iterator();
    while (iterator.hasNext()) {
      if (iterator.next().getValue().minute() < minute) {
        iterator.remove();
      }
    }
  }

  private void evictToCap() {
    Iterator<Map.Entry<String, Window>> iterator = windows.entrySet().iterator();
    while (windows.size() > MAX_TRACKED_KEYS && iterator.hasNext()) {
      iterator.next();
      iterator.remove();
    }
  }

  private record Window(long minute, int count) {}
}
