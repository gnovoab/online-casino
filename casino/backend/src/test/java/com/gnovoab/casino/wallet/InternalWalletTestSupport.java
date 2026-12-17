package com.gnovoab.casino.wallet;

import com.gnovoab.casino.shared.security.InternalSecurityTestTokens;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;

/** Shared test clock/key configuration for internal wallet integration tests. */
public final class InternalWalletTestSupport {

  public static final Instant BASE = Instant.parse("2026-12-16T10:00:00Z");
  public static final MutableClock CLOCK = new MutableClock(BASE);

  private InternalWalletTestSupport() {}

  public static void registerServiceProperties(DynamicPropertyRegistry registry) {
    InternalSecurityTestTokens.registerTestKey(registry);
    registry.add(
        "casino.security.internal-services.clients.slot-engine.allowed-game-ids",
        () -> "classic-3reel,fruit-5reel,virtual-football");
  }

  public static final class MutableClock extends Clock {
    private final AtomicReference<Instant> current;

    MutableClock(Instant initial) {
      this.current = new AtomicReference<>(initial);
    }

    public void setInstant(Instant instant) {
      this.current.set(instant);
    }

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
      return Objects.requireNonNull(current.get());
    }
  }

  @TestConfiguration
  public static class ClockConfig {
    @Bean
    @Primary
    MutableClock mutableClock() {
      return CLOCK;
    }
  }
}
