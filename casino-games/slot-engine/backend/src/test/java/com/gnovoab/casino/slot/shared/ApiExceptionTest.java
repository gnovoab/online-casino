package com.gnovoab.casino.slot.shared;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.slot.round.RoundStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("ApiException and ApiErrorCode — contract error model")
class ApiExceptionTest {

  @Test
  @DisplayName("Error code enum exposes stable code/status/type/title and unique values")
  void errorCodeContract() {
    assertThat(ApiErrorCode.values()).hasSize(12);
    for (ApiErrorCode code : ApiErrorCode.values()) {
      assertThat(code.code()).isNotBlank();
      assertThat(code.title()).isNotBlank();
      assertThat(code.httpStatus()).isBetween(400, 599);
      assertThat(code.typeUri()).startsWith("https://casino.gnovoab.com/errors/");
      assertThat(code.toString()).isNotBlank();
    }
    assertThat(ApiErrorCode.valueOf("VALIDATION_ERROR")).isEqualTo(ApiErrorCode.VALIDATION_ERROR);
    assertThat(ApiErrorCode.RATE_LIMIT_EXCEEDED.httpStatus()).isEqualTo(429);
    assertThat(ApiErrorCode.WAGER_NOT_COMMITTED.typeUri())
        .isEqualTo("https://casino.gnovoab.com/errors/wager-not-committed");
  }

  @Test
  @DisplayName("Factories populate detail, optional fields, retry, and rate-limit snapshots")
  void factoriesPopulateFields() {
    ApiException validation = ApiException.validation("detail", List.of(new FieldError("f", "m")));
    assertThat(validation.errorCode()).isEqualTo(ApiErrorCode.VALIDATION_ERROR);
    assertThat(validation.getMessage()).isEqualTo("VALIDATION_ERROR");
    assertThat(validation.detail()).isEqualTo("detail");
    assertThat(validation.fieldErrors()).containsExactly(new FieldError("f", "m"));
    assertThat(validation.roundId()).isNull();
    assertThat(validation.roundStatus()).isNull();
    assertThat(validation.retryAfterSeconds()).isNull();
    assertThat(validation.rateLimit()).isNull();

    UUID roundId = UUID.randomUUID();
    ApiException inProgress = ApiException.roundInProgress(roundId, RoundStatus.INITIATED, 7);
    assertThat(inProgress.errorCode()).isEqualTo(ApiErrorCode.ROUND_IN_PROGRESS);
    assertThat(inProgress.roundId()).isEqualTo(roundId);
    assertThat(inProgress.roundStatus()).isEqualTo(RoundStatus.INITIATED);
    assertThat(inProgress.retryAfterSeconds()).isEqualTo(7);
    assertThat(inProgress.fieldErrors()).isNull();

    RateLimitSnapshot snapshot = new RateLimitSnapshot(120, 0, 0);
    ApiException limited = ApiException.rateLimitExceeded(snapshot);
    assertThat(limited.errorCode()).isEqualTo(ApiErrorCode.RATE_LIMIT_EXCEEDED);
    assertThat(limited.retryAfterSeconds()).isEqualTo(1);
    assertThat(limited.rateLimit()).isEqualTo(snapshot);
    assertThat(new RateLimitSnapshot(1, 2, 3)).isEqualTo(new RateLimitSnapshot(1, 2, 3));
    assertThat(new RateLimitSnapshot(1, 2, 3).limit()).isEqualTo(1);
    assertThat(new RateLimitSnapshot(1, 2, 3).remaining()).isEqualTo(2);
    assertThat(new RateLimitSnapshot(1, 2, 3).resetSeconds()).isEqualTo(3);
    assertThat(new FieldError("a", "b")).isEqualTo(new FieldError("a", "b"));
    assertThat(new FieldError("a", "b").field()).isEqualTo("a");
    assertThat(new FieldError("a", "b").message()).isEqualTo("b");

    assertThat(ApiException.gameNotFound().errorCode()).isEqualTo(ApiErrorCode.GAME_NOT_FOUND);
    assertThat(ApiException.roundNotFound().errorCode()).isEqualTo(ApiErrorCode.ROUND_NOT_FOUND);
    assertThat(ApiException.idempotencyKeyConflict().errorCode())
        .isEqualTo(ApiErrorCode.IDEMPOTENCY_KEY_CONFLICT);
    assertThat(ApiException.activeRoundInProgress().errorCode())
        .isEqualTo(ApiErrorCode.ACTIVE_ROUND_IN_PROGRESS);
    assertThat(ApiException.selfExcluded().errorCode()).isEqualTo(ApiErrorCode.SELF_EXCLUDED);
    assertThat(ApiException.insufficientFunds().errorCode())
        .isEqualTo(ApiErrorCode.INSUFFICIENT_FUNDS);
    assertThat(ApiException.wagerNotCommitted().errorCode())
        .isEqualTo(ApiErrorCode.WAGER_NOT_COMMITTED);
    assertThat(ApiException.unauthorized().errorCode()).isEqualTo(ApiErrorCode.UNAUTHORIZED);
    ApiException unavailable = ApiException.serviceUnavailable();
    assertThat(unavailable.errorCode()).isEqualTo(ApiErrorCode.SERVICE_UNAVAILABLE);
    assertThat(unavailable.retryAfterSeconds()).isEqualTo(2);
  }
}
