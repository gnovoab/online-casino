package com.gnovoab.casino.slot.math.config;

import java.util.Map;
import java.util.Optional;

/** Validated immutable Math Packs indexed by {@code (mathModelId, version)}. */
public final class MathPackCatalog {

  private final Map<MathPackKey, LoadedMathPack> byKey;

  public MathPackCatalog(Map<MathPackKey, LoadedMathPack> byKey) {
    this.byKey = Map.copyOf(byKey);
  }

  public Optional<LoadedMathPack> find(String mathModelId, String version) {
    return Optional.ofNullable(byKey.get(new MathPackKey(mathModelId, version)));
  }

  public Map<MathPackKey, LoadedMathPack> all() {
    return byKey;
  }
}
