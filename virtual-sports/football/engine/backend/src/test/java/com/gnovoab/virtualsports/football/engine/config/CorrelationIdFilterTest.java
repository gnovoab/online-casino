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
}
