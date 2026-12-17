package com.gnovoab.virtualsports.football.engine.outbox;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelTraceContext;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceState;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/**
 * Captures the current W3C trace context and validated correlation id into outbox headers. Falls
 * back to a fresh valid W3C trace when no active span exists; never carries PII or credentials.
 */
public final class TraceHeadersFactory {

  private static final String MDC_CORRELATION_KEY = "correlationId";
  private static final Pattern CORRELATION_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Pattern HEX_32 = Pattern.compile("^[0-9a-f]{32}$");
  private static final Pattern HEX_16 = Pattern.compile("^[0-9a-f]{16}$");
  private static final String ZERO_TRACE = "0".repeat(32);
  private static final String ZERO_SPAN = "0".repeat(16);

  private final @Nullable Tracer tracer;

  public TraceHeadersFactory(@Nullable Tracer tracer) {
    this.tracer = tracer;
  }

  public OutboxHeaders currentHeaders() {
    String traceparent = null;
    String tracestate = null;
    if (tracer != null) {
      Span span = tracer.currentSpan();
      if (span != null) {
        TraceContext context = span.context();
        String traceId = normalizeHex(context.traceId(), 32, ZERO_TRACE);
        String spanId = normalizeHex(context.spanId(), 16, ZERO_SPAN);
        if (traceId != null && spanId != null) {
          String flags = Boolean.TRUE.equals(context.sampled()) ? "01" : "00";
          traceparent = "00-" + traceId + "-" + spanId + "-" + flags;
          tracestate = currentTracestate(context);
        }
      }
    }
    if (traceparent == null) {
      traceparent = "00-" + randomHex(32) + "-" + randomHex(16) + "-01";
    }
    return new OutboxHeaders(traceparent, tracestate, currentCorrelationId());
  }

  private static @Nullable String currentTracestate(TraceContext context) {
    SpanContext otelContext = OtelTraceContext.toOtelSpanContext(context);
    if (otelContext == null) {
      return null;
    }
    TraceState traceState = otelContext.getTraceState();
    if (traceState.isEmpty()) {
      return null;
    }
    StringBuilder serialized = new StringBuilder();
    traceState.forEach((key, value) -> {
      if (serialized.length() > 0) {
        serialized.append(',');
      }
      serialized.append(key).append('=').append(value);
    });
    String value = serialized.toString();
    return value.isBlank() || value.length() > 512 ? null : value;
  }

  private String currentCorrelationId() {
    String mdc = MDC.get(MDC_CORRELATION_KEY);
    if (mdc != null && CORRELATION_PATTERN.matcher(mdc).matches()) {
      return mdc;
    }
    return UUID.randomUUID().toString();
  }

  private static @Nullable String normalizeHex(
      @Nullable String candidate, int targetLength, String zeroValue) {
    if (candidate == null) {
      return null;
    }
    String lower = candidate.toLowerCase(java.util.Locale.ROOT);
    if (lower.length() > targetLength) {
      return null;
    }
    String padded = "0".repeat(targetLength - lower.length()) + lower;
    if (padded.equals(zeroValue)) {
      return null;
    }
    Pattern pattern = targetLength == 32 ? HEX_32 : HEX_16;
    return pattern.matcher(padded).matches() ? padded : null;
  }

  private static String randomHex(int length) {
    return UUID.randomUUID().toString().replace("-", "").substring(0, length);
  }
}
