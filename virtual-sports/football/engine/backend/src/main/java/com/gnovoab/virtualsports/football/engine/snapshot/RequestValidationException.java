package com.gnovoab.virtualsports.football.engine.snapshot;

/** Snapshot request validation failure carrying a leak-free field/message pair. */
public class RequestValidationException extends RuntimeException {

  private static final long serialVersionUID = 1L;
  private final String field;
  private final String fieldMessage;

  public RequestValidationException(String field, String fieldMessage) {
    super(field + ": " + fieldMessage);
    this.field = field;
    this.fieldMessage = fieldMessage;
  }

  public String field() {
    return field;
  }

  public String fieldMessage() {
    return fieldMessage;
  }
}
