package com.gnovoab.casino.slot.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.shared.SlotMetrics;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("JwksCache — max-age/ETag cache, bounded unknown-kid refresh, fail-closed")
class JwksCacheTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");

  private final KeyPair keyPair = RsaTestSupport.sharedKeyPair();
  private final RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
  private final MutableClock clock = new MutableClock(T0);
  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
  private final SlotMetrics metrics = new SlotMetrics(meterRegistry);

  private JwksCache cache(JwksFetcher fetcher) {
    return new JwksCache(fetcher, clock, Duration.ofSeconds(300), Duration.ofSeconds(30), metrics);
  }

  private Map<String, RSAPublicKey> keys(String kid) {
    return Map.of(kid, publicKey);
  }

  @Test
  @DisplayName("Cold fetch populates the cache; hits within max-age do not refetch")
  void coldFetchAndCacheHit() {
    FakeFetcher fetcher = new FakeFetcher(new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L));
    JwksCache cache = cache(fetcher);

    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(100);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);

    assertThat(fetcher.calls).isEqualTo(1);
    assertThat(fetcher.etags).containsExactly((String) null);
    assertThat(meterRegistry.get("slot.jwks.requests").tag("outcome", "refresh").counter().count())
        .isEqualTo(1.0);
    assertThat(
            meterRegistry.get("slot.jwks.requests").tag("outcome", "cache_hit").counter().count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("Expiry sends If-None-Match and 304 extends the cache without losing keys")
  void conditionalRefreshOnExpiry() {
    FakeFetcher fetcher =
        new FakeFetcher(
            new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L),
            new JwksFetchResult.NotModified("\"e2\"", 60L));
    JwksCache cache = cache(fetcher);

    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(300);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(59);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(1);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);

    assertThat(fetcher.etags).containsExactly(null, "\"e1\"", "\"e2\"");
    assertThat(fetcher.calls).isEqualTo(3);
  }

  @Test
  @DisplayName("NotModified with null etag/max-age keeps prior etag and default max-age")
  void notModifiedNullFieldsFallback() {
    FakeFetcher fetcher =
        new FakeFetcher(
            new JwksFetchResult.Found(keys("k1"), "\"e1\"", null),
            new JwksFetchResult.NotModified(null, null));
    JwksCache cache = cache(fetcher);

    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(300);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(299);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);

    assertThat(fetcher.etags).containsExactly(null, "\"e1\"");
    assertThat(fetcher.calls).isEqualTo(2);
  }

  @Test
  @DisplayName("Non-positive max-age falls back to default cache TTL")
  void maxAgeEdgeCases() {
    FakeFetcher negative = new FakeFetcher(new JwksFetchResult.Found(keys("k1"), "\"e1\"", -5L));
    JwksCache cache = cache(negative);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(299);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    assertThat(negative.calls).isEqualTo(1);

    MutableClock zeroClock = new MutableClock(T0);
    FakeFetcher zero =
        new FakeFetcher(
            new JwksFetchResult.Found(keys("k1"), "\"e1\"", 0L),
            new JwksFetchResult.Found(keys("k1"), "\"e2\"", 0L));
    JwksCache zeroCache =
        new JwksCache(zero, zeroClock, Duration.ofSeconds(300), Duration.ofSeconds(30), metrics);
    assertThat(zeroCache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    zeroClock.advanceSeconds(299);
    assertThat(zeroCache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    assertThat(zero.calls).isEqualTo(1);
    zeroClock.advanceSeconds(1);
    assertThat(zeroCache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    assertThat(zero.calls).isEqualTo(2);
  }

  @Test
  @DisplayName("Cold fetch failure fails closed with Unavailable and bounds retries within 30s")
  void coldFailureFailsClosed() {
    FakeFetcher fetcher = new FakeFetcher(JwksFetchResult.Failure.INSTANCE);
    JwksCache cache = cache(fetcher);

    cache.warmUp();
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Unavailable.class);
    assertThat(cache.lookup("k2")).isInstanceOf(JwksKeyLookup.Unavailable.class);
    assertThat(fetcher.calls).isEqualTo(1);
    assertThat(
            meterRegistry.get("slot.jwks.requests").tag("outcome", "unavailable").counter().count())
        .isEqualTo(3.0);

    clock.advanceSeconds(30);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Unavailable.class);
    assertThat(fetcher.calls).isEqualTo(2);
  }

  @Test
  @DisplayName("Successful warmup is skipped by later warmup and served from cache")
  void successfulWarmupIsCached() {
    FakeFetcher fetcher = new FakeFetcher(new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L));
    JwksCache cache = cache(fetcher);
    cache.warmUp();
    cache.warmUp();
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    assertThat(fetcher.calls).isEqualTo(1);
  }

  @Test
  @DisplayName("Warmup receiving 304 without prior state is treated as unavailable")
  void warmupNotModifiedWithoutState() {
    FakeFetcher fetcher = new FakeFetcher(new JwksFetchResult.NotModified("\"e\"", 60L));
    JwksCache cache = cache(fetcher);
    cache.warmUp();
    assertThat(
            meterRegistry.get("slot.jwks.requests").tag("outcome", "unavailable").counter().count())
        .isEqualTo(1.0);
  }

  @Test
  @DisplayName("Expired cache refresh failure fails closed with Unavailable (no stale keys)")
  void expiredRefreshFailureFailsClosed() {
    FakeFetcher fetcher =
        new FakeFetcher(
            new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L),
            JwksFetchResult.Failure.INSTANCE);
    JwksCache cache = cache(fetcher);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(301);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Unavailable.class);
    assertThat(fetcher.calls).isEqualTo(2);
  }

  @Test
  @DisplayName("Unknown kid triggers at most one refresh per 30s cooldown window")
  void unknownKidBoundedRefresh() {
    FakeFetcher fetcher =
        new FakeFetcher(
            new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L),
            new JwksFetchResult.Found(keys("k2"), "\"e2\"", 300L),
            new JwksFetchResult.Found(keys("k2"), "\"e3\"", 300L));
    JwksCache cache = cache(fetcher);

    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(1);
    // Within 30s of the cold refresh: still unknown without another fetch.
    assertThat(cache.lookup("unknown")).isInstanceOf(JwksKeyLookup.Unknown.class);
    assertThat(fetcher.calls).isEqualTo(1);
    assertThat(
            meterRegistry.get("slot.jwks.requests").tag("outcome", "unknown_kid").counter().count())
        .isEqualTo(1.0);

    clock.advanceSeconds(29);
    // Exactly at cooldown boundary: one refresh is allowed and discovers k2.
    assertThat(cache.lookup("k2")).isInstanceOf(JwksKeyLookup.Found.class);
    assertThat(fetcher.calls).isEqualTo(2);
    assertThat(fetcher.etags).containsExactly(null, "\"e1\"");

    // New unknown kid shortly after: no extra refresh within 30s.
    clock.advanceSeconds(1);
    assertThat(cache.lookup("unknown-again")).isInstanceOf(JwksKeyLookup.Unknown.class);
    assertThat(fetcher.calls).isEqualTo(2);

    // After cooldown, refresh happens but kid still unknown -> Unknown, not Found.
    clock.advanceSeconds(30);
    assertThat(cache.lookup("k3")).isInstanceOf(JwksKeyLookup.Unknown.class);
    assertThat(fetcher.calls).isEqualTo(3);
  }

  @Test
  @DisplayName("Unknown kid conditional 304 refresh keeps existing keys and reports Unknown")
  void unknownKidNotModified() {
    FakeFetcher fetcher =
        new FakeFetcher(
            new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L),
            new JwksFetchResult.NotModified("\"e1\"", 300L));
    JwksCache cache = cache(fetcher);

    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(30);
    assertThat(cache.lookup("missing")).isInstanceOf(JwksKeyLookup.Unknown.class);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    assertThat(fetcher.calls).isEqualTo(2);
  }

  @Test
  @DisplayName("Unknown kid refresh failure fails closed with Unavailable")
  void unknownKidRefreshFailureFailsClosed() {
    FakeFetcher fetcher =
        new FakeFetcher(
            new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L),
            JwksFetchResult.Failure.INSTANCE);
    JwksCache cache = cache(fetcher);

    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(31);
    assertThat(cache.lookup("k2")).isInstanceOf(JwksKeyLookup.Unavailable.class);
    // Within cooldown a failed unknown-kid refresh keeps failing closed without another fetch.
    assertThat(cache.lookup("k2")).isInstanceOf(JwksKeyLookup.Unavailable.class);
    assertThat(fetcher.calls).isEqualTo(2);
    // A known cached key remains usable while the unknown-kid refresh is cooling down.
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
  }

  @Test
  @DisplayName("Concurrent unknown-kid lookups share a single in-flight refresh")
  void concurrentUnknownKidSingleFlight() throws Exception {
    CountDownLatch fetchStarted = new CountDownLatch(1);
    CountDownLatch allowFetch = new CountDownLatch(1);
    JwksFetcher fetcher =
        etag -> {
          if (etag == null) {
            return new JwksFetchResult.Found(keys("k1"), "\"e1\"", 300L);
          }
          fetchStarted.countDown();
          try {
            if (!allowFetch.await(5, TimeUnit.SECONDS)) {
              throw new IllegalStateException("timeout");
            }
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
          }
          return new JwksFetchResult.Found(
              Map.of("k1", publicKey, "k2", publicKey), "\"e2\"", 300L);
        };
    JwksCache cache = cache(fetcher);
    assertThat(cache.lookup("k1")).isInstanceOf(JwksKeyLookup.Found.class);
    clock.advanceSeconds(31);

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<JwksKeyLookup> first = pool.submit(() -> cache.lookup("missing"));
      assertThat(fetchStarted.await(5, TimeUnit.SECONDS)).isTrue();
      Future<JwksKeyLookup> second = pool.submit(() -> cache.lookup("missing"));
      Thread.sleep(100);
      allowFetch.countDown();
      assertThat(first.get(5, TimeUnit.SECONDS)).isInstanceOf(JwksKeyLookup.Unknown.class);
      assertThat(second.get(5, TimeUnit.SECONDS)).isInstanceOf(JwksKeyLookup.Unknown.class);
    } finally {
      allowFetch.countDown();
      pool.shutdownNow();
    }
    double refreshCount =
        meterRegistry.get("slot.jwks.requests").tag("outcome", "refresh").counter().count();
    assertThat(refreshCount).isEqualTo(2.0);
  }

  @Test
  @DisplayName("Rejects non-positive cache bounds")
  void rejectsInvalidBounds() {
    JwksFetcher fetcher = new FakeFetcher(JwksFetchResult.Failure.INSTANCE);
    assertThatThrownBy(
            () -> new JwksCache(fetcher, clock, Duration.ZERO, Duration.ofSeconds(30), metrics))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () -> new JwksCache(fetcher, clock, Duration.ofSeconds(300), Duration.ZERO, metrics))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static final class FakeFetcher implements JwksFetcher {
    private final Deque<JwksFetchResult> results = new ArrayDeque<>();
    private int calls;
    private final java.util.List<@Nullable String> etags = new java.util.ArrayList<>();

    private FakeFetcher(JwksFetchResult... results) {
      for (JwksFetchResult result : results) {
        this.results.add(result);
      }
    }

    @Override
    public JwksFetchResult fetch(@Nullable String etag) {
      calls++;
      etags.add(etag);
      if (results.isEmpty()) {
        return JwksFetchResult.Failure.INSTANCE;
      }
      return results.size() == 1 ? results.peek() : results.removeFirst();
    }
  }
}
