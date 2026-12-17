package com.gnovoab.casino.slot.math;

import java.security.SecureRandom;
import java.util.Objects;

/**
 * Production {@link RngPort} adapter backed by {@link SecureRandom}. Delegating to {@code
 * SecureRandom.nextInt(bound)} uses the JDK's bounded sampling and therefore avoids modulo bias.
 */
public final class SecureRandomRngAdapter implements RngPort {

  private final SecureRandom secureRandom;

  public SecureRandomRngAdapter() {
    this(new SecureRandom());
  }

  SecureRandomRngAdapter(SecureRandom secureRandom) {
    this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom");
  }

  @Override
  public int nextInt(int bound) {
    if (bound <= 0) {
      throw new IllegalArgumentException("bound must be positive");
    }
    return secureRandom.nextInt(bound);
  }
}
