package com.gnovoab.virtualsports.football.engine.outbox;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Persisted Kafka record headers: required W3C {@code traceparent}, optional {@code tracestate} and
 * validated {@code x-correlation-id}. Extra headers (e.g. baggage/JWT) are rejected.
 */
public record OutboxHeaders(
    String traceparent, @Nullable String tracestate, @Nullable String correlationId) {

  public static final String TRACEPARENT = "traceparent";
  public static final String TRACESTATE = "tracestate";
  public static final String CORRELATION_ID = "x-correlation-id";

  private static final Set<String> ALLOWED_KEYS = Set.of(TRACEPARENT, TRACESTATE, CORRELATION_ID);
  private static final Pattern TRACEPARENT_PATTERN =
      Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

  public OutboxHeaders {
    if (traceparent == null || !TRACEPARENT_PATTERN.matcher(traceparent).matches()) {
      throw new IllegalArgumentException("traceparent must be a valid W3C traceparent");
    }
    if (tracestate != null && (tracestate.isBlank() || tracestate.length() > 512)) {
      throw new IllegalArgumentException("tracestate must be non-blank and at most 512 chars");
    }
    if (correlationId != null && !CORRELATION_PATTERN.matcher(correlationId).matches()) {
      throw new IllegalArgumentException("x-correlation-id must match the validated pattern");
    }
  }

  public Map<String, String> toMap() {
    Map<String, String> map = new LinkedHashMap<>();
    map.put(TRACEPARENT, traceparent);
    if (tracestate != null) {
      map.put(TRACESTATE, tracestate);
    }
    if (correlationId != null) {
      map.put(CORRELATION_ID, correlationId);
    }
    return map;
  }

  public static OutboxHeaders fromMap(Map<String, String> map) {
    for (String key : map.keySet()) {
      if (!ALLOWED_KEYS.contains(key)) {
        throw new IllegalArgumentException("Unsupported outbox header: " + key);
      }
    }
    String traceparent = map.get(TRACEPARENT);
    if (traceparent == null) {
      throw new IllegalArgumentException("traceparent header is required");
    }
    return new OutboxHeaders(traceparent, map.get(TRACESTATE), map.get(CORRELATION_ID));
  }
}
