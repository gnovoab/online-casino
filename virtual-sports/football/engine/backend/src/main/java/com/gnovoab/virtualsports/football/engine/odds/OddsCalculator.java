package com.gnovoab.virtualsports.football.engine.odds;

/** Pure deterministic 1X2 odds pricing port. */
@FunctionalInterface
public interface OddsCalculator {

  OddsQuote quote(long seed);
}
