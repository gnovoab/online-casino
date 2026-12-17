package com.gnovoab.virtualsports.football.sportsbook.shared;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** Application-level API failure carrying a static leak-free error code. */
public class SportsbookApiException extends RuntimeException {

  private final SportsbookErrorCode errorCode;
  private final String detail;
  private final List<FieldError> fieldErrors;

  public SportsbookApiException(SportsbookErrorCode errorCode) {
    this(errorCode, errorCode.detail(), List.of());
  }

  public SportsbookApiException(SportsbookErrorCode errorCode, String detail) {
    this(errorCode, detail, List.of());
  }

  public SportsbookApiException(
      SportsbookErrorCode errorCode, String detail, List<FieldError> fieldErrors) {
    super(errorCode.name());
    this.errorCode = errorCode;
    this.detail = detail;
    this.fieldErrors = List.copyOf(fieldErrors);
  }

  public SportsbookErrorCode errorCode() {
    return errorCode;
  }

  public String detail() {
    return detail;
  }

  public List<FieldError> fieldErrors() {
    return fieldErrors;
  }

  public record FieldError(String field, String message) {}

  public static SportsbookApiException validation(String field, String message) {
    return new SportsbookApiException(
        SportsbookErrorCode.VALIDATION_ERROR,
        SportsbookErrorCode.VALIDATION_ERROR.detail(),
        List.of(new FieldError(field, message)));
  }

  public static SportsbookApiException validationWithDetail(
      String detail, @Nullable List<FieldError> fieldErrors) {
    return new SportsbookApiException(
        SportsbookErrorCode.VALIDATION_ERROR,
        detail,
        fieldErrors == null ? List.of() : fieldErrors);
  }
}
