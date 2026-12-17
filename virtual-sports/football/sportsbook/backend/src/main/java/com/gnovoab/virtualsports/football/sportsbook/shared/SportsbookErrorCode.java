package com.gnovoab.virtualsports.football.sportsbook.shared;

import java.util.Locale;
import org.springframework.http.HttpStatus;

/** Stable machine-readable Player API error codes (openapi-sportsbook-player.yaml). */
public enum SportsbookErrorCode {
  VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Validation Error", "Request validation failed."),
  UNAUTHORIZED(
      HttpStatus.UNAUTHORIZED,
      "Unauthorized",
      "Missing, invalid, or expired authentication credentials."),
  SELF_EXCLUDED(
      HttpStatus.FORBIDDEN,
      "Self-Excluded",
      "Player is self-excluded and cannot place new wagers."),
  MATCH_NOT_FOUND(
      HttpStatus.NOT_FOUND,
      "Match Not Found",
      "No locally available match exists for the requested seriesId."),
  MARKET_NOT_FOUND(
      HttpStatus.NOT_FOUND,
      "Market Not Found",
      "No local market exists for the requested marketId."),
  SELECTION_NOT_FOUND(
      HttpStatus.NOT_FOUND,
      "Selection Not Found",
      "No local selection exists for the requested selectionCode."),
  BET_NOT_FOUND(HttpStatus.NOT_FOUND, "Bet Not Found", "No bet was found for the requested betId."),
  IDEMPOTENCY_KEY_CONFLICT(
      HttpStatus.CONFLICT,
      "Idempotency Key Conflict",
      "Idempotency-Key was already used with a different bet request payload."),
  MATCH_QUARANTINED(
      HttpStatus.CONFLICT,
      "Match Quarantined",
      "Betting on this match is temporarily unavailable."),
  RESULT_CLOSED(
      HttpStatus.CONFLICT,
      "Selection Closed",
      "The selection is closed and cannot accept new bets."),
  ODDS_SUSPENDED(
      HttpStatus.CONFLICT,
      "Market Suspended",
      "The selection is suspended and cannot accept new bets."),
  ODDS_EXPIRED(HttpStatus.CONFLICT, "Odds Expired", "The offered odds snapshot has expired."),
  ODDS_MISMATCH(
      HttpStatus.CONFLICT,
      "Odds Mismatch",
      "Offered odds or odds version no longer match the current market snapshot."),
  INSUFFICIENT_FUNDS(
      HttpStatus.UNPROCESSABLE_CONTENT,
      "Insufficient Funds",
      "Requested stake exceeds available play-money balance."),
  WAGER_REJECTED(
      HttpStatus.UNPROCESSABLE_CONTENT,
      "Wager Rejected",
      "The wager was definitively rejected and no bet was accepted."),
  RATE_LIMIT_EXCEEDED(
      HttpStatus.TOO_MANY_REQUESTS,
      "Too Many Requests",
      "Player rate limit exceeded. Retry after the indicated delay."),
  SERVICE_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE,
      "Service Unavailable",
      "Service is temporarily unavailable. Please retry with the same Idempotency-Key.");

  private final HttpStatus status;
  private final String title;
  private final String detail;

  SportsbookErrorCode(HttpStatus status, String title, String detail) {
    this.status = status;
    this.title = title;
    this.detail = detail;
  }

  public HttpStatus status() {
    return status;
  }

  public String title() {
    return title;
  }

  public String detail() {
    return detail;
  }

  public String slug() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }
}
