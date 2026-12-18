package com.gnovoab.casino.slot.shared;

/** Contract error codes locked by {@code openapi.yaml}. */
public enum ApiErrorCode {
  VALIDATION_ERROR("VALIDATION_ERROR", 400, "validation-error", "Validation Error"),
  UNAUTHORIZED("UNAUTHORIZED", 401, "unauthorized", "Unauthorized"),
  SELF_EXCLUDED("SELF_EXCLUDED", 403, "self-excluded", "Self Excluded"),
  GAME_NOT_FOUND("GAME_NOT_FOUND", 404, "game-not-found", "Game Not Found"),
  ROUND_NOT_FOUND("ROUND_NOT_FOUND", 404, "round-not-found", "Round Not Found"),
  IDEMPOTENCY_KEY_CONFLICT(
      "IDEMPOTENCY_KEY_CONFLICT", 409, "idempotency-key-conflict", "Idempotency Key Conflict"),
  ROUND_IN_PROGRESS("ROUND_IN_PROGRESS", 409, "round-in-progress", "Round In Progress"),
  ACTIVE_ROUND_IN_PROGRESS(
      "ACTIVE_ROUND_IN_PROGRESS", 409, "active-round-in-progress", "Active Round In Progress"),
  INSUFFICIENT_FUNDS("INSUFFICIENT_FUNDS", 422, "insufficient-funds", "Insufficient Funds"),
  RATE_LIMIT_EXCEEDED("RATE_LIMIT_EXCEEDED", 429, "rate-limit-exceeded", "Rate Limit Exceeded"),
  WAGER_NOT_COMMITTED("WAGER_NOT_COMMITTED", 503, "wager-not-committed", "Wager Not Committed"),
  SERVICE_UNAVAILABLE("SERVICE_UNAVAILABLE", 503, "service-unavailable", "Service Unavailable");

  private static final String TYPE_PREFIX = "https://casino.gnovoab.com/errors/";

  private final String code;
  private final int httpStatus;
  private final String typeSlug;
  private final String title;

  ApiErrorCode(String code, int httpStatus, String typeSlug, String title) {
    this.code = code;
    this.httpStatus = httpStatus;
    this.typeSlug = typeSlug;
    this.title = title;
  }

  public String code() {
    return code;
  }

  public int httpStatus() {
    return httpStatus;
  }

  public String typeUri() {
    return TYPE_PREFIX + typeSlug;
  }

  public String title() {
    return title;
  }
}
