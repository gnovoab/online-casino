package com.gnovoab.casino.slot.math.verify;

import com.gnovoab.casino.slot.math.RngPort;

/**
 * Deterministic SplitMix64-backed {@link RngPort} for golden tests and the sharded Monte Carlo
 * verifier. Bounded draws use JDK-style 31-bit rejection sampling, which is unbiased (no modulo
 * bias). This adapter intentionally lives only in the test/verify source set.
 */
public final class DeterministicRngAdapter implements RngPort {

  private static final long GOLDEN_GAMMA = 0x9E3779B97F4A7C15L;

  private long state;

  public DeterministicRngAdapter(long seed) {
    this.state = seed;
  }

  /** Deterministically derives an independent shard seed from the root seed and shard index. */
  public static long shardSeed(long rootSeed, int shardIndex) {
    return mix64(rootSeed + ((long) shardIndex + 1L) * GOLDEN_GAMMA);
  }

  @Override
  public int nextInt(int bound) {
    if (bound <= 0) {
      throw new IllegalArgumentException("bound must be positive");
    }
    int bits = next31();
    int value = bits % bound;
    while (bits - value + (bound - 1) < 0) {
      bits = next31();
      value = bits % bound;
    }
    return value;
  }

  private int next31() {
    return (int) (nextLong() >>> 33);
  }

  private long nextLong() {
    state += GOLDEN_GAMMA;
    return mix64(state);
  }

  private static long mix64(long z) {
    long mixed = z;
    mixed = (mixed ^ (mixed >>> 30)) * 0xBF58476D1CE4E5B9L;
    mixed = (mixed ^ (mixed >>> 27)) * 0x94D049BB133111EBL;
    return mixed ^ (mixed >>> 31);
  }
}
