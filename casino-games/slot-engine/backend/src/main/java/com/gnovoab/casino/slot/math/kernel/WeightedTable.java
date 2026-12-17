package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Weight-only selection table; no precomputed cumulative bounds are ever represented. */
public record WeightedTable(String tableId, List<WeightedEntry> entries) {
  public WeightedTable {
    entries = List.copyOf(entries);
  }
}
