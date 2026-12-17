package com.gnovoab.casino.slot.math.config;

/**
 * Fail-fast math artifact validation error identifying the offending source file and JSON field
 * path (AC-MATH-4…8). The message is always {@code source: field: reason}.
 */
public class MathValidationException extends RuntimeException {

  private final String source;
  private final String field;

  public MathValidationException(String source, String field, String reason) {
    super(source + ": " + field + ": " + reason);
    this.source = source;
    this.field = field;
  }

  public MathValidationException(String source, String field, String reason, Throwable cause) {
    super(source + ": " + field + ": " + reason, cause);
    this.source = source;
    this.field = field;
  }

  public String source() {
    return source;
  }

  public String field() {
    return field;
  }
}
