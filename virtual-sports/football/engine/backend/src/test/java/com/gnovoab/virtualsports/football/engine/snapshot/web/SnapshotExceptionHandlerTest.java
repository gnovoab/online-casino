package com.gnovoab.virtualsports.football.engine.snapshot.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.gnovoab.virtualsports.football.engine.config.ErrorProperties;
import com.gnovoab.virtualsports.football.engine.snapshot.MatchNotFoundException;
import com.gnovoab.virtualsports.football.engine.snapshot.RequestValidationException;
import java.sql.SQLException;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

@DisplayName("SnapshotExceptionHandler — RFC 7807 statuses and static leak-free messages")
class SnapshotExceptionHandlerTest {

  private final SnapshotExceptionHandler handler =
      new SnapshotExceptionHandler(new ErrorProperties("https://engine.gnovoab.com/errors"));

  private static ProblemDetail body(ResponseEntity<Object> response) {
    return (ProblemDetail) Objects.requireNonNull(response.getBody());
  }

  private static String typeOf(ProblemDetail problem) {
    return Objects.requireNonNull(problem.getType()).toString();
  }

  @Test
  @DisplayName("maps validation errors to 400 with fieldErrors and static detail")
  void mappingValidationException() {
    ResponseEntity<Object> response =
        handler.handleRequestValidation(
            new RequestValidationException("pageSize", "must be less than or equal to 100"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getHeaders().getContentType())
        .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    ProblemDetail problem = body(response);
    assertThat(problem.getStatus()).isEqualTo(400);
    assertThat(typeOf(problem)).isEqualTo("https://engine.gnovoab.com/errors/validation-error");
    assertThat(problem.getTitle()).isEqualTo("Validation Error");
    assertThat(problem.getDetail()).isEqualTo("Request validation failed.");
    assertThat(Objects.requireNonNull(problem.getProperties()))
        .containsEntry("errorCode", "VALIDATION_ERROR");
    assertThat(String.valueOf(Objects.requireNonNull(problem.getProperties()).get("fieldErrors")))
        .contains("pageSize")
        .contains("must be less than or equal to 100");
  }

  @Test
  @DisplayName("maps unknown match to 404 MATCH_NOT_FOUND")
  void mappingMatchNotFound() {
    ResponseEntity<Object> response = handler.handleMatchNotFound(new MatchNotFoundException());

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    ProblemDetail problem = body(response);
    assertThat(typeOf(problem)).isEqualTo("https://engine.gnovoab.com/errors/match-not-found");
    assertThat(problem.getTitle()).isEqualTo("Match Not Found");
    assertThat(problem.getDetail()).isEqualTo("No snapshot exists for the requested match.");
    assertThat(Objects.requireNonNull(problem.getProperties()))
        .containsEntry("errorCode", "MATCH_NOT_FOUND");
  }

  @Test
  @DisplayName("maps PostgreSQL 55P03 lock timeout and 40P01 deadlock DataAccessExceptions to 503")
  void mappingLockTimeoutTo503() {
    CannotAcquireLockException lockTimeout =
        new CannotAcquireLockException(
            "ERROR: canceling statement due to lock timeout",
            new SQLException("canceling statement due to lock timeout", "55P03"));
    CannotAcquireLockException deadlock =
        new CannotAcquireLockException(
            "ERROR: deadlock detected", new SQLException("deadlock detected", "40P01"));

    for (RuntimeException ex : new RuntimeException[] {lockTimeout, deadlock}) {
      ResponseEntity<Object> response = handler.handleServiceUnavailable(ex);
      assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
      ProblemDetail problem = body(response);
      assertThat(typeOf(problem))
          .isEqualTo("https://engine.gnovoab.com/errors/service-unavailable");
      assertThat(problem.getTitle()).isEqualTo("Service Unavailable");
      assertThat(problem.getDetail())
          .isEqualTo("Snapshot service is temporarily unavailable. Retry with bounded backoff.");
      assertThat(Objects.requireNonNull(problem.getProperties()))
          .containsEntry("errorCode", "SERVICE_UNAVAILABLE");
    }
    ResponseEntity<Object> transactionTimeout =
        handler.handleServiceUnavailable(new TransactionTimedOutException("timed out"));
    assertThat(transactionTimeout.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
  }

  @Test
  @DisplayName("returns 405 METHOD_NOT_ALLOWED RFC 7807 for non-GET on matched routes")
  void mappingMethodNotSupported() {
    ResponseEntity<Object> response =
        handler.handleHttpRequestMethodNotSupported(
            new HttpRequestMethodNotSupportedException("POST"),
            new HttpHeaders(),
            HttpStatus.METHOD_NOT_ALLOWED,
            mock(WebRequest.class));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
    assertThat(response.getHeaders().getContentType())
        .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    ProblemDetail problem = body(response);
    assertThat(problem.getTitle()).isEqualTo("Method Not Allowed");
    assertThat(Objects.requireNonNull(problem.getProperties()))
        .containsEntry("errorCode", "METHOD_NOT_ALLOWED");
  }

  @Test
  @DisplayName(
      "maps type mismatch, unreadable body, and method validation to 400 leak-free problems")
  void mappingFrameworkValidationErrors() {
    ResponseEntity<Object> typeMismatch =
        handler.handleTypeMismatch(
            new TypeMismatchException("abc", Integer.class),
            new HttpHeaders(),
            HttpStatus.BAD_REQUEST,
            mock(WebRequest.class));
    assertThat(typeMismatch.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(body(typeMismatch).getDetail()).isEqualTo("Request validation failed.");
    assertThat(String.valueOf(typeMismatch.getBody())).doesNotContain("abc");

    TypeMismatchException namedMismatch = new TypeMismatchException("abc", Integer.class);
    namedMismatch.initPropertyName("page");
    ResponseEntity<Object> named =
        handler.handleTypeMismatch(
            namedMismatch, new HttpHeaders(), HttpStatus.BAD_REQUEST, mock(WebRequest.class));
    assertThat(named.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(String.valueOf(named.getBody())).contains("page").doesNotContain("abc");

    ResponseEntity<Object> notReadable =
        handler.handleHttpMessageNotReadable(
            mock(HttpMessageNotReadableException.class),
            new HttpHeaders(),
            HttpStatus.BAD_REQUEST,
            mock(WebRequest.class));
    assertThat(notReadable.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

    ResponseEntity<Object> methodValidation =
        handler.handleHandlerMethodValidationException(
            mock(HandlerMethodValidationException.class),
            new HttpHeaders(),
            HttpStatus.BAD_REQUEST,
            mock(WebRequest.class));
    assertThat(methodValidation.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }
}
