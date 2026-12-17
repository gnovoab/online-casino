package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Immutable, validated, SHA-256-hashed Math Pack model consumed by the pure math kernel. */
public record MathPack(
    int schemaVersion,
    String mathModelId,
    String version,
    String mechanicType,
    int targetRtpBps,
    Provenance provenance,
    Board board,
    List<SymbolDef> symbols,
    EvaluationRules evaluation,
    List<PaytableEntry> paytable,
    List<ReelSet> reelSets,
    List<WeightedTable> weightedTables,
    List<SlotFeature> features,
    long maxFeatureSpins,
    long maxRespins,
    long maxStepsPerRound,
    long maxWinCapInCredits) {

  public MathPack {
    symbols = List.copyOf(symbols);
    paytable = List.copyOf(paytable);
    reelSets = List.copyOf(reelSets);
    weightedTables = List.copyOf(weightedTables);
    features = List.copyOf(features);
  }

  /** Returns the declared base reel set (mode {@code BASE}); validation guarantees uniqueness. */
  public ReelSet baseReelSet() {
    ReelSet found = null;
    for (ReelSet reelSet : reelSets) {
      if ("BASE".equals(reelSet.mode())) {
        if (found != null) {
          throw new IllegalStateException("multiple BASE reel sets declared");
        }
        found = reelSet;
      }
    }
    if (found == null) {
      throw new IllegalStateException("missing BASE reel set");
    }
    return found;
  }

  /** Number of reels derived from the board geometry. */
  public int reelCount() {
    return board.defaultReelHeights().size();
  }
}
