package com.gnovoab.virtualsports.football.engine.snapshot.web;

import com.gnovoab.virtualsports.football.engine.config.ApiProblems;
import com.gnovoab.virtualsports.football.engine.config.ErrorProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.MatchNotFoundException;
import com.gnovoab.virtualsports.football.engine.snapshot.RequestValidationException;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotApiError;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * RFC 7807 error handling for the Snapshot API: stable errorCode values, static leak-free messages,
 * 400 validation fieldErrors, 404 MATCH_NOT_FOUND, 405 non-GET, and 503 for
 * DB/lock(timeout/deadlock) failures.
 */
@RestControllerAdvice
public class SnapshotExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(SnapshotExceptionHandler.class);

  private final ErrorProperties errorProperties;

  public SnapshotExceptionHandler(ErrorProperties errorProperties) {
    this.errorProperties = errorProperties;
  }

  @ExceptionHandler(RequestValidationException.class)
  public ResponseEntity<Object> handleRequestValidation(RequestValidationException ex) {
    return problem(
        SnapshotApiError.VALIDATION_ERROR,
        List.of(new FieldErrorDetail(ex.field(), ex.fieldMessage())));
  }

  @ExceptionHandler(MatchNotFoundException.class)
  public ResponseEntity<Object> handleMatchNotFound(MatchNotFoundException ex) {
    return problem(SnapshotApiError.MATCH_NOT_FOUND, null);
  }

  @ExceptionHandler({DataAccessException.class, TransactionException.class})
  public ResponseEntity<Object> handleServiceUnavailable(RuntimeException ex) {
    LOG.warn("Snapshot read path unavailable: {}", ex.getClass().getSimpleName());
    return problem(SnapshotApiError.SERVICE_UNAVAILABLE, null);
  }

  @Override
  protected ResponseEntity<Object> handleHttpRequestMethodNotSupported(
      HttpRequestMethodNotSupportedException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    ProblemDetail problem =
        ApiProblems.create(
            errorProperties.problemTypeBaseUri(),
            HttpStatus.METHOD_NOT_ALLOWED,
            "METHOD_NOT_ALLOWED",
            "Method Not Allowed",
            "Only GET is supported for the Snapshot API.");
    return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  @Override
  protected ResponseEntity<Object> handleTypeMismatch(
      TypeMismatchException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    String field = ex.getPropertyName() == null ? "request" : ex.getPropertyName();
    return problem(
        SnapshotApiError.VALIDATION_ERROR,
        List.of(new FieldErrorDetail(field, "must be a valid value")));
  }

  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    return problem(
        SnapshotApiError.VALIDATION_ERROR,
        List.of(new FieldErrorDetail("request", "malformed request")));
  }

  @Override
  protected ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException ex,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    return problem(
        SnapshotApiError.VALIDATION_ERROR,
        List.of(new FieldErrorDetail("request", "request validation failed")));
  }

  private ResponseEntity<Object> problem(
      SnapshotApiError error, @Nullable List<FieldErrorDetail> fieldErrors) {
    ProblemDetail problem = error.toProblem(errorProperties);
    if (fieldErrors != null) {
      problem.setProperty("fieldErrors", fieldErrors);
    }
    return ResponseEntity.status(error.status())
        .contentType(MediaType.APPLICATION_PROBLEM_JSON)
        .body(problem);
  }

  public record FieldErrorDetail(String field, String message) {}
}
