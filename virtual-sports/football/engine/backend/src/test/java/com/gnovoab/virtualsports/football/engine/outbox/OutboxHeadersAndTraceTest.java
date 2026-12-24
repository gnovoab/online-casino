package com.gnovoab.virtualsports.football.engine.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelTraceContext;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

@DisplayName("Engine outbox headers, trace context, and deterministic message ids")
class OutboxHeadersAndTraceTest {

  private static final String TRACEPARENT =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  @Test
  @DisplayName("OutboxHeaders validates traceparent, tracestate, and x-correlation-id")
  void headersValidateAndRoundTrip() {
    OutboxHeaders headers = new OutboxHeaders(TRACEPARENT, "gnovoab=engine", "corr-1");
    org.assertj.core.api.Assertions.assertThatCode(
            () -> assertThat(OutboxHeaders.fromMap(headers.toMap())).isEqualTo(headers))
        .doesNotThrowAnyException();
    assertThat(headers.toMap())
        .containsEntry("traceparent", TRACEPARENT)
        .containsEntry("tracestate", "gnovoab=engine")
        .containsEntry("x-correlation-id", "corr-1");

    OutboxHeaders minimal = new OutboxHeaders(TRACEPARENT, null, null);
    assertThat(minimal.toMap()).containsOnlyKeys("traceparent");
    assertThatThrownBy(() -> new OutboxHeaders("not-a-traceparent", null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxHeaders(TRACEPARENT, " ", null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxHeaders(TRACEPARENT, "x".repeat(513), null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OutboxHeaders(TRACEPARENT, null, "bad id"))
        .isInstanceOf(IllegalArgumentException.class);

    Map<String, String> unknownHeader = new LinkedHashMap<>();
    unknownHeader.put("traceparent", TRACEPARENT);
    unknownHeader.put("baggage", "secret=1");
    assertThatThrownBy(() -> OutboxHeaders.fromMap(unknownHeader))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> OutboxHeaders.fromMap(Map.of("tracestate", "x")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("OutboxHeaders applies the shared W3C traceparent and tracestate rules")
  void headersApplySharedW3cRules() {
    String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
    String spanId = "00f067aa0ba902b7";
    for (String traceparent :
        new String[] {
          "00-" + "0".repeat(32) + "-" + spanId + "-01",
          "00-" + traceId + "-" + "0".repeat(16) + "-01",
          "ff-" + traceId + "-" + spanId + "-01",
          "00-" + traceId + "-" + spanId + "-0g",
          "00-" + traceId + "-" + spanId + "-1"
        }) {
      assertThatThrownBy(() -> new OutboxHeaders(traceparent, null, null))
          .as(traceparent)
          .isInstanceOf(IllegalArgumentException.class);
    }
    for (String tracestate : new String[] {"x", "Bad=x", "a=1,a=2", "a=1;b=2"}) {
      assertThatThrownBy(() -> new OutboxHeaders(TRACEPARENT, tracestate, null))
          .as(tracestate)
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  @DisplayName("OutboxHeaders.fromMap drops an invalid persisted tracestate")
  void fromMapDropsInvalidTracestate() {
    OutboxHeaders headers =
        OutboxHeaders.fromMap(Map.of("traceparent", TRACEPARENT, "tracestate", "Bad=x"));

    assertThat(headers).isEqualTo(new OutboxHeaders(TRACEPARENT, null, null));
  }

  @Test
  @DisplayName("MessageIds are deterministic, unique per series/sequence/type, and validate inputs")
  void messageIdsAreDeterministic() {
    UUID first = MessageIds.forEvent("vf-20261217-001", 1, OutboxEventType.FIXTURE);
    UUID again = MessageIds.forEvent("vf-20261217-001", 1, OutboxEventType.FIXTURE);

    assertThat(first).isEqualTo(again);
    assertThat(MessageIds.forEvent("vf-20261217-001", 2, OutboxEventType.ODDS)).isNotEqualTo(first);
    assertThat(MessageIds.forEvent("vf-20261217-001", 1, OutboxEventType.RESULT))
        .isNotEqualTo(first);
    assertThat(MessageIds.forEvent("vf-20261217-002", 1, OutboxEventType.FIXTURE))
        .isNotEqualTo(first);
    assertThatThrownBy(() -> MessageIds.forEvent("", 1, OutboxEventType.FIXTURE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> MessageIds.forEvent("x", 0, OutboxEventType.FIXTURE))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            MessageIds.forEvent(
                "x",
                1,
                com.gnovoab.virtualsports.football.engine.testsupport.NullValues
                    .nullOutboxEventType()))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("TraceHeadersFactory generates valid W3C traceparent and correlation fallback")
  void traceHeadersFactoryFallback() {
    TraceHeadersFactory factory = new TraceHeadersFactory(null);
    OutboxHeaders first = factory.currentHeaders();

    assertThat(first.traceparent()).matches("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");
    assertThat(first.correlationId()).isNotBlank();
    assertThat(factory.currentHeaders().traceparent()).isNotEqualTo(first.traceparent());
  }

  @Test
  @DisplayName("TraceHeadersFactory reuses valid MDC correlation id and ignores invalid values")
  void traceHeadersFactoryCorrelationFromMdc() {
    TraceHeadersFactory factory = new TraceHeadersFactory(null);
    MDC.put("correlationId", "corr-123");
    try {
      assertThat(factory.currentHeaders().correlationId()).isEqualTo("corr-123");
      MDC.put("correlationId", "bad id");
      assertThat(factory.currentHeaders().correlationId()).isNotEqualTo("bad id");
    } finally {
      MDC.remove("correlationId");
    }
  }

  @Test
  @DisplayName("TraceHeadersFactory uses active tracer span ids when available")
  void traceHeadersFactoryUsesActiveSpan() {
    Tracer tracer = mock(Tracer.class);
    Span span = mock(Span.class);
    TraceContext context = mock(TraceContext.class);
    when(tracer.currentSpan()).thenReturn(span);
    when(span.context()).thenReturn(context);
    when(context.traceId()).thenReturn("4BF92F3577B34DA6A3CE929D0E0E4736");
    when(context.spanId()).thenReturn("00F067AA0BA902B7");
    when(context.sampled()).thenReturn(Boolean.TRUE);

    OutboxHeaders headers = new TraceHeadersFactory(tracer).currentHeaders();

    assertThat(headers.traceparent())
        .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    assertThat(headers.tracestate()).isNull();
  }

  @Test
  @DisplayName(
      "TraceHeadersFactory propagates tracestate and derives traceparent flags from sampling")
  void traceHeadersFactoryPropagatesTracestateAndSamplingFlags() {
    SpanContext sampled =
        SpanContext.create(
            "4bf92f3577b34da6a3ce929d0e0e4736",
            "00f067aa0ba902b7",
            TraceFlags.getSampled(),
            TraceState.builder().put("gnovoab", "engine").build());
    OutboxHeaders withState = headersFor(OtelTraceContext.fromOtel(sampled));

    assertThat(withState.traceparent())
        .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    assertThat(withState.tracestate()).isEqualTo("gnovoab=engine");

    SpanContext unsampled =
        SpanContext.create(
            "4bf92f3577b34da6a3ce929d0e0e4736",
            "00f067aa0ba902b7",
            TraceFlags.getDefault(),
            TraceState.getDefault());
    OutboxHeaders unsampledHeaders = headersFor(OtelTraceContext.fromOtel(unsampled));

    assertThat(unsampledHeaders.traceparent())
        .isEqualTo("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00");
    assertThat(unsampledHeaders.tracestate()).isNull();
  }

  @Test
  @DisplayName("TraceHeadersFactory drops a tracestate the shared rules reject")
  void traceHeadersFactoryDropsInvalidTracestate() {
    // OpenTelemetry accepts a digit-first simple key; the shared W3C Level 1 grammar does not.
    SpanContext context =
        SpanContext.create(
            "4bf92f3577b34da6a3ce929d0e0e4736",
            "00f067aa0ba902b7",
            TraceFlags.getSampled(),
            TraceState.builder().put("1vendor", "engine").build());

    assertThat(headersFor(OtelTraceContext.fromOtel(context)).tracestate()).isNull();
  }

  private static OutboxHeaders headersFor(TraceContext context) {
    Tracer tracer = mock(Tracer.class);
    Span span = mock(Span.class);
    when(tracer.currentSpan()).thenReturn(span);
    when(span.context()).thenReturn(context);
    return new TraceHeadersFactory(tracer).currentHeaders();
  }

  @Test
  @DisplayName("TraceHeadersFactory falls back when traceId is null, invalid, zero, or too long")
  void traceHeadersFactoryFallsBackForInvalidTraceIds() {
    for (String traceId :
        new String[] {null, "zz", "0".repeat(32), "4bf92f3577b34da6a3ce929d0e0e4736ff"}) {
      Tracer tracer = mock(Tracer.class);
      Span span = mock(Span.class);
      TraceContext context = mock(TraceContext.class);
      when(tracer.currentSpan()).thenReturn(span);
      when(span.context()).thenReturn(context);
      when(context.traceId())
          .thenReturn(
              traceId == null
                  ? com.gnovoab.virtualsports.football.engine.testsupport.NullValues.nullString()
                  : traceId);
      when(context.spanId()).thenReturn("00f067aa0ba902b7");

      OutboxHeaders headers = new TraceHeadersFactory(tracer).currentHeaders();

      assertThat(headers.traceparent()).matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-01$");
    }
  }

  @Test
  @DisplayName("TraceHeadersFactory falls back when spanId is null, invalid, or zero")
  void traceHeadersFactoryFallsBackForInvalidSpanIds2() {
    for (String spanId : new String[] {null, "zz", "0".repeat(16), "00f067aa0ba902b7ff"}) {
      Tracer tracer = mock(Tracer.class);
      Span span = mock(Span.class);
      TraceContext context = mock(TraceContext.class);
      when(tracer.currentSpan()).thenReturn(span);
      when(span.context()).thenReturn(context);
      when(context.traceId()).thenReturn("4bf92f3577b34da6a3ce929d0e0e4736");
      when(context.spanId())
          .thenReturn(
              spanId == null
                  ? com.gnovoab.virtualsports.football.engine.testsupport.NullValues.nullString()
                  : spanId);

      OutboxHeaders headers = new TraceHeadersFactory(tracer).currentHeaders();

      assertThat(headers.traceparent()).matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-01$");
    }
  }

  @Test
  @DisplayName("TraceHeadersFactory falls back when span ids are invalid or all zero")
  void traceHeadersFactoryFallsBackForInvalidSpanIds() {
    Tracer tracer = mock(Tracer.class);
    Span span = mock(Span.class);
    TraceContext context = mock(TraceContext.class);
    when(tracer.currentSpan()).thenReturn(span);
    when(span.context()).thenReturn(context);
    when(context.traceId()).thenReturn("0".repeat(32));
    when(context.spanId()).thenReturn("not-hex");

    OutboxHeaders headers = new TraceHeadersFactory(tracer).currentHeaders();

    assertThat(headers.traceparent()).matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-01$");
  }
}
