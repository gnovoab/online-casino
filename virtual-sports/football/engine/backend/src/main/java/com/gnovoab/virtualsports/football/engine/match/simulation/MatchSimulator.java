package com.gnovoab.virtualsports.football.engine.match.simulation;

import com.gnovoab.virtualsports.football.engine.simulation.RngFactory;
import com.gnovoab.virtualsports.football.engine.simulation.RngPort;

/**
 * Deterministic 90-minute tick simulation. Every outcome draw comes from the injected {@link
 * RngFactory} seeded with the persisted match seed; no direct random API is used.
 */
public final class MatchSimulator {

  static final int MINUTES = 90;
  private static final int ROLL_BOUND = 100_000;
  private static final int HOME_GOAL_LIMIT = 2_500;
  private static final int AWAY_GOAL_LIMIT = 4_800;
  private static final int VOID_ROLL = 99_999;

  private final RngFactory rngFactory;

  public MatchSimulator(RngFactory rngFactory) {
    this.rngFactory = rngFactory;
  }

  public MatchSimulationResult simulate(long seed) {
    RngPort rng = rngFactory.create(seed);
    int homeGoals = 0;
    int awayGoals = 0;
    for (int minute = 1; minute <= MINUTES; minute++) {
      int roll = rng.nextInt(0, ROLL_BOUND);
      if (roll == VOID_ROLL) {
        return new MatchSimulationResult(homeGoals, awayGoals, true);
      }
      if (roll < HOME_GOAL_LIMIT) {
        homeGoals++;
      } else if (roll < AWAY_GOAL_LIMIT) {
        awayGoals++;
      }
    }
    return new MatchSimulationResult(homeGoals, awayGoals, false);
  }
}
