package com.gnovoab.virtualsports.football.engine.shared;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Shared strict W3C traceparent/tracestate and correlation-id validation for Engine filters and
 * outbox header consumers (drops invalid values rather than echoing or persisting them).
 */
public final class TraceHeaderValidator {

  private static final Pattern TRACEPARENT_PATTERN =
      Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern TRACESTATE_KEY = Pattern.compile("^[a-z0-9][a-z0-9_\\-*/]{0,255}$");
  private static final Pattern TRACESTATE_VALUE =
      Pattern.compile("^[\\x20-\\x2b\\x2d-\\x3c\\x3e-\\x7e]{1,256}$");
  private static final String ZERO_TRACE_ID = "00000000000000000000000000000000";
  private static final String ZERO_SPAN_ID = "0000000000000000";

  private TraceHeaderValidator() {}

  public static @Nullable String validTraceParent(@Nullable String value) {
    if (value == null || !TRACEPARENT_PATTERN.matcher(value).matches()) {
      return null;
    }
    if (value.startsWith("ff-")) {
      return null;
    }
    if (ZERO_TRACE_ID.equals(value.substring(3, 35))
        || ZERO_SPAN_ID.equals(value.substring(36, 52))) {
      return null;
    }
    return value;
  }

  public static @Nullable String validTraceState(@Nullable String value) {
    if (value == null || value.isBlank() || value.length() > 512) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    String[] members = trimmed.split(",", -1);
    if (members.length > 32) {
      return null;
    }
    Set<String> keys = new HashSet<>();
    for (String member : members) {
      int eq = member.indexOf('=');
      if (eq <= 0 || eq == member.length() - 1) {
        return null;
      }
      String key = member.substring(0, eq).trim();
      String memberValue = member.substring(eq + 1).trim();
      if (!TRACESTATE_KEY.matcher(key).matches()
          || !TRACESTATE_VALUE.matcher(memberValue).matches()
          || !keys.add(key)) {
        return null;
      }
    }
    return value;
  }

  public static @Nullable String validCorrelationId(@Nullable String value) {
    return value != null && CORRELATION_PATTERN.matcher(value).matches() ? value : null;
  }
}
