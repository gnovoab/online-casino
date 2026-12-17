package com.gnovoab.casino.slot.math.kernel;

import com.gnovoab.casino.slot.math.RngPort;

/** Pure production evaluator port for the slot math kernel. */
public interface SlotEvaluator {

  /**
   * Evaluates one spin deterministically from the supplied pack, bet context, and unbiased RNG.
   *
   * @throws ArithmeticException if checked arithmetic overflows (a configuration bug)
   * @throws IllegalStateException if the pack violates kernel runtime invariants
   */
  Evaluation evaluate(MathPack pack, BetContext bet, RngPort rng);
}
