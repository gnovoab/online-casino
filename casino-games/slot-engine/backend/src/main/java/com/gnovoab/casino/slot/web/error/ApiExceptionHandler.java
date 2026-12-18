package com.gnovoab.casino.slot.web.error;

import com.gnovoab.casino.slot.shared.ApiErrorCode;
import com.gnovoab.casino.slot.shared.ApiException;
import com.gnovoab.casino.slot.shared.CorrelationIdFilter;
import com.gnovoab.casino.slot.shared.RateLimitSnapshot;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Leak-free RFC 7807 mapping for {@link ApiException} including retry/rate-limit headers. */
@RestControllerAdvice
public class ApiExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

  public static final String RATE_LIMIT_LIMIT = "RateLimit-Limit";
  public static final String RATE_LIMIT_REMAINING = "RateLimit-Remaining";
  public static final String RATE_LIMIT_RESET = "RateLimit-Reset";

  @ExceptionHandler(ApiException.class)
  public ResponseEntity<ProblemResponse> handle(ApiException ex) {
    ApiErrorCode code = ex.errorCode();
    ProblemResponse body =
        new ProblemResponse(
            code.typeUri(),
            code.title(),
            code.httpStatus(),
            ex.detail(),
            code.code(),
            ex.fieldErrors(),
            ex.roundId(),
            ex.roundStatus());
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.status(HttpStatus.valueOf(code.httpStatus()))
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .header(HttpHeaders.CACHE_CONTROL, "no-store");
    addRetryAfter(builder, ex.retryAfterSeconds());
    addRateLimit(builder, ex.rateLimit());
    return builder.body(body);
  }

  /**
   * Catch-all for unexpected server/DB failures: return a static, non-leaking 503 ProblemDetail and
   * log only the exception class plus the validated correlation id (never messages/PII).
   */
  @ExceptionHandler(Exception.class)
  public ResponseEntity<ProblemResponse> handleUnexpected(Exception ex) {
    LOG.error(
        "Unhandled server exception correlationId={} exception={}",
        MDC.get(CorrelationIdFilter.MDC_KEY),
        ex.getClass().getName());
    return handle(ApiException.serviceUnavailable());
  }

  static void addRetryAfter(
      ResponseEntity.BodyBuilder builder, @Nullable Integer retryAfterSeconds) {
    if (retryAfterSeconds != null) {
      builder.header(HttpHeaders.RETRY_AFTER, Integer.toString(retryAfterSeconds));
    }
  }

  public static void addRateLimit(
      ResponseEntity.BodyBuilder builder, @Nullable RateLimitSnapshot rateLimit) {
    if (rateLimit != null) {
      builder.header(RATE_LIMIT_LIMIT, Integer.toString(rateLimit.limit()));
      builder.header(RATE_LIMIT_REMAINING, Integer.toString(rateLimit.remaining()));
      builder.header(RATE_LIMIT_RESET, Integer.toString(rateLimit.resetSeconds()));
    }
  }
}
