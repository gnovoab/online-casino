package com.gnovoab.virtualsports.football.sportsbook.bet;

import java.math.BigDecimal;

/** Validated single-bet submission (singles only; playerId comes only from JWT sub). */
public record PlaceBetRequest(
    String seriesId,
    String marketId,
    String selectionCode,
    BigDecimal stake,
    BigDecimal expectedOdds,
    long oddsVersion) {}
