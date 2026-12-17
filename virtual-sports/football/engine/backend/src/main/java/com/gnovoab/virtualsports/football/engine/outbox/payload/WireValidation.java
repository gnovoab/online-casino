package com.gnovoab.virtualsports.football.engine.outbox.payload;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/** Contract-shape validation helpers shared by AsyncAPI payload records. */
public final class WireValidation {

  private static final Pattern ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
  private static final Pattern DECIMAL_ODDS =
      Pattern.compile("^(?:[1-9][0-9]*)(?:\\.[0-9]{1,4})?$");
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

  private WireValidation() {}

  public static String requireId(String value, String field) {
    requireText(value, field, 64);
    if (!ID.matcher(value).matches()) {
      throw new IllegalArgumentException(field + " must match the identifier pattern");
    }
    return value;
  }

  public static String requireText(String value, String field, int maxLength) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + " must not be blank");
    }
    if (value.length() > maxLength) {
      throw new IllegalArgumentException(field + " exceeds maximum length");
    }
    return value;
  }

  public static String requireUuid(String value, String field) {
    if (value == null || !UUID_PATTERN.matcher(value).matches()) {
      throw new IllegalArgumentException(field + " must be a UUID");
    }
    UUID.fromString(value);
    return value;
  }

  public static String requireDecimalOdds(String value, String field) {
    if (value == null || !DECIMAL_ODDS.matcher(value).matches()) {
      throw new IllegalArgumentException(field + " must be a positive decimal string");
    }
    return value;
  }

  public static Instant requireInstant(Instant value, String field) {
    if (value == null) {
      throw new IllegalArgumentException(field + " must not be null");
    }
    return value;
  }

  public static int requireSchemaVersion(int schemaVersion) {
    if (schemaVersion != 1) {
      throw new IllegalArgumentException("schemaVersion must be 1");
    }
    return schemaVersion;
  }
}
