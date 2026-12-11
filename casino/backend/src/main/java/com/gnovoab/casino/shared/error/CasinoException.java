package com.gnovoab.casino.shared.error;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;

public class CasinoException extends RuntimeException {

  private final HttpStatus status;
  private final String errorCode;
  private final String title;
  private final @Nullable Long retryAfterSeconds;

  public CasinoException(HttpStatus status, String errorCode, String title, String detail) {
    this(status, errorCode, title, detail, null);
  }

  public CasinoException(
      HttpStatus status,
      String errorCode,
      String title,
      String detail,
      @Nullable Long retryAfterSeconds) {
    super(detail);
    this.status = status;
    this.errorCode = errorCode;
    this.title = title;
    this.retryAfterSeconds = retryAfterSeconds;
  }

  public HttpStatus getStatus() {
    return status;
  }

  public String getErrorCode() {
    return errorCode;
  }

  public String getTitle() {
    return title;
  }

  public @Nullable Long getRetryAfterSeconds() {
    return retryAfterSeconds;
  }
}
