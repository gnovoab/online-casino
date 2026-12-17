package com.gnovoab.casino.slot.math;

/**
 * Unbiased bounded source of randomness for slot evaluation (ADR-SL-09). Production code must
 * obtain all randomness through this port; never call {@code Math.random()}, {@code new Random},
 * {@code ThreadLocalRandom}, or {@code SplittableRandom} directly.
 */
public interface RngPort {

  /**
   * Returns a uniformly distributed integer in {@code [0, bound)}.
   *
   * @param bound exclusive upper bound, must be {@code > 0}
   * @throws IllegalArgumentException if {@code bound <= 0}
   */
  int nextInt(int bound);
}
