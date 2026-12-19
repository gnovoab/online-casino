package com.gnovoab.virtualsports.football.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.engine.testsupport.NullValues;
import jakarta.servlet.FilterChain;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("Engine CorrelationIdFilter")
class CorrelationIdFilterTest {

  @Test
  @DisplayName("echoes a valid X-Correlation-Id, sets MDC, and clears it after the chain")
  void echoesValidCorrelationIdAndClearsMdc() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches/active");
    request.addHeader("X-Correlation-Id", "corr-123.abc");
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicReference<String> mdcInChain = new AtomicReference<>();
    FilterChain chain =
        (req, res) -> {
          mdcInChain.set(MDC.get(CorrelationIdFilter.MDC_KEY));
        };

    new CorrelationIdFilter().doFilter(request, response, chain);

    assertThat(response.getHeader("X-Correlation-Id")).isEqualTo("corr-123.abc");
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(request.getAttribute(CorrelationIdFilter.REQUEST_ATTRIBUTE))
        .isEqualTo("corr-123.abc");
    assertThat(mdcInChain.get()).isEqualTo("corr-123.abc");
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }

  @Test
  @DisplayName("replaces invalid or missing correlation ids with a generated UUID")
  void replacesInvalidCorrelationId() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/health");
    request.addHeader("X-Correlation-Id", "bad value!");
    MockHttpServletResponse response = new MockHttpServletResponse();

    new CorrelationIdFilter().doFilter(request, response, (req, res) -> {});

    String generated = response.getHeader("X-Correlation-Id");
    assertThat(generated).isNotBlank().isNotEqualTo("bad value!");
    assertThat(response.getHeader("Cache-Control")).isNull();
  }

  @Test
  @DisplayName("resolve accepts boundary lengths and rejects 129 chars")
  void resolveValidatesLengthBoundaries() {
    String max = "a".repeat(128);
    assertThat(CorrelationIdFilter.resolve(max)).isEqualTo(max);
    assertThat(CorrelationIdFilter.resolve("a".repeat(129))).isNotEqualTo("a".repeat(129));
    assertThat(CorrelationIdFilter.resolve(NullValues.nullString())).isNotBlank();
  }

  @Test
  @DisplayName(
      "valid trace headers populate request attributes and MDC and are cleared after chain")
  void validTraceHeadersArePropagatedIntoMdc() throws Exception {
    String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches/active");
    request.addHeader("traceparent", traceparent);
    request.addHeader("tracestate", "gnovoab=engine");
    request.addHeader("X-Correlation-Id", "corr-1");
    AtomicReference<String> traceId = new AtomicReference<>();
    AtomicReference<String> spanId = new AtomicReference<>();
    FilterChain chain =
        (req, res) -> {
          traceId.set(MDC.get("traceId"));
          spanId.set(MDC.get("spanId"));
        };
    new CorrelationIdFilter().doFilter(request, new MockHttpServletResponse(), chain);
    assertThat(request.getAttribute(CorrelationIdFilter.TRACEPARENT_ATTRIBUTE))
        .isEqualTo(traceparent);
    assertThat(request.getAttribute(CorrelationIdFilter.TRACESTATE_ATTRIBUTE))
        .isEqualTo("gnovoab=engine");
    assertThat(traceId.get()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
    assertThat(spanId.get()).isEqualTo("00f067aa0ba902b7");
    assertThat(MDC.get("traceId")).isNull();
    assertThat(MDC.get("spanId")).isNull();
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }

  @Test
  @DisplayName(
      "malformed trace headers are dropped and malformed paths are contained without throwing")
  void malformedHeadersAndPathsAreDropped() throws Exception {
    for (String badTrace :
        new String[] {
          "not-a-traceparent",
          "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
          "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
          "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01"
        }) {
      MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/matches/active");
      request.addHeader("traceparent", badTrace);
      request.addHeader("tracestate", "Bad=x");
      AtomicReference<String> traceId = new AtomicReference<>("set");
      new CorrelationIdFilter()
          .doFilter(
              request,
              new MockHttpServletResponse(),
              (req, res) -> traceId.set(MDC.get("traceId")));
      assertThat(traceId.get()).isNull();
      assertThat(request.getAttribute(CorrelationIdFilter.TRACEPARENT_ATTRIBUTE)).isNull();
      assertThat(request.getAttribute(CorrelationIdFilter.TRACESTATE_ATTRIBUTE)).isNull();
    }
    MockHttpServletRequest malformed =
        new MockHttpServletRequest("GET", "/v1/matches/active") {
          @Override
          public String getRequestURI() {
            throw new IllegalArgumentException("malformed encoded path");
          }
        };
    MockHttpServletResponse response = new MockHttpServletResponse();
    new CorrelationIdFilter().doFilter(malformed, response, (req, res) -> {});
    assertThat(response.getHeader("X-Correlation-Id")).isNotBlank();
    assertThat(response.getHeader("Cache-Control")).isNull();
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }
}
