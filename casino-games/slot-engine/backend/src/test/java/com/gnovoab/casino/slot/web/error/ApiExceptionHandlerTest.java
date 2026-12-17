package com.gnovoab.casino.slot.web.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.shared.ApiErrorCode;
import com.gnovoab.casino.slot.shared.ApiException;
import com.gnovoab.casino.slot.shared.FieldError;
import com.gnovoab.casino.slot.shared.RateLimitSnapshot;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@DisplayName("ApiExceptionHandler — RFC 7807 mapping and retry/rate-limit headers")
class ApiExceptionHandlerTest {

  private final ApiExceptionHandler handler = new ApiExceptionHandler();

  @Test
  @DisplayName("Validation errors map to 400 problem+json with fieldErrors and no-store")
  void validationErrorMapping() {
    ApiException ex =
        ApiException.validation(
            "bad body", List.of(new FieldError("coinValueMinorUnits", "Must be positive.")));
    ResponseEntity<ProblemResponse> response = handler.handle(ex);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getHeaders().getContentType())
        .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
    assertThat(response.getHeaders().getFirst(ApiExceptionHandler.RATE_LIMIT_LIMIT)).isNull();
    ProblemResponse body = java.util.Objects.requireNonNull(response.getBody());
    assertThat(body.type()).isEqualTo("https://casino.gnovoab.com/errors/validation-error");
    assertThat(body.title()).isEqualTo("Validation Error");
    assertThat(body.status()).isEqualTo(400);
    assertThat(body.detail()).isEqualTo("bad body");
    assertThat(body.errorCode()).isEqualTo("VALIDATION_ERROR");
    assertThat(body.fieldErrors())
        .containsExactly(new FieldError("coinValueMinorUnits", "Must be positive."));
  }

  @Test
  @DisplayName("ROUND_IN_PROGRESS maps 409 with round identifiers and Retry-After")
  void roundInProgressMapping() {
    UUID roundId = UUID.randomUUID();
    ApiException ex = ApiException.roundInProgress(roundId, RoundStatus.WAGER_UNKNOWN, 5);
    ResponseEntity<ProblemResponse> response = handler.handle(ex);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
    assertThat(response.getHeaders().getFirst(ApiExceptionHandler.RATE_LIMIT_LIMIT)).isNull();
    ProblemResponse body = java.util.Objects.requireNonNull(response.getBody());
    assertThat(body.errorCode()).isEqualTo("ROUND_IN_PROGRESS");
    assertThat(body.roundId()).isEqualTo(roundId);
    assertThat(body.roundStatus()).isEqualTo(RoundStatus.WAGER_UNKNOWN);
    assertThat(body.type()).isEqualTo("https://casino.gnovoab.com/errors/round-in-progress");
  }

  @Test
  @DisplayName("Rate limit maps 429 with Retry-After and RateLimit-* headers")
  void rateLimitMapping() {
    ApiException ex = ApiException.rateLimitExceeded(new RateLimitSnapshot(120, 0, 42));
    ResponseEntity<ProblemResponse> response = handler.handle(ex);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("42");
    assertThat(response.getHeaders().getFirst(ApiExceptionHandler.RATE_LIMIT_LIMIT))
        .isEqualTo("120");
    assertThat(response.getHeaders().getFirst(ApiExceptionHandler.RATE_LIMIT_REMAINING))
        .isEqualTo("0");
    assertThat(response.getHeaders().getFirst(ApiExceptionHandler.RATE_LIMIT_RESET))
        .isEqualTo("42");
    ProblemResponse body = java.util.Objects.requireNonNull(response.getBody());
    assertThat(body.errorCode()).isEqualTo("RATE_LIMIT_EXCEEDED");
    assertThat(body.status()).isEqualTo(429);
  }

  @Test
  @DisplayName("Rate-limit snapshots with zero reset still produce a minimum Retry-After of 1")
  void rateLimitMinimumRetryAfter() {
    ApiException ex = ApiException.rateLimitExceeded(new RateLimitSnapshot(120, 0, 0));
    ResponseEntity<ProblemResponse> response = handler.handle(ex);
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
  }

  @Test
  @DisplayName("All contract error factories map to their locked HTTP status and type URI")
  void allErrorFactoriesMap() {
    assertMapping(
        ApiException.gameNotFound(),
        ApiErrorCode.GAME_NOT_FOUND,
        404,
        "https://casino.gnovoab.com/errors/game-not-found");
    assertMapping(
        ApiException.roundNotFound(),
        ApiErrorCode.ROUND_NOT_FOUND,
        404,
        "https://casino.gnovoab.com/errors/round-not-found");
    assertMapping(
        ApiException.idempotencyKeyConflict(),
        ApiErrorCode.IDEMPOTENCY_KEY_CONFLICT,
        409,
        "https://casino.gnovoab.com/errors/idempotency-key-conflict");
    assertMapping(
        ApiException.activeRoundInProgress(),
        ApiErrorCode.ACTIVE_ROUND_IN_PROGRESS,
        409,
        "https://casino.gnovoab.com/errors/active-round-in-progress");
    assertMapping(
        ApiException.selfExcluded(),
        ApiErrorCode.SELF_EXCLUDED,
        403,
        "https://casino.gnovoab.com/errors/self-excluded");
    assertMapping(
        ApiException.insufficientFunds(),
        ApiErrorCode.INSUFFICIENT_FUNDS,
        422,
        "https://casino.gnovoab.com/errors/insufficient-funds");
    assertMapping(
        ApiException.wagerNotCommitted(),
        ApiErrorCode.WAGER_NOT_COMMITTED,
        503,
        "https://casino.gnovoab.com/errors/wager-not-committed");
    assertMapping(
        ApiException.unauthorized(),
        ApiErrorCode.UNAUTHORIZED,
        401,
        "https://casino.gnovoab.com/errors/unauthorized");

    ApiException unavailable = ApiException.serviceUnavailable();
    ResponseEntity<ProblemResponse> response = handler.handle(unavailable);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
    ProblemResponse unavailableBody = java.util.Objects.requireNonNull(response.getBody());
    assertThat(unavailableBody.type())
        .isEqualTo("https://casino.gnovoab.com/errors/service-unavailable");
  }

  private void assertMapping(ApiException ex, ApiErrorCode code, int status, String typeUri) {
    ResponseEntity<ProblemResponse> response = handler.handle(ex);
    assertThat(response.getStatusCode().value()).isEqualTo(status);
    assertThat(response.getHeaders().getContentType())
        .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    ProblemResponse body = java.util.Objects.requireNonNull(response.getBody());
    assertThat(body.errorCode()).isEqualTo(code.code());
    assertThat(body.type()).isEqualTo(typeUri);
    assertThat(body.title()).isEqualTo(code.title());
    assertThat(body.status()).isEqualTo(status);
    assertThat(body.detail()).isEqualTo(ex.detail());
  }
}
