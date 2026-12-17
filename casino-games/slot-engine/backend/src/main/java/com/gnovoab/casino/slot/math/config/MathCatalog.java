package com.gnovoab.casino.slot.math.config;

import java.util.Map;

/** Loaded, validated math artifacts: game descriptors, packs, and verification reports. */
public final class MathCatalog {

  private final GameCatalog games;
  private final MathPackCatalog packs;
  private final Map<MathPackKey, VerificationReport> reports;

  public MathCatalog(
      GameCatalog games, MathPackCatalog packs, Map<MathPackKey, VerificationReport> reports) {
    this.games = games;
    this.packs = packs;
    this.reports = Map.copyOf(reports);
  }

  public GameCatalog games() {
    return games;
  }

  public MathPackCatalog packs() {
    return packs;
  }

  public Map<MathPackKey, VerificationReport> reports() {
    return reports;
  }
}
