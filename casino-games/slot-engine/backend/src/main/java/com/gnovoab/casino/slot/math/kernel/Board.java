package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Visible board geometry: one visible row height per reel. */
public record Board(List<Integer> defaultReelHeights) {
  public Board {
    defaultReelHeights = List.copyOf(defaultReelHeights);
  }
}
