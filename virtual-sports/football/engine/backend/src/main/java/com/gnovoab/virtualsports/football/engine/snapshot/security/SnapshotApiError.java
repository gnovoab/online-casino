package com.gnovoab.virtualsports.football.engine.snapshot.security;

import com.gnovoab.virtualsports.football.engine.config.ApiProblems;
import com.gnovoab.virtualsports.football.engine.config.ErrorProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** Stable Snapshot API error catalogue (RFC 7807 errorCode/title/detail/status). */
public enum SnapshotApiError {
  VALIDATION_ERROR(HttpStatus.BAD_REQUEST, "Validation Error", "Request validation failed."),
  UNAUTHORIZED(
      HttpStatus.UNAUTHORIZED,
      "Unauthorized",
      "Missing, invalid, or expired snapshot reader authentication credentials."),
  FORBIDDEN(
      HttpStatus.FORBIDDEN, "Forbidden", "Snapshot reader is not authorized to read snapshots."),
  MATCH_NOT_FOUND(
      HttpStatus.NOT_FOUND, "Match Not Found", "No snapshot exists for the requested match."),
  RATE_LIMIT_EXCEEDED(
      HttpStatus.TOO_MANY_REQUESTS,
      "Too Many Requests",
      "Snapshot reader rate limit exceeded. Retry after the indicated delay."),
  SERVICE_UNAVAILABLE(
      HttpStatus.SERVICE_UNAVAILABLE,
      "Service Unavailable",
      "Snapshot service is temporarily unavailable. Retry with bounded backoff.");

  private final HttpStatus status;
  private final String title;
  private final String detail;

  SnapshotApiError(HttpStatus status, String title, String detail) {
    this.status = status;
    this.title = title;
    this.detail = detail;
  }

  public HttpStatus status() {
    return status;
  }

  public String title() {
    return title;
  }

  public String detail() {
    return detail;
  }

  public ProblemDetail toProblem(ErrorProperties errorProperties) {
    return ApiProblems.create(errorProperties.problemTypeBaseUri(), status, name(), title, detail);
  }
}
