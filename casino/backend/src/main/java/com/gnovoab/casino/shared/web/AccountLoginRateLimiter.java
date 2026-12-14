package com.gnovoab.casino.shared.web;

import com.gnovoab.casino.shared.error.CasinoException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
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
  private final SecretKeySpec hmacKey;
  private final FixedWindowCounter counters;

  public AccountLoginRateLimiter(RateLimitProperties properties, Clock clock) {
    this.properties = properties;
    this.counters = new FixedWindowCounter(clock, properties.windowSeconds());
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
    int limit = properties.loginPerAccountPerMinute();
    FixedWindowCounter.Hit hit = counters.hit(accountKey(identifier));
    return new Decision(
        hit.count() <= limit, limit, Math.max(0, limit - hit.count()), hit.resetSeconds());
  }

  /**
   * Checks the account budget, emits the tighter of the per-IP and per-account RateLimit headers,
   * and throws 429 when the account budget is exhausted.
   */
  public void enforce(String identifier, HttpServletRequest request, HttpServletResponse response) {
    Decision decision = check(identifier);
    int ipRemaining =
        request.getAttribute(RateLimitFilter.DECISION_ATTRIBUTE)
                instanceof RateLimitFilter.Decision ip
            ? ip.remaining()
            : Integer.MAX_VALUE;
    if (properties.enabled() && decision.remaining() < ipRemaining) {
      response.setHeader(RateLimitFilter.HEADER_LIMIT, String.valueOf(decision.limit()));
      response.setHeader(RateLimitFilter.HEADER_REMAINING, String.valueOf(decision.remaining()));
      response.setHeader(RateLimitFilter.HEADER_RESET, String.valueOf(decision.resetSeconds()));
    }
    if (!decision.allowed()) {
      throw new CasinoException(
          HttpStatus.TOO_MANY_REQUESTS,
          "RATE_LIMIT_EXCEEDED",
          "Too Many Requests",
          "Rate limit exceeded. Please retry later.",
          decision.resetSeconds());
    }
  }

  public void reset() {
    counters.reset();
  }

  int trackedKeyCount() {
    return counters.size();
  }

  String accountKey(String identifier) {
    // Per code point, matching PostgreSQL libc LOWER(); String.toLowerCase expands U+0130 to two
    // chars, which would key an account differently from the one the database matches.
    String normalized =
        identifier
            .trim()
            .codePoints()
            .map(Character::toLowerCase)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
            .toString();
    try {
      Mac mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(hmacKey);
      return HexFormat.of().formatHex(mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException ex) {
      throw new IllegalStateException("HmacSHA256 unavailable", ex);
    }
  }
}
