package com.gnovoab.virtualsports.football.sportsbook.feed;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Safe W3C trace/correlation header extraction (only traceparent/tracestate/x-correlation-id). */
public record FeedTraceHeaders(
    @Nullable String traceParent, @Nullable String traceState, @Nullable String correlationId) {

  public static final String TRACEPARENT = "traceparent";
  public static final String TRACESTATE = "tracestate";
  public static final String CORRELATION_ID = "x-correlation-id";
  private static final Pattern TRACEPARENT_PATTERN =
      Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

  public static FeedTraceHeaders fromHeaders(
      @Nullable String traceParent, @Nullable String traceState, @Nullable String correlationId) {
    return new FeedTraceHeaders(
        validTraceParent(traceParent),
        traceState == null || traceState.isBlank() || traceState.length() > 512 ? null : traceState,
        validCorrelation(correlationId));
  }

  public static FeedTraceHeaders fromJson(String headersJson, JsonMapper jsonMapper) {
    if (headersJson == null || headersJson.isBlank()) {
      return new FeedTraceHeaders(null, null, null);
    }
    try {
      JsonNode root = jsonMapper.readTree(headersJson);
      if (root == null || !root.isObject()) {
        return new FeedTraceHeaders(null, null, null);
      }
      return fromHeaders(
          text(root, TRACEPARENT), text(root, TRACESTATE), text(root, CORRELATION_ID));
    } catch (JacksonException ex) {
      return new FeedTraceHeaders(null, null, null);
    }
  }

  public String toJson(JsonMapper jsonMapper) {
    Map<String, String> values = new LinkedHashMap<>();
    if (traceParent != null) {
      values.put(TRACEPARENT, traceParent);
    }
    if (traceState != null) {
      values.put(TRACESTATE, traceState);
    }
    if (correlationId != null) {
      values.put(CORRELATION_ID, correlationId);
    }
    return jsonMapper.writeValueAsString(values);
  }

  private static @Nullable String text(JsonNode root, String field) {
    JsonNode node = root.get(field);
    return node != null && node.isString() ? node.asString() : null;
  }

  private static @Nullable String validTraceParent(@Nullable String value) {
    return value != null && TRACEPARENT_PATTERN.matcher(value).matches() ? value : null;
  }

  private static @Nullable String validCorrelation(@Nullable String value) {
    return value != null && CORRELATION_PATTERN.matcher(value).matches() ? value : null;
  }
}
