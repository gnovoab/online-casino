package com.gnovoab.casino.slot.math.kernel;

import java.util.List;

/** Evaluation mode, fixed credit cost per spin, and ordered paylines. */
public record EvaluationRules(String mode, long costInCredits, List<PaylineDef> paylines) {
  public EvaluationRules {
    paylines = List.copyOf(paylines);
  }
}
