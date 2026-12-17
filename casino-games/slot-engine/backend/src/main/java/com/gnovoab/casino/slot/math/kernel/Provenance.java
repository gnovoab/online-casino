package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Clean-room provenance metadata required on every Math Pack. */
public record Provenance(List<String> referenceUrls, String license, String originality) {
  public Provenance {
    referenceUrls = List.copyOf(referenceUrls);
  }
}
