package com.gnovoab.casino.slot.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("CorrelationIdFilter Unit Tests")
class CorrelationIdFilterTest {

  private static final String UUID_PATTERN =
      "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

  private final CorrelationIdFilter filter = new CorrelationIdFilter();

  @AfterEach
  void tearDown() {
    MDC.remove(CorrelationIdFilter.MDC_KEY);
  }

  @Test
  @DisplayName("Echoes a valid incoming correlation ID, exposes it to the chain, and cleans MDC")
  void validIncomingHeaderPropagatesAndCleansUp() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/slots/info");
    request.addHeader(CorrelationIdFilter.HEADER_NAME, "corr-test_123.AZ");
    MockHttpServletResponse response = new MockHttpServletResponse();
    String[] mdcInsideChain = new String[1];
    FilterChain chain = (req, res) -> mdcInsideChain[0] = MDC.get(CorrelationIdFilter.MDC_KEY);

    filter.doFilter(request, response, chain);

    assertThat(response.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo("corr-test_123.AZ");
    assertThat(mdcInsideChain[0]).isEqualTo("corr-test_123.AZ");
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }

  @Test
  @DisplayName("Accepts the maximum 128-character and single-character correlation IDs")
  void acceptsBoundaryLengths() throws Exception {
    String maxLength = "a".repeat(128);
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/slots/info");
    request.addHeader(CorrelationIdFilter.HEADER_NAME, maxLength);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, (req, res) -> {});

    assertThat(response.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo(maxLength);

    MockHttpServletRequest shortRequest = new MockHttpServletRequest("GET", "/v1/slots/info");
    shortRequest.addHeader(CorrelationIdFilter.HEADER_NAME, "a");
    MockHttpServletResponse shortResponse = new MockHttpServletResponse();

    filter.doFilter(shortRequest, shortResponse, (req, res) -> {});

    assertThat(shortResponse.getHeader(CorrelationIdFilter.HEADER_NAME)).isEqualTo("a");
  }

  @Test
  @DisplayName("Falls back to a UUID when the header is absent")
  void missingHeaderFallsBackToUuid() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/slots/info");
    MockHttpServletResponse response = new MockHttpServletResponse();
    String[] mdcInsideChain = new String[1];
    FilterChain chain = (req, res) -> mdcInsideChain[0] = MDC.get(CorrelationIdFilter.MDC_KEY);

    filter.doFilter(request, response, chain);

    String fallback = response.getHeader(CorrelationIdFilter.HEADER_NAME);
    assertThat(fallback).matches(UUID_PATTERN);
    assertThat(mdcInsideChain[0]).isEqualTo(fallback);
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        " ",
        "bad value",
        " leading-or-trailing ",
        "bad/id",
        "bad:colon",
        "bad\nline",
        "bad\u00e9",
        "123456789012345678901234567890123456789012345678901234567890123456789012345678901234567890123456789012345678901234567890123456789"
      })
  @DisplayName("Silently falls back to a UUID for invalid correlation IDs (strict, no trim)")
  void invalidHeaderFallsBackToUuid(String invalid) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/slots/info");
    request.addHeader(CorrelationIdFilter.HEADER_NAME, invalid);
    MockHttpServletResponse response = new MockHttpServletResponse();

    filter.doFilter(request, response, (req, res) -> {});

    String fallback = response.getHeader(CorrelationIdFilter.HEADER_NAME);
    assertThat(fallback).isNotEqualTo(invalid).matches(UUID_PATTERN);
  }

  @Test
  @DisplayName("Cleans MDC even when the downstream chain throws")
  void cleansMdcWhenChainThrows() {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/slots/info");
    request.addHeader(CorrelationIdFilter.HEADER_NAME, "corr-1");
    MockHttpServletResponse response = new MockHttpServletResponse();

    Throwable thrown =
        catchThrowable(() ->
            filter.doFilter(
                request,
                response,
                (req, res) -> {
                  throw new ServletException("downstream failure");
                }));

    assertThat(thrown).isInstanceOf(ServletException.class);
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }

  @Test
  @DisplayName("Contains header-access failures as RFC 7807 503 without leaking details")
  void throwingHeaderAccessReturns503WithoutChain() throws Exception {
    HttpServletRequest request = mock(HttpServletRequest.class);
    when(request.getHeader(CorrelationIdFilter.HEADER_NAME))
        .thenThrow(new IllegalStateException("header-store secret-detail"));
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(response.getContentAsString())
        .contains("\"status\":503")
        .contains("\"type\":\"https://casino.gnovoab.com/errors/service-unavailable\"")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail")
        .doesNotContain("IllegalStateException");
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("Propagates downstream IOExceptions after cleaning MDC")
  void propagatesChainIoException() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/v1/slots/info");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);
    doThrow(new IOException("io failure")).when(chain).doFilter(request, response);

    Throwable thrown = catchThrowable(() -> filter.doFilter(request, response, chain));

    assertThat(thrown).isInstanceOf(IOException.class);
    assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
  }
}
