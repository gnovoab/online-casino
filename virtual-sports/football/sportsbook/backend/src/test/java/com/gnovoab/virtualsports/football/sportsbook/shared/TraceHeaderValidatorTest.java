package com.gnovoab.virtualsports.football.sportsbook.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class TraceHeaderValidatorTest {

  private static final String VALID_TRACE =
      "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

  @Test
  void traceparentRejectsMalformedFlagsZeroIdsAndWrongShapes() {
    assertThat(TraceHeaderValidator.validTraceParent(VALID_TRACE)).isEqualTo(VALID_TRACE);
    assertThat(TraceHeaderValidator.validTraceParent(null)).isNull();
    assertThat(TraceHeaderValidator.validTraceParent("not-a-traceparent")).isNull();
    assertThat(
            TraceHeaderValidator.validTraceParent(
                "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"))
        .isNull();
    assertThat(
            TraceHeaderValidator.validTraceParent(
                "00-00000000000000000000000000000000-00f067aa0ba902b7-01"))
        .isNull();
    assertThat(
            TraceHeaderValidator.validTraceParent(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01"))
        .isNull();
    assertThat(
            TraceHeaderValidator.validTraceParent(
                "00-4BF92F3577B34DA6A3CE929D0E0E4736-00f067aa0ba902b7-01"))
        .isNull();
  }

  @Test
  void tracestateEnforcesMemberGrammarAndBounds() {
    assertThat(TraceHeaderValidator.validTraceState("gnovoab=engine,vendor=1"))
        .isEqualTo("gnovoab=engine,vendor=1");
    assertThat(TraceHeaderValidator.validTraceState("a=1, b=2")).isEqualTo("a=1, b=2");
    assertThat(TraceHeaderValidator.validTraceState("a=1 , b=2")).isEqualTo("a=1 , b=2");
    assertThat(TraceHeaderValidator.validTraceState("tenant@vendor=value"))
        .isEqualTo("tenant@vendor=value");
    assertThat(TraceHeaderValidator.validTraceState("a=value with space"))
        .isEqualTo("a=value with space");
    assertThat(TraceHeaderValidator.validTraceState(null)).isNull();
    assertThat(TraceHeaderValidator.validTraceState("  ")).isNull();
    assertThat(TraceHeaderValidator.validTraceState("x".repeat(513))).isNull();
    assertThat(TraceHeaderValidator.validTraceState("Bad=x")).isNull();
    assertThat(TraceHeaderValidator.validTraceState("a=")).isNull();
    assertThat(TraceHeaderValidator.validTraceState("=v")).isNull();
    assertThat(TraceHeaderValidator.validTraceState("a=1,,b=2")).isNull();
    assertThat(TraceHeaderValidator.validTraceState("a=1,a=2")).isNull();
    assertThat(TraceHeaderValidator.validTraceState("a=1;b=2")).isNull();
    for (String invalid :
        new String[] {
          "a = b",
          "a =b",
          "a= b",
          " a=1",
          "a=1 ",
          "a=1, b=2, ",
          "a=1\r\n",
          "a=1\n,b=2",
          "a=\t1",
          "a=1\tb=2",
          "a=\u0001b",
          "\u0000a=1",
          "a=1,\u0001b=2",
          "a=1, b=2\r",
          "a=\u007fb"
        }) {
      assertThat(TraceHeaderValidator.validTraceState(invalid)).as("invalid %s", invalid).isNull();
    }
    String thirtyThree =
        IntStream.range(0, 33).mapToObj(i -> "k" + i + "=v").collect(Collectors.joining(","));
    assertThat(TraceHeaderValidator.validTraceState(thirtyThree)).isNull();
  }

  @Test
  void correlationIdEnforcesBoundedSafeCharset() {
    assertThat(TraceHeaderValidator.validCorrelationId("corr-123.abc")).isEqualTo("corr-123.abc");
    assertThat(TraceHeaderValidator.validCorrelationId(null)).isNull();
    assertThat(TraceHeaderValidator.validCorrelationId("bad value!")).isNull();
    assertThat(TraceHeaderValidator.validCorrelationId("a".repeat(128))).isEqualTo("a".repeat(128));
    assertThat(TraceHeaderValidator.validCorrelationId("a".repeat(129))).isNull();
  }
}
