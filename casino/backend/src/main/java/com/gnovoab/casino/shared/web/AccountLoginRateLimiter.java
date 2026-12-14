package com.gnovoab.casino.shared.web;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Per-account login rate limit (AC-NFR-1).
 *
 * <p>Invoked by {@code AuthController.login} on the already-validated {@code identifier}, so the
 * limit is keyed on exactly what bean validation accepted (no second body parser to mismatch) and
 * runs before any database or BCrypt work, preserving AC-LOG-9 timing parity. The per-IP limit in
 * {@link RateLimitFilter} still runs first, so an IP-rejected request never consumes this budget.
 *
 * <p>The identifier is normalized like {@code AuthService.login} matches accounts (trimmed,
 * case-insensitive) and keyed with HMAC-SHA256 under a random per-process 256-bit key, so raw
 * emails/usernames are never held as map keys and the in-memory keys cannot be precomputed or
 * brute-forced offline from a heap dump.
 */
@Component
public class AccountLoginRateLimiter {

  private static final String HMAC_ALGORITHM = "HmacSHA256";

  private final RateLimitProperties properties;
  private final Clock clock;
  private final SecretKeySpec hmacKey;
  private final ConcurrentHashMap<String, WindowCounter> counters = new ConcurrentHashMap<>();
  private final AtomicLong lastCleanupWindow = new AtomicLong(Long.MIN_VALUE);

  public AccountLoginRateLimiter(RateLimitProperties properties, Clock clock) {
    this.properties = properties;
    this.clock = clock;
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    this.hmacKey = new SecretKeySpec(key, HMAC_ALGORITHM);
  }

  /** Outcome of one account-limit check. {@code remaining} is clamped to zero. */
  public record Decision(boolean allowed, int limit, int remaining, long resetSeconds) {}

  /**
   * Counts one login attempt for the account and reports the budget. When rate limiting is disabled
   * the decision is always allowed with an unbounded {@code remaining}.
   */
  public Decision check(String identifier) {
    if (!properties.enabled()) {
      return new Decision(true, Integer.MAX_VALUE, Integer.MAX_VALUE, 0L);
    }
    long windowSeconds = properties.windowSeconds();
    long nowEpochSec = clock.instant().getEpochSecond();
    long windowStart = (nowEpochSec / windowSeconds) * windowSeconds;
    long resetSeconds = Math.max(1L, (windowStart + windowSeconds) - nowEpochSec);

    evictExpiredWindowsIfRolledOver(windowStart);

    int limit = properties.loginPerAccountPerMinute();
    int count =
        counters
            .compute(
                accountKey(identifier),
                (k, existing) ->
                    existing == null || existing.windowStart() != windowStart
                        ? new WindowCounter(windowStart, 1)
                        : new WindowCounter(windowStart, existing.count() + 1))
            .count();
    return new Decision(count <= limit, limit, Math.max(0, limit - count), resetSeconds);
  }

  public void reset() {
    counters.clear();
    lastCleanupWindow.set(Long.MIN_VALUE);
  }

  int trackedKeyCount() {
    return counters.size();
  }

  String accountKey(String identifier) {
    String normalized = identifier.trim().toLowerCase(Locale.ROOT);
    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(hmacKey);
      return HexFormat.of().formatHex(mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("HmacSHA256 unavailable", ex);
    }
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
