package com.gnovoab.casino.slot.auth;

import com.gnovoab.casino.slot.shared.SlotMetrics;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Per-replica in-memory casino JWKS cache honoring {@code Cache-Control: max-age} and ETag {@code
 * If-None-Match}, with single-flight refreshes and a bounded unknown-{@code kid} refresh (at most
 * one fetch per cooldown window). Time is always read through the injected {@link Clock}.
 */
public final class JwksCache {

  private static final String CACHE_HIT = "cache_hit";
  private static final String REFRESH = "refresh";
  private static final String UNKNOWN_KID = "unknown_kid";
  private static final String UNAVAILABLE = "unavailable";

  private final JwksFetcher fetcher;
  private final Clock clock;
  private final Duration defaultMaxAge;
  private final Duration unknownKidCooldown;
  private final SlotMetrics metrics;
  private final Object refreshLock = new Object();

  private volatile @Nullable Snapshot snapshot;
  private @Nullable Instant lastFetchAt;
  private boolean lastRefreshSucceeded;

  public JwksCache(
      JwksFetcher fetcher,
      Clock clock,
      Duration defaultMaxAge,
      Duration unknownKidCooldown,
      SlotMetrics metrics) {
    if (defaultMaxAge.isNegative() || defaultMaxAge.isZero()) {
      throw new IllegalArgumentException("defaultMaxAge must be positive");
    }
    if (unknownKidCooldown.isNegative() || unknownKidCooldown.isZero()) {
      throw new IllegalArgumentException("unknownKidCooldown must be positive");
    }
    this.fetcher = fetcher;
    this.clock = clock;
    this.defaultMaxAge = defaultMaxAge;
    this.unknownKidCooldown = unknownKidCooldown;
    this.metrics = metrics;
  }

  /** Best-effort startup warmup; failures leave the cache empty and are counted as unavailable. */
  public void warmUp() {
    synchronized (refreshLock) {
      Instant now = clock.instant();
      Snapshot current = snapshot;
      if (current != null && current.isValid(now)) {
        return;
      }
      refreshLocked(current, now);
    }
  }

  public JwksKeyLookup lookup(String kid) {
    Snapshot current = snapshot;
    Instant now = clock.instant();
    if (current != null && current.isValid(now)) {
      RSAPublicKey key = current.keys.get(kid);
      if (key != null) {
        metrics.recordJwksOutcome(CACHE_HIT);
        return new JwksKeyLookup.Found(key);
      }
    }
    synchronized (refreshLock) {
      now = clock.instant();
      current = snapshot;
      if (current != null && current.isValid(now)) {
        RSAPublicKey cached = current.keys.get(kid);
        if (cached != null) {
          metrics.recordJwksOutcome(CACHE_HIT);
          return new JwksKeyLookup.Found(cached);
        }
        return unknownKidLookupLocked(current, kid, now);
      }
      return dueRefreshLookupLocked(current, kid, now);
    }
  }

  private JwksKeyLookup unknownKidLookupLocked(Snapshot current, String kid, Instant now) {
    if (lastFetchAt != null && now.isBefore(lastFetchAt.plus(unknownKidCooldown))) {
      if (!lastRefreshSucceeded) {
        metrics.recordJwksOutcome(UNAVAILABLE);
        return new JwksKeyLookup.Unavailable();
      }
      metrics.recordJwksOutcome(UNKNOWN_KID);
      return new JwksKeyLookup.Unknown();
    }
    Snapshot refreshed = refreshLocked(current, now);
    if (refreshed == null) {
      return new JwksKeyLookup.Unavailable();
    }
    RSAPublicKey key = refreshed.keys.get(kid);
    if (key != null) {
      return new JwksKeyLookup.Found(key);
    }
    metrics.recordJwksOutcome(UNKNOWN_KID);
    return new JwksKeyLookup.Unknown();
  }

  private JwksKeyLookup dueRefreshLookupLocked(
      @Nullable Snapshot current, String kid, Instant now) {
    if (lastFetchAt != null
        && !lastRefreshSucceeded
        && now.isBefore(lastFetchAt.plus(unknownKidCooldown))) {
      metrics.recordJwksOutcome(UNAVAILABLE);
      return new JwksKeyLookup.Unavailable();
    }
    Snapshot refreshed = refreshLocked(current, now);
    if (refreshed == null) {
      return new JwksKeyLookup.Unavailable();
    }
    RSAPublicKey key = refreshed.keys.get(kid);
    if (key != null) {
      return new JwksKeyLookup.Found(key);
    }
    metrics.recordJwksOutcome(UNKNOWN_KID);
    return new JwksKeyLookup.Unknown();
  }

  /**
   * Single-flight conditional refresh. Returns the valid snapshot after success, or {@code null}
   * when the fetch failed (including an unusable 304 without prior state).
   */
  private @Nullable Snapshot refreshLocked(@Nullable Snapshot current, Instant now) {
    lastFetchAt = now;
    JwksFetchResult result = fetcher.fetch(current == null ? null : current.etag);
    if (result instanceof JwksFetchResult.Found found) {
      Duration ttl = ttl(found.maxAgeSeconds());
      Snapshot updated = new Snapshot(Map.copyOf(found.keys()), found.etag(), now.plus(ttl));
      snapshot = updated;
      lastRefreshSucceeded = true;
      metrics.recordJwksOutcome(REFRESH);
      return updated;
    }
    if (result instanceof JwksFetchResult.NotModified notModified && current != null) {
      Duration ttl = ttl(notModified.maxAgeSeconds());
      String etag = notModified.etag() != null ? notModified.etag() : current.etag;
      Snapshot updated = new Snapshot(current.keys, etag, now.plus(ttl));
      snapshot = updated;
      lastRefreshSucceeded = true;
      metrics.recordJwksOutcome(REFRESH);
      return updated;
    }
    lastRefreshSucceeded = false;
    metrics.recordJwksOutcome(UNAVAILABLE);
    return null;
  }

  private Duration ttl(@Nullable Long maxAgeSeconds) {
    if (maxAgeSeconds == null || maxAgeSeconds <= 0L) {
      return defaultMaxAge;
    }
    return Duration.ofSeconds(maxAgeSeconds);
  }

  private record Snapshot(
      Map<String, RSAPublicKey> keys, @Nullable String etag, Instant expiresAt) {
    private boolean isValid(Instant now) {
      return now.isBefore(expiresAt);
    }
  }
}
