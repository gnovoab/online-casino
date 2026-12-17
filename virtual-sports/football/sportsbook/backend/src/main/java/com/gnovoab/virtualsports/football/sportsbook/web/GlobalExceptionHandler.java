package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException.FieldError;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.net.URI;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** RFC 7807 leak-free error handling for the Sportsbook Player API. */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  private final String problemTypeBaseUri;

  public GlobalExceptionHandler(
      @Value("${football.errors.problem-type-base-uri:https://online-casino.gnovoab.com/errors}")
          String problemTypeBaseUri) {
    this.problemTypeBaseUri = problemTypeBaseUri;
  }

  @ExceptionHandler(SportsbookApiException.class)
  public ResponseEntity<Object> handleSportsbookApi(SportsbookApiException ex) {
    SportsbookErrorCode code = ex.errorCode();
    return problemResponse(
        code.status(), code, ex.detail() == null ? code.detail() : ex.detail(), ex.fieldErrors());
  }

  @ExceptionHandler(DataAccessException.class)
  public ResponseEntity<Object> handleDataAccess(DataAccessException ex) {
    LOG.warn("sportsbook_db_unavailable error={}", ex.getClass().getSimpleName());
    return problemResponse(
        HttpStatus.SERVICE_UNAVAILABLE, SportsbookErrorCode.SERVICE_UNAVAILABLE, null, List.of());
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<Object> handleUnexpected(Exception ex) {
    LOG.error("sportsbook_unexpected_error error={}", ex.getClass().getSimpleName());
    return problemResponse(
        HttpStatus.SERVICE_UNAVAILABLE, SportsbookErrorCode.SERVICE_UNAVAILABLE, null, List.of());
  }

  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception ex,
      @Nullable Object body,
      HttpHeaders headers,
      HttpStatusCode statusCode,
      WebRequest request) {
    HttpStatus resolvedStatus = HttpStatus.resolve(statusCode.value());
    HttpStatus status =
        resolvedStatus == null
            ? HttpStatus.BAD_REQUEST
            : resolvedStatus.is5xxServerError() ? HttpStatus.SERVICE_UNAVAILABLE : resolvedStatus;
    SportsbookErrorCode code =
        status.is4xxClientError()
            ? SportsbookErrorCode.VALIDATION_ERROR
            : SportsbookErrorCode.SERVICE_UNAVAILABLE;
    String detail = null;
    if (ex instanceof MissingRequestHeaderException missing
        && "Idempotency-Key".equals(missing.getHeaderName())) {
      detail = "Invalid or missing Idempotency-Key header.";
    }
    return problemResponse(status, code, detail, List.of());
  }

  private ResponseEntity<Object> problemResponse(
      HttpStatus status,
      SportsbookErrorCode code,
      @Nullable String detail,
      List<FieldError> fieldErrors) {
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(status, detail == null ? code.detail() : detail);
    problem.setTitle(code.title());
    problem.setType(URI.create(problemTypeBaseUri + "/" + code.slug()));
    problem.setProperty("errorCode", code.name());
    if (!fieldErrors.isEmpty()) {
      problem.setProperty("fieldErrors", fieldErrors);
    }
    return ResponseEntity.status(status)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(problem);
  }
}
