package com.gnovoab.casino.slot.math.kernel;

import java.util.ArrayList;
import java.util.List;

/** Mode-scoped reel strips; each inner list is one reel's ordered symbol IDs. */
public record ReelSet(String reelSetId, String mode, List<List<String>> reels) {
  public ReelSet {
    List<List<String>> copy = new ArrayList<>(reels.size());
    for (List<String> strip : reels) {
      copy.add(List.copyOf(strip));
    }
    reels = List.copyOf(copy);
  }
}
