package com.gnovoab.virtualsports.football.sportsbook.shared;

import java.time.Duration;
import org.jspecify.annotations.Nullable;

/** Strict delta-seconds Retry-After parsing and bounded backoff clamp shared by HTTP clients. */
public final class RetryAfter {

  private RetryAfter() {}

  public static @Nullable Integer parseSeconds(@Nullable String raw) {
    if (raw == null) {
      return null;
    }
    String trimmed = raw.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    try {
      long seconds = Long.parseLong(trimmed);
      if (seconds < 0) {
        return null;
      }
      return seconds > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) seconds;
    } catch (NumberFormatException ex) {
      return null;
    }
  }

  public static @Nullable Duration clamp(@Nullable Integer retryAfterSeconds, Duration maxBackoff) {
    if (retryAfterSeconds == null || retryAfterSeconds <= 0) {
      return null;
    }
    Duration requested = Duration.ofSeconds(retryAfterSeconds);
    return requested.compareTo(maxBackoff) > 0 ? maxBackoff : requested;
  }
}
