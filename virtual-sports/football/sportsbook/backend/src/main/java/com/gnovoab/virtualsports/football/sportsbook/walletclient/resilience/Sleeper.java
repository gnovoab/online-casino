package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import java.time.Duration;

/** Injectable sleep abstraction so retry backoff tests stay deterministic. */
@FunctionalInterface
public interface Sleeper {

  void sleep(Duration duration);

  static Sleeper noOp() {
    return duration -> {};
  }
}
