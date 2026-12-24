package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AccountLoginRateLimiter (AC-NFR-1, SEC-1, SEC-4)")
class AccountLoginRateLimiterTest {

  private static final Instant WINDOW_1 = Instant.parse("2026-12-11T12:00:00Z");

  private static AccountLoginRateLimiter limiter(boolean enabled, Clock clock) {
    return new AccountLoginRateLimiter(
        new RateLimitProperties(enabled, 5, 5, 20, 20, 60, 5, 30, 5), clock);
  }

  @Test
  @DisplayName("Allows exactly the limit, then rejects with remaining 0 and a reset")
  void allowsLimitThenRejects() {
    AccountLoginRateLimiter limiter = limiter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));

    for (int i = 1; i <= 5; i++) {
      AccountLoginRateLimiter.Decision d = limiter.check("victim");
      assertThat(d.allowed()).isTrue();
      assertThat(d.limit()).isEqualTo(5);
      assertThat(d.remaining()).isEqualTo(5 - i);
      assertThat(d.resetSeconds()).isEqualTo(60L);
    }
    AccountLoginRateLimiter.Decision blocked = limiter.check("victim");
    assertThat(blocked.allowed()).isFalse();
    assertThat(blocked.remaining()).isZero();
  }

  @Test
  @DisplayName("Identifier is trimmed and case-insensitive")
  void normalizesIdentifier() {
    AccountLoginRateLimiter limiter = limiter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));

    assertThat(limiter.accountKey("Lucky_Player")).isEqualTo(limiter.accountKey("  lucky_player "));
    for (int i = 0; i < 5; i++) {
      limiter.check(i % 2 == 0 ? "Victim@Example.com" : " victim@example.com ");
    }
    assertThat(limiter.check("VICTIM@example.com").allowed()).isFalse();
    assertThat(limiter.trackedKeyCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("Different accounts have independent budgets")
  void accountsAreIndependent() {
    AccountLoginRateLimiter limiter = limiter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    for (int i = 0; i < 6; i++) {
      limiter.check("victim");
    }

    assertThat(limiter.check("bystander").allowed()).isTrue();
  }

  @Test
  @DisplayName("SEC-4: key is a 64-hex HMAC that never contains the identifier and is per-process")
  void keyIsKeyedAndDoesNotLeakIdentifier() throws Exception {
    Clock clock = Clock.fixed(WINDOW_1, ZoneOffset.UTC);
    AccountLoginRateLimiter first = limiter(true, clock);
    AccountLoginRateLimiter second = limiter(true, clock);

    String key = first.accountKey("lucky_player");

    assertThat(key).matches("[0-9a-f]{64}").doesNotContain("lucky");
    // Not an unsalted SHA-256 of the identifier, and differs across process-level keys.
    String unsaltedSha256 =
        java.util.HexFormat.of()
            .formatHex(
                java.security.MessageDigest.getInstance("SHA-256")
                    .digest("lucky_player".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    assertThat(key).isNotEqualTo(unsaltedSha256).isNotEqualTo(second.accountKey("lucky_player"));
    assertThat(key).isEqualTo(first.accountKey("lucky_player"));
  }

  @Test
  @DisplayName("Window rolls over: budget resets and expired keys are evicted")
  void windowRolloverResetsAndEvicts() {
    AtomicReference<Instant> now = new AtomicReference<>(WINDOW_1);
    Clock clock =
        new Clock() {
          @Override
          public ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return java.util.Objects.requireNonNull(now.get());
          }
        };
    AccountLoginRateLimiter limiter = limiter(true, clock);
    for (int i = 0; i < 6; i++) {
      limiter.check("victim");
    }
    limiter.check("other");
    assertThat(limiter.trackedKeyCount()).isEqualTo(2);

    now.set(WINDOW_1.plusSeconds(61));
    AccountLoginRateLimiter.Decision d = limiter.check("victim");

    assertThat(d.allowed()).isTrue();
    assertThat(d.remaining()).isEqualTo(4);
    assertThat(limiter.trackedKeyCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("Reset time reflects position inside the window")
  void resetSecondsReflectsWindowPosition() {
    AccountLoginRateLimiter limiter =
        limiter(true, Clock.fixed(WINDOW_1.plusSeconds(45), ZoneOffset.UTC));

    assertThat(limiter.check("victim").resetSeconds()).isEqualTo(15L);
  }

  @Test
  @DisplayName("Disabled rate limiting never rejects and tracks nothing")
  void disabledNeverRejects() {
    AccountLoginRateLimiter limiter = limiter(false, Clock.fixed(WINDOW_1, ZoneOffset.UTC));

    for (int i = 0; i < 20; i++) {
      assertThat(limiter.check("victim").allowed()).isTrue();
    }
    assertThat(limiter.trackedKeyCount()).isZero();
  }

  @Test
  @DisplayName("reset() clears all counters")
  void resetClearsCounters() {
    AccountLoginRateLimiter limiter = limiter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    for (int i = 0; i < 6; i++) {
      limiter.check("victim");
    }

    limiter.reset();

    assertThat(limiter.check("victim").remaining()).isEqualTo(4);
  }

  @Test
  @DisplayName("PD-1: dotted capital I (U+0130) normalizes per code point like PostgreSQL LOWER()")
  void normalizesPerCodePoint() {
    AccountLoginRateLimiter limiter = limiter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));

    assertThat(limiter.accountKey("L\u0130MITED_USER"))
        .isEqualTo(limiter.accountKey("limited_user"));
  }

  @Test
  @DisplayName("PD-6: 32 parallel attempts on one account allow exactly the limit")
  void parallelAttemptsAllowExactlyLimit() throws Exception {
    AccountLoginRateLimiter limiter = limiter(true, Clock.fixed(WINDOW_1, ZoneOffset.UTC));
    int threads = 32;
    CyclicBarrier barrier = new CyclicBarrier(threads);
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        results.add(
            pool.submit(() -> {
              barrier.await();
              return limiter.check("victim").allowed();
            }));
      }
      int allowed = 0;
      for (Future<Boolean> f : results) {
        if (f.get()) {
          allowed++;
        }
      }
      assertThat(allowed).isEqualTo(5);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  @DisplayName("PD-2: a late request carrying an older window never reopens the budget")
  void lateRequestFromOlderWindowStaysRejected() {
    AtomicReference<Instant> now = new AtomicReference<>(Instant.ofEpochSecond(120));
    Clock clock =
        new Clock() {
          @Override
          public ZoneId getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return java.util.Objects.requireNonNull(now.get());
          }
        };
    AccountLoginRateLimiter limiter = limiter(true, clock);
    for (int i = 0; i < 6; i++) {
      limiter.check("victim");
    }

    now.set(Instant.ofEpochSecond(119));
    limiter.check("victim");

    now.set(Instant.ofEpochSecond(121));
    AccountLoginRateLimiter.Decision d = limiter.check("victim");
    assertThat(d.allowed()).isFalse();
    assertThat(d.remaining()).isZero();
    assertThat(d.resetSeconds()).isEqualTo(59L);
  }
}
