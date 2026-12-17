package com.gnovoab.casino.slot.shared;

import com.gnovoab.casino.slot.round.RoundStatus;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Leak-free API error carrying the contract {@link ApiErrorCode} and optional ProblemDetail
 * extensions (field errors, round in-progress identifiers, Retry-After, rate-limit snapshot).
 */
public final class ApiException extends RuntimeException {

  private final ApiErrorCode errorCode;
  private final String detail;
  private final @Nullable List<FieldError> fieldErrors;
  private final @Nullable UUID roundId;
  private final @Nullable RoundStatus roundStatus;
  private final @Nullable Integer retryAfterSeconds;
  private final @Nullable RateLimitSnapshot rateLimit;

  private ApiException(
      ApiErrorCode errorCode,
      String detail,
      @Nullable List<FieldError> fieldErrors,
      @Nullable UUID roundId,
      @Nullable RoundStatus roundStatus,
      @Nullable Integer retryAfterSeconds,
      @Nullable RateLimitSnapshot rateLimit) {
    super(errorCode.code());
    this.errorCode = errorCode;
    this.detail = detail;
    this.fieldErrors = fieldErrors;
    this.roundId = roundId;
    this.roundStatus = roundStatus;
    this.retryAfterSeconds = retryAfterSeconds;
    this.rateLimit = rateLimit;
  }

  public static ApiException validation(String detail, @Nullable List<FieldError> fieldErrors) {
    return new ApiException(
        ApiErrorCode.VALIDATION_ERROR, detail, fieldErrors, null, null, null, null);
  }

  public static ApiException gameNotFound() {
    return simple(ApiErrorCode.GAME_NOT_FOUND, "The requested game was not found.");
  }

  public static ApiException roundNotFound() {
    return simple(ApiErrorCode.ROUND_NOT_FOUND, "The requested round was not found.");
  }

  public static ApiException idempotencyKeyConflict() {
    return simple(
        ApiErrorCode.IDEMPOTENCY_KEY_CONFLICT,
        "This Idempotency-Key was already used with a different request payload.");
  }

  public static ApiException activeRoundInProgress() {
    return simple(
        ApiErrorCode.ACTIVE_ROUND_IN_PROGRESS,
        "Another round is already in progress for this game.");
  }

  public static ApiException roundInProgress(
      UUID roundId, RoundStatus roundStatus, int retryAfterSeconds) {
    return new ApiException(
        ApiErrorCode.ROUND_IN_PROGRESS,
        "This spin is still being processed. Poll the round status before retrying.",
        null,
        roundId,
        roundStatus,
        retryAfterSeconds,
        null);
  }

  public static ApiException rateLimitExceeded(RateLimitSnapshot snapshot) {
    return new ApiException(
        ApiErrorCode.RATE_LIMIT_EXCEEDED,
        "Too many spin requests. Retry after the indicated delay.",
        null,
        null,
        null,
        Math.max(1, snapshot.resetSeconds()),
        snapshot);
  }

  public static ApiException selfExcluded() {
    return simple(
        ApiErrorCode.SELF_EXCLUDED, "This player is self-excluded and cannot place new wagers.");
  }

  public static ApiException insufficientFunds() {
    return simple(
        ApiErrorCode.INSUFFICIENT_FUNDS, "Insufficient play-money balance for this spin.");
  }

  public static ApiException wagerNotCommitted() {
    return simple(
        ApiErrorCode.WAGER_NOT_COMMITTED,
        "This spin could not be committed and no balance was debited. Start a new spin to try"
            + " again.");
  }

  public static ApiException serviceUnavailable() {
    return new ApiException(
        ApiErrorCode.SERVICE_UNAVAILABLE,
        "The service is temporarily unavailable. Retry with the same Idempotency-Key.",
        null,
        null,
        null,
        2,
        null);
  }

  public static ApiException unauthorized() {
    return simple(
        ApiErrorCode.UNAUTHORIZED, "Missing, invalid, or expired authentication credentials.");
  }

  private static ApiException simple(ApiErrorCode code, String detail) {
    return new ApiException(code, detail, null, null, null, null, null);
  }

  public ApiErrorCode errorCode() {
    return errorCode;
  }

  public String detail() {
    return detail;
  }

  public @Nullable List<FieldError> fieldErrors() {
    return fieldErrors;
  }

  public @Nullable UUID roundId() {
    return roundId;
  }

  public @Nullable RoundStatus roundStatus() {
    return roundStatus;
  }

  public @Nullable Integer retryAfterSeconds() {
    return retryAfterSeconds;
  }

  public @Nullable RateLimitSnapshot rateLimit() {
    return rateLimit;
  }
}
