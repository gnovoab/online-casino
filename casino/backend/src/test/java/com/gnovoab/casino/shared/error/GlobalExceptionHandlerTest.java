package com.gnovoab.casino.shared.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import jakarta.persistence.PersistenceException;
import java.net.URI;
import java.sql.SQLException;
import java.util.Objects;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

@DisplayName("GlobalExceptionHandler Lock-Timeout Mapping Tests (board #41)")
class GlobalExceptionHandlerTest {

  private static final String SECRET_SQL = "SELECT secret_column FROM hidden_table";

  private GlobalExceptionHandler handler;

  @BeforeEach
  void setUp() {
    handler = new GlobalExceptionHandler(mock(RefreshCookieSupport.class));
  }

  @Test
  @DisplayName("PessimisticLockingFailureException maps to retryable 503 SERVICE_UNAVAILABLE")
  void pessimisticLockingFailureMapsTo503() {
    PessimisticLockingFailureException ex =
        new PessimisticLockingFailureException(SECRET_SQL, sql("55P03"));

    ResponseEntity<ProblemDetail> response = handler.handleLockTimeout(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName("PersistenceException with SQLSTATE 55P03 in cause chain maps to 503")
  void persistenceExceptionWith55P03MapsTo503() {
    PersistenceException ex = new PersistenceException(SECRET_SQL, sql("55P03"));

    ResponseEntity<ProblemDetail> response = handler.handlePersistenceException(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName("Deeply wrapped SQLSTATE 55P03 still maps to 503")
  void deeplyWrapped55P03MapsTo503() {
    PersistenceException ex =
        new PersistenceException("outer", new IllegalStateException("middle", sql("55P03")));

    ResponseEntity<ProblemDetail> response = handler.handlePersistenceException(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName("PersistenceException without 55P03 delegates to the generic 500 mapping")
  void persistenceExceptionWithout55P03MapsTo500() {
    PersistenceException ex = new PersistenceException(SECRET_SQL, sql("23505"));

    ResponseEntity<ProblemDetail> response = handler.handlePersistenceException(ex);

    assertInternalError500(response);
  }

  @Test
  @DisplayName("DataAccessException with SQLSTATE 55P03 maps to 503")
  void dataAccessExceptionWith55P03MapsTo503() {
    DataAccessResourceFailureException ex =
        new DataAccessResourceFailureException(SECRET_SQL, sql("55P03"));

    ResponseEntity<ProblemDetail> response = handler.handleDataAccessException(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName("DataAccessException without 55P03 delegates to the generic 500 mapping")
  void dataAccessExceptionWithout55P03MapsTo500() {
    DataAccessResourceFailureException ex =
        new DataAccessResourceFailureException(SECRET_SQL, sql("08006"));

    ResponseEntity<ProblemDetail> response = handler.handleDataAccessException(ex);

    assertInternalError500(response);
  }

  @Test
  @DisplayName(
      "B1: DeadlockLoserDataAccessException (40P01 subtype of PessimisticLockingFailure) maps to 503")
  void deadlockLoserMapsTo503() {
    DeadlockLoserDataAccessException ex =
        new DeadlockLoserDataAccessException(SECRET_SQL, sql("40P01"));

    ResponseEntity<ProblemDetail> response = handler.handleLockTimeout(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName("B1: PersistenceException with SQLSTATE 40P01 (deadlock) maps to 503")
  void persistenceExceptionWith40P01MapsTo503() {
    PersistenceException ex = new PersistenceException(SECRET_SQL, sql("40P01"));

    ResponseEntity<ProblemDetail> response = handler.handlePersistenceException(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName("B1: DeadlockLoser via DataAccessException handler also maps to 503")
  void deadlockLoserViaDataAccessHandlerMapsTo503() {
    DeadlockLoserDataAccessException ex =
        new DeadlockLoserDataAccessException(SECRET_SQL, sql("40P01"));

    ResponseEntity<ProblemDetail> response = handler.handleDataAccessException(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName(
      "S-4: wrapper around PessimisticLockingFailureException (no SQLException in chain) maps to 503")
  void wrappedPessimisticLockingFailureMapsTo503() {
    PersistenceException ex =
        new PersistenceException(
            "outer",
            new IllegalStateException(
                "middle", new PessimisticLockingFailureException(SECRET_SQL)));

    ResponseEntity<ProblemDetail> response = handler.handlePersistenceException(ex);

    assertLockTimeout503(response);
  }

  @Test
  @DisplayName(
      "B2: PersistenceException wrapping SQLException with null SQLState delegates to 500 without throwing")
  void persistenceExceptionWithNullSqlStateDelegatesTo500() {
    PersistenceException ex = new PersistenceException(SECRET_SQL, new SQLException(SECRET_SQL));

    ResponseEntity<ProblemDetail> response = handler.handlePersistenceException(ex);

    assertInternalError500(response);
  }

  @Test
  @DisplayName(
      "B2: DataAccessException wrapping SQLException with null SQLState delegates to 500 without throwing")
  void dataAccessExceptionWithNullSqlStateDelegatesTo500() {
    DataAccessResourceFailureException ex =
        new DataAccessResourceFailureException(SECRET_SQL, new SQLException(SECRET_SQL));

    ResponseEntity<ProblemDetail> response = handler.handleDataAccessException(ex);

    assertInternalError500(response);
  }

  @Test
  @DisplayName("Unrelated runtime exception still maps to generic 500 INTERNAL_ERROR")
  void unexpectedExceptionMapsTo500() {
    ResponseEntity<ProblemDetail> response =
        handler.handleUnexpectedException(new IllegalArgumentException(SECRET_SQL));

    assertInternalError500(response);
  }

  private static SQLException sql(String sqlState) {
    return new SQLException(SECRET_SQL, sqlState);
  }

  private static void assertLockTimeout503(ResponseEntity<ProblemDetail> response) {
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getHeaders().getContentType())
        .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    ProblemDetail body = Objects.requireNonNull(response.getBody());
    assertThat(body.getType())
        .isEqualTo(URI.create("https://casino.gnovoab.com/errors/service-unavailable"));
    assertThat(body.getTitle()).isEqualTo("Service Unavailable");
    assertThat(body.getStatus()).isEqualTo(503);
    assertThat(body.getDetail())
        .isEqualTo("A concurrent operation is in progress. Please retry shortly.")
        .doesNotContain(SECRET_SQL);
    assertThat(body.getProperties()).containsEntry("errorCode", "SERVICE_UNAVAILABLE");
  }

  private static void assertInternalError500(ResponseEntity<ProblemDetail> response) {
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getHeaders().getContentType())
        .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    ProblemDetail body = Objects.requireNonNull(response.getBody());
    assertThat(body.getType())
        .isEqualTo(URI.create("https://casino.gnovoab.com/errors/internal-error"));
    assertThat(body.getTitle()).isEqualTo("Internal Server Error");
    assertThat(body.getStatus()).isEqualTo(500);
    assertThat(body.getDetail())
        .isEqualTo("An unexpected error occurred.")
        .doesNotContain(SECRET_SQL);
    assertThat(body.getProperties()).containsEntry("errorCode", "INTERNAL_ERROR");
  }
}
