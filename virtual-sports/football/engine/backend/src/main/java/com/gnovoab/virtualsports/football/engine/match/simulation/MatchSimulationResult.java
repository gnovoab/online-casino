package com.gnovoab.virtualsports.football.engine.match.simulation;

/** Deterministic full-time simulation result for a 90-minute match. */
public record MatchSimulationResult(int homeGoals, int awayGoals, boolean voided) {

  public MatchSimulationResult {
    if (homeGoals < 0 || awayGoals < 0) {
      throw new IllegalArgumentException("goals must not be negative");
    }
  }
}
