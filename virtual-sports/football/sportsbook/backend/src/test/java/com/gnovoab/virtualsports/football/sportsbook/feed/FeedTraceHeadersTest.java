package com.gnovoab.virtualsports.football.sportsbook.feed;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class FeedTraceHeadersTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void validatesHeadersAndRoundTripsJson() {
    FeedTraceHeaders headers =
        FeedTraceHeaders.fromHeaders(
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "gnovoab=x", "corr-1");
    assertThat(headers.traceParent()).isNotNull();
    assertThat(headers.correlationId()).isEqualTo("corr-1");
    assertThat(FeedTraceHeaders.fromJson(headers.toJson(JSON), JSON)).isEqualTo(headers);

    FeedTraceHeaders invalid = FeedTraceHeaders.fromHeaders("bad", "x".repeat(600), "bad corr!");
    assertThat(invalid.traceParent()).isNull();
    assertThat(invalid.traceState()).isNull();
    assertThat(invalid.correlationId()).isNull();

    assertThat(FeedTraceHeaders.fromHeaders(null, null, null).toJson(JSON)).isEqualTo("{}");
    assertThat(FeedTraceHeaders.fromJson("", JSON).traceParent()).isNull();
    assertThat(FeedTraceHeaders.fromJson("not-json", JSON).traceParent()).isNull();
    assertThat(FeedTraceHeaders.fromJson("[]", JSON).traceParent()).isNull();
    assertThat(FeedTraceHeaders.fromJson("{\"traceparent\":1}", JSON).traceParent()).isNull();
  }

  @Test
  void rejectsZeroTraceIdsInvalidTracestateGrammarAndDuplicateOrExcessMembers() {
    assertThat(
            FeedTraceHeaders.fromHeaders(
                    "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", null, null)
                .traceParent())
        .isNull();
    assertThat(
            FeedTraceHeaders.fromHeaders(
                    "00-00000000000000000000000000000000-00f067aa0ba902b7-01", null, null)
                .traceParent())
        .isNull();
    assertThat(
            FeedTraceHeaders.fromHeaders(
                    "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01", null, null)
                .traceParent())
        .isNull();
    assertThat(FeedTraceHeaders.fromHeaders(null, "UPPER=x", null).traceState()).isNull();
    assertThat(FeedTraceHeaders.fromHeaders(null, "a=1,,b=2", null).traceState()).isNull();
    assertThat(FeedTraceHeaders.fromHeaders(null, "a=1,a=2", null).traceState()).isNull();
    assertThat(FeedTraceHeaders.fromHeaders(null, "gnovoab=engine,vendor=1", null).traceState())
        .isEqualTo("gnovoab=engine,vendor=1");
    String thirtyThree =
        java.util.stream.IntStream.range(0, 33)
            .mapToObj(i -> "k" + i + "=v")
            .collect(java.util.stream.Collectors.joining(","));
    assertThat(FeedTraceHeaders.fromHeaders(null, thirtyThree, null).traceState()).isNull();
  }
}
