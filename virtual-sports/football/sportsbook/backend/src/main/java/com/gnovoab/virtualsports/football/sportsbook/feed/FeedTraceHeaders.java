package com.gnovoab.virtualsports.football.sportsbook.feed;

import com.gnovoab.virtualsports.football.sportsbook.shared.TraceHeaderValidator;
import java.util.LinkedHashMap;
import java.util.Map;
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

  public static FeedTraceHeaders fromHeaders(
      @Nullable String traceParent, @Nullable String traceState, @Nullable String correlationId) {
    return new FeedTraceHeaders(
        TraceHeaderValidator.validTraceParent(traceParent),
        TraceHeaderValidator.validTraceState(traceState),
        TraceHeaderValidator.validCorrelationId(correlationId));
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
}
