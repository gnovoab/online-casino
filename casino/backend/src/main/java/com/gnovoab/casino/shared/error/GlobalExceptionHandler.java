package com.gnovoab.casino.shared.error;

import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import jakarta.persistence.PersistenceException;
import java.net.URI;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);
  private static final String ERROR_TYPE_PREFIX = "https://casino.gnovoab.com/errors/";
  // Retryable lock-failure SQLSTATEs: 55P03 (lock_not_available, PostgreSQL lock_timeout expiry)
  // and 40P01 (deadlock_detected). Both map uniformly to 503 per board #41 (B1).
  private static final Set<String> RETRYABLE_LOCK_SQL_STATES = Set.of("55P03", "40P01");

  private final RefreshCookieSupport refreshCookieSupport;

  public GlobalExceptionHandler(RefreshCookieSupport refreshCookieSupport) {
    this.refreshCookieSupport = refreshCookieSupport;
  }

  @ExceptionHandler(CasinoException.class)
  public ResponseEntity<ProblemDetail> handleCasinoException(CasinoException ex) {
    if (ex.getStatus().is5xxServerError()) {
      LOG.warn("Service error [{}]: {}", ex.getErrorCode(), ex.getMessage());
    } else {
      LOG.info("Client/business rejection [{}]: {}", ex.getErrorCode(), ex.getMessage());
    }

    String detail = ex.getMessage() != null ? ex.getMessage() : ex.getTitle();
    ProblemDetail problem =
        buildProblemDetail(ex.getStatus(), ex.getTitle(), detail, ex.getErrorCode());
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.status(ex.getStatus()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
    if (ex.getRetryAfterSeconds() != null) {
      builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()));
    }
    if (ex.isClearRefreshCookie()) {
      builder.header(HttpHeaders.SET_COOKIE, refreshCookieSupport.clearRefreshCookie().toString());
    }
    return builder.body(problem);
  }

  /**
   * Retryable lock failures from Spring Data {@code FOR UPDATE} queries surface as {@link
   * PessimisticLockingFailureException} subtypes: {@code CannotAcquireLockException} (SQLSTATE
   * {@code 55P03}, PostgreSQL {@code lock_timeout} expiry) and {@code
   * DeadlockLoserDataAccessException} (SQLSTATE {@code 40P01}). Board #41 maps the supertype to
   * 503, so both are uniformly retryable-503. Only the exception class name is logged here — never
   * the SQL/message, which may embed query text.
   */
  @ExceptionHandler(PessimisticLockingFailureException.class)
  public ResponseEntity<ProblemDetail> handleLockTimeout(PessimisticLockingFailureException ex) {
    LOG.warn("Pessimistic lock failure (retryable): {}", ex.getClass().getName());
    return lockTimeoutResponse();
  }

  /**
   * Raw {@code EntityManager} calls (e.g. {@code pg_advisory_xact_lock}) are not translated by
   * Spring, so lock failures surface as a {@link PersistenceException} whose cause chain holds a
   * retryable SQLSTATE ({@code 55P03} lock timeout or {@code 40P01} deadlock). Other persistence
   * failures delegate to the generic 500 mapping, which logs the full stack server-side
   * (pre-existing {@code handleUnexpectedException} behavior); only the 503 branch here logs
   * class-name only. The response body never carries SQL or stack details either way.
   */
  @ExceptionHandler(PersistenceException.class)
  public ResponseEntity<ProblemDetail> handlePersistenceException(PersistenceException ex) {
    if (isRetryableLockFailure(ex)) {
      LOG.warn("Persistence lock failure (retryable): {}", ex.getClass().getName());
      return lockTimeoutResponse();
    }
    return handleUnexpectedException(ex);
  }

  /**
   * Repository/JDBC paths translate some failures to {@link DataAccessException}; a retryable lock
   * SQLSTATE ({@code 55P03}/{@code 40P01}) or a nested {@link PessimisticLockingFailureException}
   * anywhere in the cause chain maps to the same retryable 503 (class-name-only log), everything
   * else delegates to the generic 500 mapping (full stack logged server-side by the pre-existing
   * generic handler; leak-free body).
   */
  @ExceptionHandler(DataAccessException.class)
  public ResponseEntity<ProblemDetail> handleDataAccessException(DataAccessException ex) {
    if (isRetryableLockFailure(ex)) {
      LOG.warn("Data access lock failure (retryable): {}", ex.getClass().getName());
      return lockTimeoutResponse();
    }
    return handleUnexpectedException(ex);
  }

  private static ResponseEntity<ProblemDetail> lockTimeoutResponse() {
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.SERVICE_UNAVAILABLE,
            "Service Unavailable",
            "A concurrent operation is in progress. Please retry shortly.",
            "SERVICE_UNAVAILABLE");
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  private static boolean isRetryableLockFailure(Throwable ex) {
    Throwable current = ex;
    for (int depth = 0; current != null && depth < 20; depth++) {
      if (current instanceof PessimisticLockingFailureException) {
        return true;
      }
      if (current instanceof SQLException sqlEx) {
        // SQLState may legally be null (e.g. new SQLException("boom")); the immutable set
        // throws NPE on contains(null), which must never escape this handler (B2).
        String sqlState = sqlEx.getSQLState();
        if (sqlState != null && RETRYABLE_LOCK_SQL_STATES.contains(sqlState)) {
          return true;
        }
      }
      current = current.getCause();
    }
    return false;
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ProblemDetail> handleValidationException(
      MethodArgumentNotValidException ex) {
    List<Map<String, String>> fieldErrors =
        ex.getBindingResult().getFieldErrors().stream()
            .map(err ->
                Map.of(
                    "field",
                    err.getField(),
                    "message",
                    err.getDefaultMessage() != null ? err.getDefaultMessage() : "Invalid value"))
            .toList();

    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.BAD_REQUEST,
            "Validation Failed",
            "One or more request fields failed validation.",
            "VALIDATION_ERROR");
    problem.setProperty("fieldErrors", fieldErrors);
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ProblemDetail> handleUnreadableBody(HttpMessageNotReadableException ex) {
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.BAD_REQUEST,
            "Malformed Request",
            "Request body is missing or malformed.",
            "VALIDATION_ERROR");
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(HandlerMethodValidationException.class)
  public ResponseEntity<ProblemDetail> handleMethodValidation(HandlerMethodValidationException ex) {
    LOG.info("Request parameter validation failed");
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.BAD_REQUEST,
            "Validation Failed",
            "A request parameter is malformed or has an unsupported value.",
            "VALIDATION_ERROR");
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<ProblemDetail> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
    LOG.info("Request parameter type mismatch: {}", ex.getName());
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.BAD_REQUEST,
            "Validation Failed",
            "A request parameter is malformed or has an unsupported value.",
            "VALIDATION_ERROR");
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(MissingRequestHeaderException.class)
  public ResponseEntity<ProblemDetail> handleMissingHeader(MissingRequestHeaderException ex) {
    LOG.info("Missing required request header: {}", ex.getHeaderName());
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.BAD_REQUEST,
            "Validation Failed",
            "A required request header is missing.",
            "VALIDATION_ERROR");
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(MissingServletRequestParameterException.class)
  public ResponseEntity<ProblemDetail> handleMissingQueryParameter(
      MissingServletRequestParameterException ex) {
    LOG.info("Missing required query parameter: {}", ex.getParameterName());
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.BAD_REQUEST,
            "Validation Failed",
            "A required query parameter is missing.",
            "VALIDATION_ERROR");
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<ProblemDetail> handleMethodNotSupported(
      HttpRequestMethodNotSupportedException ex) {
    LOG.info("Unsupported HTTP method: {}", ex.getMethod());
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.METHOD_NOT_ALLOWED,
            "Method Not Allowed",
            "HTTP method is not supported for this endpoint.",
            "METHOD_NOT_ALLOWED");
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON);
    if (ex.getSupportedHttpMethods() != null && !ex.getSupportedHttpMethods().isEmpty()) {
      builder.allow(
          ex.getSupportedHttpMethods().toArray(org.springframework.http.HttpMethod[]::new));
    }
    return builder.body(problem);
  }

  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<ProblemDetail> handleNoResourceFound(NoResourceFoundException ex) {
    LOG.info("Resource not found: {}", ex.getResourcePath());
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.NOT_FOUND,
            "Not Found",
            "The requested resource does not exist.",
            "NOT_FOUND");
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ProblemDetail> handleUnexpectedException(Exception ex) {
    LOG.error("Unhandled server error", ex);
    ProblemDetail problem =
        buildProblemDetail(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "Internal Server Error",
            "An unexpected error occurred.",
            "INTERNAL_ERROR");
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  private static ProblemDetail buildProblemDetail(
      HttpStatus status, String title, String detail, String errorCode) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setType(
        URI.create(ERROR_TYPE_PREFIX + errorCode.toLowerCase(Locale.ROOT).replace('_', '-')));
    problem.setTitle(title);
    problem.setProperty("errorCode", errorCode);
    return problem;
  }
}
