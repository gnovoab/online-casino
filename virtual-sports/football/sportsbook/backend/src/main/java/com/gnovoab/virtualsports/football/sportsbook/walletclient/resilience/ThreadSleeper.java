package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import java.time.Duration;

/** Production sleeper honoring interruption by stopping the wait and restoring the flag. */
public class ThreadSleeper implements Sleeper {

  @Override
  public void sleep(Duration duration) {
    if (duration.isZero() || duration.isNegative()) {
      return;
    }
    try {
      Thread.sleep(duration.toMillis());
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
    }
  }
}
