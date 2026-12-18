package com.gnovoab.virtualsports.football.sportsbook.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException.FieldError;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.WebRequest;

@DisplayName("Sportsbook GlobalExceptionHandler RFC 7807 mapping")
@SuppressWarnings("NullAway")
class GlobalExceptionHandlerTest {

  private final GlobalExceptionHandler handler =
      new GlobalExceptionHandler("https://online-casino.gnovoab.com/errors");

  @Test
  @DisplayName("maps application errors with static error code and field errors")
  void mapsApplicationErrors() {
    ResponseEntity<Object> response =
        handler.handleSportsbookApi(
            SportsbookApiException.validationWithDetail(
                "Static detail.", List.of(new FieldError("stake", "invalid"))));
    ProblemDetail body = (ProblemDetail) response.getBody();
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(body).isNotNull();
    assertThat(body.getStatus()).isEqualTo(400);
    assertThat(body.getDetail()).isEqualTo("Static detail.");
    assertThat(body.getProperties()).containsEntry("errorCode", "VALIDATION_ERROR");
    assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");

    ResponseEntity<Object> defaultDetail =
        handler.handleSportsbookApi(
            new SportsbookApiException(SportsbookErrorCode.BET_NOT_FOUND, null));
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(((ProblemDetail) defaultDetail.getBody()).getDetail())
        .isEqualTo(SportsbookErrorCode.BET_NOT_FOUND.detail());
  }

  @Test
  @DisplayName("maps data access and unexpected failures to 503 service unavailable")
  void mapsInfrastructureFailuresTo503() {
    ResponseEntity<Object> data =
        handler.handleDataAccess(new DataAccessResourceFailureException("db down"));
    assertThat(data.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(((ProblemDetail) data.getBody()).getProperties())
        .containsEntry("errorCode", "SERVICE_UNAVAILABLE");

    ResponseEntity<Object> unexpected = handler.handleUnexpected(new IllegalStateException("boom"));
    assertThat(unexpected.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
  }

  @Test
  @DisplayName("translates framework exceptions and unsupported status codes safely")
  void translatesFrameworkExceptions() throws Exception {
    ResponseEntity<Object> badRequest =
        handler.handleExceptionInternal(
            new IllegalStateException("bad"),
            null,
            new HttpHeaders(),
            HttpStatusCode.valueOf(400),
            mock(WebRequest.class));
    assertThat(badRequest.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(((ProblemDetail) badRequest.getBody()).getProperties())
        .containsEntry("errorCode", "VALIDATION_ERROR");

    ResponseEntity<Object> serverError =
        handler.handleExceptionInternal(
            new IllegalStateException("down"),
            null,
            new HttpHeaders(),
            HttpStatusCode.valueOf(500),
            mock(WebRequest.class));
    assertThat(serverError.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

    ResponseEntity<Object> unknownStatus =
        handler.handleExceptionInternal(
            new IllegalStateException("odd"),
            null,
            new HttpHeaders(),
            HttpStatusCode.valueOf(999),
            mock(WebRequest.class));
    assertThat(unknownStatus.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

    ResponseEntity<Object> missingHeader =
        handler.handleExceptionInternal(
            new org.springframework.web.bind.MissingRequestHeaderException(
                "Idempotency-Key",
                new org.springframework.core.MethodParameter(
                    GlobalExceptionHandlerTest.class.getDeclaredMethod(
                        "headerParameter", String.class),
                    0)),
            null,
            new HttpHeaders(),
            HttpStatusCode.valueOf(400),
            mock(WebRequest.class));
    assertThat(((ProblemDetail) missingHeader.getBody()).getDetail())
        .isEqualTo("Invalid or missing Idempotency-Key header.");
  }

  @SuppressWarnings("unused")
  private static void headerParameter(String value) {}
}
