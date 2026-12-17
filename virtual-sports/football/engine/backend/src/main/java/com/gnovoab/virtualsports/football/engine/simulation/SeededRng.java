package com.gnovoab.virtualsports.football.engine.simulation;

import java.util.Random;
import java.util.random.RandomGenerator;

/** Deterministic production adapter seeded from a persisted match seed. */
public final class SeededRng implements RngPort {

  private final RandomGenerator random;

  public SeededRng(long seed) {
    this.random = new Random(seed);
  }

  @Override
  public long nextLong() {
    return random.nextLong();
  }

  @Override
  public int nextInt(int originInclusive, int boundExclusive) {
    if (originInclusive >= boundExclusive) {
      throw new IllegalArgumentException("boundExclusive must be greater than originInclusive");
    }
    return random.nextInt(originInclusive, boundExclusive);
  }

  @Override
  public double nextDouble() {
    return random.nextDouble();
  }
}
