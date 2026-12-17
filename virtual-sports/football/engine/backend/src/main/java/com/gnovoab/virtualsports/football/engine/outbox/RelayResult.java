package com.gnovoab.virtualsports.football.engine.outbox;

/** Observable outcome of one ordered relay poll. */
public record RelayResult(int published, int failed, boolean leaderAcquired) {

  public static RelayResult notLeader() {
    return new RelayResult(0, 0, false);
  }

  public static RelayResult of(int published, int failed) {
    return new RelayResult(published, failed, true);
  }
}
