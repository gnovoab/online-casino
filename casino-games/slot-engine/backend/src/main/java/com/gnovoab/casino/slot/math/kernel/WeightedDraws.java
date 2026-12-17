package com.gnovoab.casino.slot.math.kernel;

import com.gnovoab.casino.slot.math.RngPort;

/** Unbiased weight-only draw helper; validation guarantees positive weights and int-range total. */
public final class WeightedDraws {

  private WeightedDraws() {}

  /** Sums weights with exact 64-bit checked arithmetic. */
  public static long totalWeight(WeightedTable table) {
    long total = 0L;
    for (WeightedEntry entry : table.entries()) {
      total = Math.addExact(total, entry.weight());
    }
    return total;
  }

  /**
   * Draws one weighted entry using a single bounded {@link RngPort#nextInt(int)} call over the
   * exact total weight; no modulo reduction is performed by the kernel.
   */
  public static String drawSymbol(WeightedTable table, RngPort rng) {
    long total = totalWeight(table);
    if (total <= 0L || total > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("total weight must be in [1, Integer.MAX_VALUE]");
    }
    int draw = rng.nextInt((int) total);
    if (draw < 0 || (long) draw >= total) {
      throw new IllegalStateException("RngPort returned a draw outside [0, bound)");
    }
    long cumulative = 0L;
    for (WeightedEntry entry : table.entries()) {
      cumulative = Math.addExact(cumulative, entry.weight());
      if ((long) draw < cumulative) {
        return entry.symbolId();
      }
    }
    throw new IllegalStateException("draw exceeded total weight");
  }
}
