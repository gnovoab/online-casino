package com.gnovoab.casino.slot.math.kernel;

import java.util.ArrayList;
import java.util.List;

/** Ordered, discriminated step events emitted by the production evaluator. */
public sealed interface StepEvent
    permits StepEvent.SpinLand,
        StepEvent.PaylineWin,
        StepEvent.ScatterWin,
        StepEvent.RoundComplete {

  String type();

  /** Final visible symbol matrix per reel; {@code reels.get(reel).get(row)}. */
  record SpinLand(List<List<String>> reels) implements StepEvent {
    public SpinLand {
      List<List<String>> copy = new ArrayList<>(reels.size());
      for (List<String> column : reels) {
        copy.add(List.copyOf(column));
      }
      reels = List.copyOf(copy);
    }

    @Override
    public String type() {
      return "SPIN_LAND";
    }
  }

  /** One winning payline; winMinorUnits is the pre-cap line award. */
  record PaylineWin(String paylineId, String symbolId, int matchCount, long winMinorUnits)
      implements StepEvent {
    @Override
    public String type() {
      return "PAYLINE_WIN";
    }
  }

  /** At most one scatter award per round; winMinorUnits is the pre-cap scatter award. */
  record ScatterWin(String symbolId, int scatterCount, long payInCredits, long winMinorUnits)
      implements StepEvent {
    @Override
    public String type() {
      return "SCATTER_WIN";
    }
  }

  /** Terminal step carrying the capped total round win. */
  record RoundComplete(long totalWinMinorUnits) implements StepEvent {
    @Override
    public String type() {
      return "ROUND_COMPLETE";
    }
  }
}
