package com.gnovoab.casino.slot.testsupport;

import com.gnovoab.casino.slot.math.RngPort;
import java.util.concurrent.atomic.AtomicInteger;

/** Deterministic stop-sequence RNG with invocation counting for integration tests. */
public final class ControllableRng implements RngPort {

  private int[] stops = {0, 0, 0};
  private int nextIndex;
  private final AtomicInteger invocations = new AtomicInteger();

  public synchronized void reset(int... stops) {
    this.stops = stops.clone();
    this.nextIndex = 0;
    this.invocations.set(0);
  }

  public void resetLosing() {
    reset(0, 0, 0);
  }

  public void resetWinningBellTripleCoin20() {
    reset(3, 9, 6);
  }

  public int invocations() {
    return invocations.get();
  }

  @Override
  public synchronized int nextInt(int bound) {
    if (bound <= 0) {
      throw new IllegalArgumentException("bound must be positive");
    }
    invocations.incrementAndGet();
    int value = stops[nextIndex % stops.length];
    nextIndex++;
    return value;
  }
}
