package com.gnovoab.casino.slot.testsupport;

import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Shared deterministic clock/RNG/wallet beans for slot API integration tests. */
@TestConfiguration(proxyBeanMethods = false)
public class SlotApiTestConfig {

  public static final Instant FIXED_NOW = Instant.parse("2026-12-17T12:00:00Z");

  @Bean
  @Primary
  public MutableClock mutableClock() {
    return new MutableClock(FIXED_NOW);
  }

  @Bean
  @Primary
  public ControllableRng controllableRng() {
    return new ControllableRng();
  }

  @Bean
  @Primary
  public ControllableWalletPort controllableWalletPort() {
    return new ControllableWalletPort();
  }
}
