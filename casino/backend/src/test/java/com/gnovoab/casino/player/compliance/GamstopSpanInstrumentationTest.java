package com.gnovoab.casino.player.compliance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.handler.DefaultTracingObservationHandler;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("[P1-NFR-OBS] GAMSTOP operation-level OpenTelemetry spans")
class GamstopSpanInstrumentationTest {

  private static final String EMAIL = "pii.person@example.com";

  private final List<SpanData> ended = new CopyOnWriteArrayList<>();
  private SdkTracerProvider tracerProvider;
  private SimulatedGamstopAdapter adapter;

  @BeforeEach
  void setUp() {
    tracerProvider =
        SdkTracerProvider.builder()
            .addSpanProcessor(
                new SpanProcessor() {
                  @Override
                  public void onStart(Context parentContext, ReadWriteSpan span) {}

                  @Override
                  public boolean isStartRequired() {
                    return false;
                  }

                  @Override
                  public void onEnd(ReadableSpan span) {
                    ended.add(span.toSpanData());
                  }

                  @Override
                  public boolean isEndRequired() {
                    return true;
                  }
                })
            .build();
    OtelTracer tracer =
        new OtelTracer(tracerProvider.get("test"), new OtelCurrentTraceContext(), event -> {});
    ObservationRegistry registry = ObservationRegistry.create();
    registry.observationConfig().observationHandler(new DefaultTracingObservationHandler(tracer));
    adapter = new SimulatedGamstopAdapter(registry);
  }

  @AfterEach
  void tearDown() {
    tracerProvider.close();
  }

  @Test
  @DisplayName("Successful check ends one span carrying only the non-PII outcome attribute")
  void successfulCheckEmitsSpanWithOutcomeOnly() {
    GamstopOutcome outcome = adapter.check(request(EMAIL));

    assertThat(outcome).isEqualTo(GamstopOutcome.NOT_EXCLUDED);
    assertThat(ended).hasSize(1);
    SpanData span = ended.get(0);
    assertThat(span.getName()).isEqualTo("casino.gamstop.check");
    assertThat(span.getStatus().getStatusCode()).isNotEqualTo(StatusCode.ERROR);
    assertThat(span.getAttributes().get(AttributeKey.stringKey("gamstop.outcome")))
        .isEqualTo("NOT_EXCLUDED");
    assertNoPii(span);
  }

  @Test
  @DisplayName("Exclusion outcomes are tagged on the span without leaking the email")
  void excludedOutcomeIsTagged() {
    adapter.check(request("gamstop-excluded@example.com"));

    SpanData span = ended.get(0);
    assertThat(span.getAttributes().get(AttributeKey.stringKey("gamstop.outcome")))
        .isEqualTo("EXCLUDED");
    assertThat(span.toString()).doesNotContain("gamstop-excluded@example.com");
  }

  @Test
  @DisplayName("A failing check records the exception on the span, sets ERROR, and rethrows")
  void failureRecordsExceptionOnSpan() {
    GamstopCheckRequest broken = mock(GamstopCheckRequest.class);
    when(broken.email()).thenThrow(new IllegalStateException("simulated upstream failure"));

    assertThatThrownBy(() -> adapter.check(broken)).isInstanceOf(IllegalStateException.class);

    assertThat(ended).hasSize(1);
    SpanData span = ended.get(0);
    assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    assertThat(span.getEvents()).extracting(EventData::getName).contains("exception");
    assertNoPii(span);
  }

  private static void assertNoPii(SpanData span) {
    String dump = span.toString();
    assertThat(dump).doesNotContain(EMAIL).doesNotContain("Jane").doesNotContain("SW1A");
    assertThat(span.getName()).doesNotContain("@");
  }

  private static GamstopCheckRequest request(String email) {
    return new GamstopCheckRequest("Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", email);
  }
}
