package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("CorrelationIdFilter Unit Tests (WI-OC-04)")
class CorrelationIdFilterTest {

  private final CorrelationIdFilter filter = new CorrelationIdFilter();

  @AfterEach
  void tearDown() {
    MDC.remove(CorrelationIdFilter.MDC_KEY);
  }

  @Test
  @DisplayName("Echoes a valid incoming correlation ID to MDC, response header, and chain")
  void validIncomingHeaderPropagatesAndCleansUp() throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/v1/lobby/games");
    req.addHeader(CorrelationIdFilter.HEADER_NAME, "corr-test-123");
    MockHttpServletResponse res = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(req, res, chain);

    assertThat(res.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo("corr-test-123");
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    verify(chain).doFilter(req, res);
  }

  @Test
  @DisplayName(
      "TM-L3: Missing, oversized, whitespace, CRLF, and control-character correlation IDs are"
          + " replaced with a fresh UUID and never reflected")
  void invalidOrMissingCorrelationIdIsReplacedWithUuid() throws Exception {
    String[] invalidValues = {
      "", " ", "has space", "crlf\r\ninjected", "tab\tvalue", "x".repeat(129), "bad;char"
    };
    for (String invalid : invalidValues) {
      MockHttpServletRequest req = new MockHttpServletRequest("GET", "/v1/lobby/games");
      if (!invalid.isEmpty()) {
        req.addHeader(CorrelationIdFilter.HEADER_NAME, invalid);
      }
      MockHttpServletResponse res = new MockHttpServletResponse();
      FilterChain chain = mock(FilterChain.class);

      filter.doFilter(req, res, chain);

      String resolved = res.getHeader(CorrelationIdFilter.HEADER_NAME);
      assertThat(resolved).isNotNull().isNotEqualTo(invalid);
      assertThat(UUID.fromString(resolved)).isNotNull();
      verify(chain).doFilter(req, res);
    }
  }

  @Test
  @DisplayName(
      "WI-OC-04: Throwing header access is contained as RFC 7807 503 without invoking the filter"
          + " chain and without leaking MDC state")
  void throwingHeaderAccessReturns503WithoutChain() throws Exception {
    jakarta.servlet.http.HttpServletRequest req =
        mock(jakarta.servlet.http.HttpServletRequest.class);
    when(req.getHeader(CorrelationIdFilter.HEADER_NAME))
        .thenThrow(new IllegalStateException("header-store secret-detail"));
    MockHttpServletResponse res = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(res.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(res.getHeader(org.springframework.http.HttpHeaders.CACHE_CONTROL))
        .isEqualTo("no-store");
    assertThat(res.getContentAsString())
        .contains("\"status\":503")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail")
        .doesNotContain("IllegalStateException");
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    verify(chain, never()).doFilter(any(), any());
  }
}
