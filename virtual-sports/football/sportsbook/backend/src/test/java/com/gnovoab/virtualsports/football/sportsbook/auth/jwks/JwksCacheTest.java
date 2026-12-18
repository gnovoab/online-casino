package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.auth.InvalidPlayerTokenException;
import com.gnovoab.virtualsports.football.sportsbook.auth.JwksUnavailableException;
import com.gnovoab.virtualsports.football.sportsbook.support.MutableClock;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class JwksCacheTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:00:00Z"));
  private final KeyPair pair = TestKeys.rsa();
  private final KeyPair second = TestKeys.rsa();

  @Test
  void cachesKeysWithinMaxAgeAndHonorsMaxAgeFromResponse() {
    List<String> etags = new ArrayList<>();
    int[] calls = {0};
    JwksCache cache =
        new JwksCache(
            etag -> {
              calls[0]++;
              etags.add(etag);
              return Optional.of(
                  new FetchedJwks(
                      Map.of("kid-1", (RSAPublicKey) pair.getPublic()),
                      "\"v1\"",
                      Duration.ofSeconds(10),
                      false));
            },
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(5));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(cache.fetchedAt()).isEqualTo(clock.instant());
    assertThat(cache.expiresAt()).isEqualTo(clock.instant().plusSeconds(10));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(calls[0]).isEqualTo(1);
    clock.advance(Duration.ofSeconds(10));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(calls[0]).isEqualTo(2);
    assertThat(etags).containsExactly(null, "\"v1\"");
  }

  @Test
  void usesConfiguredMaxAgeWhenResponseOmitsIt() {
    JwksCache cache =
        new JwksCache(
            etag ->
                Optional.of(
                    new FetchedJwks(
                        Map.of("kid-1", (RSAPublicKey) pair.getPublic()), "\"v1\"", null, false)),
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(30));
    cache.keyFor("kid-1");
    assertThat(cache.expiresAt()).isEqualTo(clock.instant().plusSeconds(300));
  }

  @Test
  void notModifiedExtendsFreshnessAndHandlesUnloaded304() {
    int[] notModified = {0};
    KeyPair other = TestKeys.rsa();
    JwksCache cache =
        new JwksCache(
            etag -> {
              if (notModified[0]++ == 0) {
                return Optional.of(
                    new FetchedJwks(
                        Map.of("kid-1", (RSAPublicKey) pair.getPublic()),
                        "\"v1\"",
                        Duration.ofSeconds(10),
                        false));
              }
              return Optional.of(new FetchedJwks(Map.of(), null, null, true));
            },
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(5));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    clock.advance(Duration.ofSeconds(11));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(notModified[0]).isEqualTo(2);
    assertThat(other).isNotNull();
  }

  @Test
  void failsClosed503WhenNoValidCacheAndFetchFails() {
    JwksCache cache =
        new JwksCache(
            etag -> Optional.empty(), clock, Duration.ofSeconds(300), Duration.ofSeconds(30));
    assertThatThrownBy(() -> cache.keyFor("kid-1")).isInstanceOf(JwksUnavailableException.class);
    // throttled second call also fails fast without fetch
    assertThatThrownBy(() -> cache.keyFor("kid-1")).isInstanceOf(JwksUnavailableException.class);
  }

  @Test
  void failsClosed503WhenCacheStaleAndRefreshFails() {
    int[] calls = {0};
    JwksCache cache =
        new JwksCache(
            etag -> {
              if (calls[0]++ == 0) {
                return Optional.of(
                    new FetchedJwks(
                        Map.of("kid-1", (RSAPublicKey) pair.getPublic()),
                        "e",
                        Duration.ofSeconds(5),
                        false));
              }
              return Optional.empty();
            },
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(5));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    clock.advance(Duration.ofSeconds(6));
    assertThatThrownBy(() -> cache.keyFor("kid-1")).isInstanceOf(JwksUnavailableException.class);
  }

  @Test
  void unknownKidWhenFreshTriggersBoundedRefreshThen401() {
    int[] calls = {0};
    KeyPair rotated = TestKeys.rsa();
    JwksCache cache =
        new JwksCache(
            etag -> {
              calls[0]++;
              Map<String, RSAPublicKey> keys =
                  calls[0] == 1
                      ? Map.of("kid-1", (RSAPublicKey) pair.getPublic())
                      : Map.of("kid-2", (RSAPublicKey) rotated.getPublic());
              return Optional.of(
                  new FetchedJwks(keys, "e" + calls[0], Duration.ofSeconds(300), false));
            },
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(30));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    // unknown kid within the refresh interval does not trigger a fetch -> 401
    assertThatThrownBy(() -> cache.keyFor("kid-2")).isInstanceOf(InvalidPlayerTokenException.class);
    assertThat(calls[0]).isEqualTo(1);
    clock.advance(Duration.ofSeconds(31));
    // after the interval one bounded refresh loads kid-2 (and loses kid-1 in this fake server)
    assertThat(cache.keyFor("kid-2")).isNotNull();
    assertThat(calls[0]).isEqualTo(2);
    // kid-1 unknown now; within interval no refresh -> 401
    assertThatThrownBy(() -> cache.keyFor("kid-1")).isInstanceOf(InvalidPlayerTokenException.class);
    assertThat(calls[0]).isEqualTo(2);
    clock.advance(Duration.ofSeconds(31));
    assertThatThrownBy(() -> cache.keyFor("kid-1")).isInstanceOf(InvalidPlayerTokenException.class);
    assertThat(calls[0]).isEqualTo(3);
  }

  @Test
  void notModifiedWithoutLoadedKeysDoesNotMarkLoaded() {
    JwksCache cache =
        new JwksCache(
            etag -> Optional.of(FetchedJwks.notModifiedResponse()),
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(30));
    assertThatThrownBy(() -> cache.keyFor("kid-1")).isInstanceOf(JwksUnavailableException.class);
  }

  @Test
  void refreshIfStaleOnlyFetchesWhenStale() {
    int[] calls = {0};
    JwksCache cache =
        new JwksCache(
            etag -> {
              calls[0]++;
              return Optional.of(
                  new FetchedJwks(
                      Map.of("kid-1", (RSAPublicKey) pair.getPublic()),
                      "e",
                      Duration.ofSeconds(5),
                      false));
            },
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(5));
    cache.refreshIfStale();
    assertThat(calls[0]).isEqualTo(1);
    cache.refreshIfStale();
    assertThat(calls[0]).isEqualTo(1);
    clock.advance(Duration.ofSeconds(6));
    cache.refreshIfStale();
    assertThat(calls[0]).isEqualTo(2);
    assertThat(second).isNotNull();
  }

  @Test
  void clampsResponseMaxAgeToConfiguredMaxAndAppliesRefreshFloor() {
    int[] calls = {0};
    Duration[] headerMaxAge = {Duration.ofSeconds(999)};
    JwksCache cache =
        new JwksCache(
            etag -> {
              calls[0]++;
              return Optional.of(
                  new FetchedJwks(
                      Map.of("kid-1", (RSAPublicKey) pair.getPublic()),
                      "e" + calls[0],
                      headerMaxAge[0],
                      false));
            },
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(30));
    cache.keyFor("kid-1");
    assertThat(cache.expiresAt()).isEqualTo(clock.instant().plusSeconds(300));
    clock.advance(Duration.ofSeconds(300));
    headerMaxAge[0] = Duration.ofSeconds(5);
    cache.keyFor("kid-1");
    assertThat(calls[0]).isEqualTo(2);
    assertThat(cache.expiresAt()).isEqualTo(clock.instant().plusSeconds(30));
    clock.advance(Duration.ofSeconds(29));
    cache.keyFor("kid-1");
    assertThat(calls[0]).isEqualTo(2);
    clock.advance(Duration.ofSeconds(1));
    cache.keyFor("kid-1");
    assertThat(calls[0]).isEqualTo(3);
  }

  @Test
  void zeroMaxAgeUsesRefreshFloorInsteadOfRefetchingOnEveryVerification() {
    int[] calls = {0};
    JwksCache cache =
        new JwksCache(
            etag -> {
              calls[0]++;
              return Optional.of(
                  new FetchedJwks(
                      Map.of("kid-1", (RSAPublicKey) pair.getPublic()),
                      "e" + calls[0],
                      Duration.ZERO,
                      false));
            },
            clock,
            Duration.ofSeconds(300),
            Duration.ofSeconds(30));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(calls[0]).isEqualTo(1);
    assertThat(cache.expiresAt()).isEqualTo(clock.instant().plusSeconds(30));
    clock.advance(Duration.ofSeconds(30));
    assertThat(cache.keyFor("kid-1")).isNotNull();
    assertThat(calls[0]).isEqualTo(2);
  }
}
