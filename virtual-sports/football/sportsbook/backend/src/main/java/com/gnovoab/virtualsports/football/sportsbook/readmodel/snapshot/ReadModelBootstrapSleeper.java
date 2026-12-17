package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import java.time.Duration;

/** Injectable sleep abstraction for deterministic bootstrap retry backoff tests. */
@FunctionalInterface
public interface ReadModelBootstrapSleeper {

  void sleep(Duration duration);
}
