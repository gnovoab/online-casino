package com.gnovoab.virtualsports.football.engine.match.simulation;

import com.gnovoab.virtualsports.football.engine.simulation.RngFactory;
import com.gnovoab.virtualsports.football.engine.simulation.RngPort;

/**
 * Deterministic tick simulation over the configured match duration. Every outcome draw comes from
 * the injected {@link RngFactory} seeded with the persisted match seed; no direct random API is
 * used.
 */
public final class MatchSimulator {

  private static final long DEFAULT_MINUTES = 90;
  private static final int ROLL_BOUND = 100_000;
  private static final int HOME_GOAL_LIMIT = 2_500;
  private static final int AWAY_GOAL_LIMIT = 4_800;
  private static final int VOID_ROLL = 99_999;

  private final RngFactory rngFactory;
  private final long minutes;

  public MatchSimulator(RngFactory rngFactory) {
    this(rngFactory, DEFAULT_MINUTES);
  }

  public MatchSimulator(RngFactory rngFactory, long minutes) {
    if (minutes <= 0) {
      throw new IllegalArgumentException("match duration minutes must be positive");
    }
    this.rngFactory = rngFactory;
    this.minutes = minutes;
  }

  public MatchSimulationResult simulate(long seed) {
    RngPort rng = rngFactory.create(seed);
    int homeGoals = 0;
    int awayGoals = 0;
    for (long minute = 1; minute <= minutes; minute++) {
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
