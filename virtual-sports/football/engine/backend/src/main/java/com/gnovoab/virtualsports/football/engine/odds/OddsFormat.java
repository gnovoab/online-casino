package com.gnovoab.virtualsports.football.engine.odds;

import java.math.BigDecimal;
import java.util.regex.Pattern;

/** Canonical string encoding for decimal odds (scale 2..4, positive, never JSON floats). */
public final class OddsFormat {

  private static final Pattern DECIMAL_ODDS =
      Pattern.compile("^(?:[1-9][0-9]*)(?:\\.[0-9]{1,4})?$");

  private OddsFormat() {}

  public static String format(BigDecimal odds) {
    if (odds == null || odds.signum() <= 0) {
      throw new IllegalArgumentException("odds must be positive");
    }
    BigDecimal stripped = odds.stripTrailingZeros();
    if (stripped.scale() < 0) {
      stripped = stripped.setScale(0);
    }
    int scale = Math.max(stripped.scale(), 2);
    if (scale > 4) {
      throw new IllegalArgumentException("odds scale must be at most 4");
    }
    String formatted = stripped.setScale(scale).toPlainString();
    if (!DECIMAL_ODDS.matcher(formatted).matches()) {
      throw new IllegalArgumentException("odds must be a positive decimal string");
    }
    return formatted;
  }

  public static boolean sameOdds(BigDecimal left, BigDecimal right) {
    return left.compareTo(right) == 0;
  }
}
