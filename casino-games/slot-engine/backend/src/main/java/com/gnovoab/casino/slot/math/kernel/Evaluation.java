package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Deterministic result of one spin evaluation. */
public record Evaluation(
    long totalBetMinorUnits,
    long totalWinMinorUnits,
    List<StepEvent> steps,
    List<String> winningPaylineIds) {
  public Evaluation {
    steps = List.copyOf(steps);
    winningPaylineIds = List.copyOf(winningPaylineIds);
  }
}
