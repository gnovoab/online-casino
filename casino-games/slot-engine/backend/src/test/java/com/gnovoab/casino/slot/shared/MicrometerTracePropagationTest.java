package com.gnovoab.casino.slot.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

@DisplayName("MicrometerTracePropagation — outbound correlation and W3C traceparent headers")
class MicrometerTracePropagationTest {

  private final Tracer tracer = mock(Tracer.class);
  private final MicrometerTracePropagation propagation = new MicrometerTracePropagation(tracer);

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @Test
  @DisplayName("Empty when no MDC correlation and no active span")
  void emptyHeaders() {
    when(tracer.currentSpan()).thenReturn(null);
    assertThat(propagation.currentHeaders()).isEmpty();
  }

  @Test
  @DisplayName("Includes correlation id from MDC and skips blank values")
  void correlationFromMdc() {
    MDC.put(CorrelationIdFilter.MDC_KEY, "corr-123");
    when(tracer.currentSpan()).thenReturn(null);
    assertThat(propagation.currentHeaders())
        .containsExactly(Map.entry("X-Correlation-Id", "corr-123"));

    MDC.put(CorrelationIdFilter.MDC_KEY, "  ");
    assertThat(propagation.currentHeaders()).isEmpty();
  }

  @Test
  @DisplayName("Propagates sampled, unsampled, and unspecified traceparent flags")
  void traceparentFlags() {
    MDC.put(CorrelationIdFilter.MDC_KEY, "corr-1");

    Span sampledSpan = mock(Span.class);
    TraceContext sampledContext = mock(TraceContext.class);
    when(tracer.currentSpan()).thenReturn(sampledSpan);
    when(sampledSpan.isNoop()).thenReturn(false);
    when(sampledSpan.context()).thenReturn(sampledContext);
    when(sampledContext.traceId()).thenReturn("0123456789abcdef0123456789abcdef");
    when(sampledContext.spanId()).thenReturn("0123456789abcdef");
    when(sampledContext.sampled()).thenReturn(Boolean.TRUE);
    assertThat(propagation.currentHeaders())
        .containsEntry("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");

    when(sampledContext.sampled()).thenReturn(Boolean.FALSE);
    assertThat(propagation.currentHeaders())
        .containsEntry("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-00");

    when(sampledContext.sampled()).thenReturn(null);
    assertThat(propagation.currentHeaders())
        .containsEntry("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
  }

  @Test
  @DisplayName("Noop spans do not contribute traceparent")
  void noopSpanSkipped() {
    Span noop = mock(Span.class);
    when(tracer.currentSpan()).thenReturn(noop);
    when(noop.isNoop()).thenReturn(true);
    assertThat(propagation.currentHeaders()).isEmpty();
  }
}
