package com.gnovoab.virtualsports.football.engine.odds.pricing;

import com.gnovoab.virtualsports.football.engine.odds.OddsCalculator;
import com.gnovoab.virtualsports.football.engine.odds.OddsQuote;
import com.gnovoab.virtualsports.football.engine.simulation.RngFactory;
import com.gnovoab.virtualsports.football.engine.simulation.RngPort;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Deterministic pre-match 1X2 pricing: the same seed always yields the same decimal odds. All
 * randomness comes from the injected {@link RngFactory} (which wraps the persisted match seed).
 */
public final class DeterministicOddsCalculator implements OddsCalculator {

  private static final double HOME_MIN = 0.20;
  private static final double HOME_SPAN = 0.60;
  private static final double AWAY_MIN = 0.20;
  private static final double AWAY_SPAN = 0.60;
  private static final double DRAW_MIN = 0.15;
  private static final double DRAW_SPAN = 0.25;
  private static final BigDecimal PAYOUT_FACTOR = BigDecimal.valueOf(0.92d);

  private final RngFactory rngFactory;

  public DeterministicOddsCalculator(RngFactory rngFactory) {
    this.rngFactory = rngFactory;
  }

  @Override
  public OddsQuote quote(long seed) {
    RngPort rng = rngFactory.create(seed);
    double homeWeight = HOME_MIN + rng.nextDouble() * HOME_SPAN;
    double awayWeight = AWAY_MIN + rng.nextDouble() * AWAY_SPAN;
    double drawWeight = DRAW_MIN + rng.nextDouble() * DRAW_SPAN;
    double total = homeWeight + awayWeight + drawWeight;
    return new OddsQuote(
        toDecimalOdds(homeWeight / total),
        toDecimalOdds(drawWeight / total),
        toDecimalOdds(awayWeight / total));
  }

  private static BigDecimal toDecimalOdds(double probability) {
    return BigDecimal.valueOf(1.0d / probability)
        .multiply(PAYOUT_FACTOR)
        .setScale(2, RoundingMode.HALF_UP);
  }
}
