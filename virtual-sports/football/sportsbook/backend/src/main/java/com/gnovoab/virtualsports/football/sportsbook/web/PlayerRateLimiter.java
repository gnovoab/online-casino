package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.config.RateLimitProperties;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Fixed-window per-player rate limiter using the injected Clock (in-memory per replica). */
@Component
public class PlayerRateLimiter {

  public enum Bucket {
    PLACEMENT,
    READS
  }

  public record Decision(boolean allowed, int limit, int remaining, int resetSeconds) {}

  private final RateLimitProperties properties;
  private final Map<String, Window> windows = new ConcurrentHashMap<>();

  public PlayerRateLimiter(RateLimitProperties properties) {
    this.properties = properties;
  }

  public Decision check(Bucket bucket, UUID playerId, Instant now) {
    int limit =
        bucket == Bucket.PLACEMENT ? properties.placementPerMinute() : properties.readsPerMinute();
    long minute = Math.floorDiv(now.getEpochSecond(), 60L);
    String key = bucket.name() + ":" + playerId;
    Window updated =
        windows.compute(
            key,
            (ignored, current) -> {
              if (current == null || current.minute() != minute) {
                return new Window(minute, 1);
              }
              return new Window(minute, current.count() + 1);
            });
    int remaining = Math.max(0, limit - updated.count());
    int resetSeconds = (int) (60L - Math.floorMod(now.getEpochSecond(), 60L));
    boolean allowed = updated.count() <= limit;
    if (allowed && windows.size() > 10_000) {
      windows.entrySet().removeIf(entry -> entry.getValue().minute() < minute);
    }
    return new Decision(allowed, limit, remaining, resetSeconds);
  }

  private record Window(long minute, int count) {}
}
