package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Ordered payline definition; {@code rows} holds one row index per reel. */
public record PaylineDef(String id, List<Integer> rows) {
  public PaylineDef {
    rows = List.copyOf(rows);
  }
}
