package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import com.gnovoab.virtualsports.football.sportsbook.auth.InvalidPlayerTokenException;
import com.gnovoab.virtualsports.football.sportsbook.auth.JwksUnavailableException;
import com.gnovoab.virtualsports.football.sportsbook.config.AuthProperties;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * In-memory JWKS cache respecting max-age, ETag/304 and bounded unknown-kid refresh (at most once
 * per configured interval). Fails closed with 401 for unknown kid and 503 when no valid cached key
 * exists while JWKS is unavailable.
 */
public class JwksCache {

  private final JwksFetcher fetcher;
  private final Clock clock;
  private final Duration configuredMaxAge;
  private final Duration unknownKidRefreshInterval;

  private Map<String, RSAPublicKey> keys = Map.of();
  private @Nullable String etag;
  private @Nullable Instant fetchedAt;
  private @Nullable Instant expiresAt;
  private @Nullable Instant lastAttemptAt;
  private @Nullable Instant lastFailedRefreshAt;
  private boolean loaded;

  public JwksCache(JwksFetcher fetcher, Clock clock, AuthProperties properties) {
    this(fetcher, clock, properties.jwksMaxAge(), properties.unknownKidRefreshInterval());
  }

  public JwksCache(
      JwksFetcher fetcher,
      Clock clock,
      Duration configuredMaxAge,
      Duration unknownKidRefreshInterval) {
    this.fetcher = fetcher;
    this.clock = clock;
    this.configuredMaxAge = configuredMaxAge;
    this.unknownKidRefreshInterval = unknownKidRefreshInterval;
  }

  /** Resolves a public key for a kid using the injected Clock, refreshing within bounds. */
  public synchronized RSAPublicKey keyFor(String kid) {
    Instant now = clock.instant();
    boolean fresh = isFresh(now);
    if (!fresh) {
      if (canRetryStaleRefresh(now)) {
        attemptRefresh(now);
      }
      if (!isFresh(now)) {
        throw new JwksUnavailableException("No valid cached JWKS key available");
      }
    }
    RSAPublicKey key = keys.get(kid);
    if (key != null) {
      return key;
    }
    // Unknown kid: at most one bounded refresh per interval per replica.
    if (canAttemptUnknownKidRefresh(now)) {
      attemptRefresh(now);
      key = keys.get(kid);
      if (key != null) {
        return key;
      }
    }
    throw new InvalidPlayerTokenException("Unknown JWKS kid");
  }

  public synchronized void refreshIfStale() {
    Instant now = clock.instant();
    if (!isFresh(now) && canRetryStaleRefresh(now)) {
      attemptRefresh(now);
    }
  }

  private boolean isFresh(Instant now) {
    return loaded && expiresAt != null && now.isBefore(expiresAt);
  }

  private boolean canAttemptUnknownKidRefresh(Instant now) {
    return lastAttemptAt == null || !now.isBefore(lastAttemptAt.plus(unknownKidRefreshInterval));
  }

  private boolean canRetryStaleRefresh(Instant now) {
    return lastFailedRefreshAt == null
        || !now.isBefore(lastFailedRefreshAt.plus(unknownKidRefreshInterval));
  }

  private void attemptRefresh(Instant now) {
    lastAttemptAt = now;
    var fetched = fetcher.fetch(etag);
    if (fetched.isEmpty()) {
      lastFailedRefreshAt = now;
      return;
    }
    FetchedJwks document = fetched.get();
    if (document.notModified()) {
      if (!loaded) {
        return;
      }
      lastFailedRefreshAt = null;
      expiresAt = now.plus(effectiveMaxAge(document.maxAge()));
      fetchedAt = now;
      return;
    }
    lastFailedRefreshAt = null;
    keys = document.keys();
    etag = document.etag();
    expiresAt = now.plus(effectiveMaxAge(document.maxAge()));
    fetchedAt = now;
    loaded = true;
  }

  private Duration effectiveMaxAge(@Nullable Duration headerMaxAge) {
    Duration capped =
        headerMaxAge != null && headerMaxAge.compareTo(configuredMaxAge) < 0
            ? headerMaxAge
            : configuredMaxAge;
    Duration floor =
        configuredMaxAge.compareTo(unknownKidRefreshInterval) < 0
            ? configuredMaxAge
            : unknownKidRefreshInterval;
    return capped.compareTo(floor) < 0 ? floor : capped;
  }

  /** Visible for diagnostics/tests: when the current keys expire. */
  public synchronized @Nullable Instant expiresAt() {
    return expiresAt;
  }

  /** Visible for tests: when the current keys were last fetched. */
  public synchronized @Nullable Instant fetchedAt() {
    return fetchedAt;
  }
}
