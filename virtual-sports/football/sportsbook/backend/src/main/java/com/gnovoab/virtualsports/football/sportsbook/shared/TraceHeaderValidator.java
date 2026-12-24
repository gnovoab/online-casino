package com.gnovoab.virtualsports.football.sportsbook.shared;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Strict W3C traceparent/tracestate and correlation-id validation (drops invalid values). */
public final class TraceHeaderValidator {

  private static final Pattern TRACEPARENT_PATTERN =
      Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final String KEY =
      "(?:[a-z][a-z0-9_\\-*/]{0,255}|[a-z0-9_\\-*/]+@[a-z][a-z0-9_\\-*/]{0,255})";
  private static final String VALUE =
      "[\\x21-\\x2b\\x2d-\\x3c\\x3e-\\x7e](?:[\\x20-\\x2b\\x2d-\\x3c\\x3e-\\x7e]{0,254}[\\x21-\\x2b\\x2d-\\x3c\\x3e-\\x7e])?";
  private static final Pattern TRACESTATE =
      Pattern.compile("^" + KEY + "=" + VALUE + "(?: *, *" + KEY + "=" + VALUE + "){0,31}$");
  private static final Pattern TRACESTATE_OWS = Pattern.compile(" *, *");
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
    if (value == null || value.length() > 512 || !TRACESTATE.matcher(value).matches()) {
      return null;
    }
    Set<String> keys = new HashSet<>();
    for (String member : TRACESTATE_OWS.split(value, -1)) {
      if (!keys.add(member.substring(0, member.indexOf('=')))) {
        return null;
      }
    }
    return value;
  }

  public static @Nullable String validCorrelationId(@Nullable String value) {
    return value != null && CORRELATION_PATTERN.matcher(value).matches() ? value : null;
  }
}
