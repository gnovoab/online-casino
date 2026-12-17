package com.gnovoab.casino.slot.shared;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;

/** Reads the active Micrometer span + MDC correlation id into outbound propagation headers. */
public final class MicrometerTracePropagation implements TracePropagation {

  private final Tracer tracer;

  public MicrometerTracePropagation(Tracer tracer) {
    this.tracer = tracer;
  }

  @Override
  public Map<String, String> currentHeaders() {
    Map<String, String> headers = new LinkedHashMap<>();
    String correlationId = MDC.get(CorrelationIdFilter.MDC_KEY);
    if (correlationId != null && !correlationId.isBlank()) {
      headers.put(CorrelationIdFilter.HEADER_NAME, correlationId);
    }
    @Nullable Span span = tracer.currentSpan();
    if (span != null && !span.isNoop()) {
      TraceContext context = span.context();
      String traceparent =
          "00-"
              + context.traceId()
              + "-"
              + context.spanId()
              + "-"
              + (Boolean.FALSE.equals(context.sampled()) ? "00" : "01");
      headers.put("traceparent", traceparent);
    }
    return Map.copyOf(headers);
  }
}
