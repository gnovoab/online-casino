package com.gnovoab.virtualsports.football.sportsbook.walletclient.resilience;

import java.time.Clock;

/**
 * Per-operation fixed-window rate pacer (requests per minute) keyed on the injected Clock. Separate
 * instances keep WAGER/PAYOUT/REFUND/LOOKUP budgets isolated below casino's per-operation limits.
 */
public class WalletRatePacer {

  private final int requestsPerMinute;
  private final Clock clock;
  private long currentWindow = Long.MIN_VALUE;
  private int used;

  public WalletRatePacer(int requestsPerMinute, Clock clock) {
    if (requestsPerMinute < 1) {
      throw new IllegalArgumentException("requestsPerMinute must be positive");
    }
    this.requestsPerMinute = requestsPerMinute;
    this.clock = clock;
  }

  public synchronized boolean tryAcquire() {
    long window = Math.floorDiv(clock.instant().getEpochSecond(), 60L);
    if (window != currentWindow) {
      currentWindow = window;
      used = 0;
    }
    if (used >= requestsPerMinute) {
      return false;
    }
    used++;
    return true;
  }

  public int requestsPerMinute() {
    return requestsPerMinute;
  }
}
