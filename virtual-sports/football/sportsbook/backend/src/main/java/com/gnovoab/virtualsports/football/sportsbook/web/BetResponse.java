package com.gnovoab.virtualsports.football.sportsbook.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetView;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Exact openapi BetResponse fields (failureHttpStatus is internal-only and never exposed). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BetResponse(
    UUID betId,
    BetStatus status,
    String currency,
    String seriesId,
    String marketId,
    String selectionCode,
    BigDecimal stake,
    String acceptedOdds,
    long oddsVersion,
    @Nullable BigDecimal payoutAmount,
    @Nullable String failureCode,
    String homeTeam,
    String awayTeam,
    Instant kickoffAt,
    Instant createdAt,
    Instant updatedAt) {

  public static BetResponse from(BetView view) {
    return new BetResponse(
        view.betId(),
        view.status(),
        view.currency(),
        view.seriesId(),
        view.marketId(),
        view.selectionCode(),
        view.stake(),
        view.acceptedOdds(),
        view.oddsVersion(),
        view.payoutAmount(),
        view.failureCode(),
        view.homeTeam(),
        view.awayTeam(),
        view.kickoffAt(),
        view.createdAt(),
        view.updatedAt());
  }
}
