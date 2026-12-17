package com.gnovoab.casino.slot.math.verify;

import com.gnovoab.casino.slot.math.RngPort;
import java.util.Arrays;

/** Replays a fixed per-reel stop sequence through the production evaluator's RngPort calls. */
public final class FixedStopRng implements RngPort {

  private final int[] stops;
  private int index;

  public FixedStopRng(int... stops) {
    this.stops = Arrays.copyOf(stops, stops.length);
  }

  @Override
  public int nextInt(int bound) {
    if (bound <= 0) {
      throw new IllegalArgumentException("bound must be positive");
    }
    if (index >= stops.length) {
      throw new IllegalStateException("fixed stop sequence exhausted");
    }
    int stop = stops[index];
    if (stop < 0 || stop >= bound) {
      throw new IllegalStateException(
          "fixed stop " + stop + " is outside [0, bound=" + bound + ")");
    }
    index++;
    return stop;
  }

  public int consumed() {
    return index;
  }
}
