package com.gnovoab.casino.slot.math.config;

import java.util.List;
import java.util.Locale;

/** Deterministic trademark denylist scanned across artifact text fields (AC-MATH-8). */
public final class TrademarkPolicy {

  private static final List<String> DENYLIST =
      List.of(
          "megaways",
          "mega ways",
          "hold and win",
          "big bass",
          "book of dead",
          "starburst",
          "gonzo's quest",
          "mega moolah",
          "sweet bonanza",
          "reactoonz",
          "money train");

  private TrademarkPolicy() {}

  public static void check(String source, String fieldPath, String text, String label) {
    String normalized = text.toLowerCase(Locale.ROOT);
    for (String term : DENYLIST) {
      if (normalized.contains(term)) {
        throw new MathValidationException(
            source, fieldPath, "prohibited trademark term '" + term + "' in " + label);
      }
    }
  }
}
