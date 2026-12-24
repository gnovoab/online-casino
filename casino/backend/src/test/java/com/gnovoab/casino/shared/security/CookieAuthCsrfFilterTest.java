package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("CookieAuthCsrfFilter Unit Tests (ADR-005, SEC-1, SEC-5)")
class CookieAuthCsrfFilterTest {

  private static final String ALLOWED_ORIGIN = "http://localhost:5173";

  private CookieAuthCsrfFilter filter;

  @BeforeEach
  void setUp() {
    filter = new CookieAuthCsrfFilter(new CorsProperties(List.of(ALLOWED_ORIGIN), true, false));
  }

  @ParameterizedTest
  @ValueSource(strings = {"/v1/auth/refresh", "/v1/auth/logout"})
  @DisplayName("ADR-005: Allows valid exact Origin and X-Casino-Client: web")
  void allowsValidOriginAndClientHeader(String path) throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
    req.addHeader(HttpHeaders.ORIGIN, ALLOWED_ORIGIN);
    req.addHeader(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web");
    MockHttpServletResponse res = new MockHttpServletResponse();
    AtomicBoolean passed = new AtomicBoolean(false);

    filter.doFilter(req, res, (r, s) -> passed.set(true));

    assertThat(passed).isTrue();
    assertThat(res.getStatus()).isEqualTo(HttpStatus.OK.value());
  }

  @ParameterizedTest
  @ValueSource(strings = {"/v1/auth/%72efresh", "/v1/auth/%6cogout"})
  @DisplayName("SEC-1 & PD-1: Enforces CSRF checks on percent-encoded refresh and logout paths")
  void enforcesCsrfOnPercentEncodedPaths(String encodedPath) throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", encodedPath);
    MockHttpServletResponse res = new MockHttpServletResponse();
    AtomicBoolean passed = new AtomicBoolean(false);

    filter.doFilter(req, res, (r, s) -> passed.set(true));

    assertThat(passed).isFalse();
    assertThat(res.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(res.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    assertThat(res.getContentAsString()).contains("CSRF_ORIGIN_REJECTED");
  }

  @Test
  @DisplayName("SEC-1 & PD-1: Fails closed with 400 Bad Request on malformed percent-encoding")
  void failsClosedOnMalformedPercentEncoding() throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/%ZZ");
    MockHttpServletResponse res = new MockHttpServletResponse();
    AtomicBoolean passed = new AtomicBoolean(false);

    filter.doFilter(req, res, (r, s) -> passed.set(true));

    assertThat(passed).isFalse();
    assertThat(res.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(res.getContentAsString()).contains("MALFORMED_REQUEST_PATH");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/v1/auth/refresh", "/v1/auth/logout"})
  @DisplayName(
      "ADR-005: Rejects missing Origin even when Referer matches (no Referer fallback) with 403"
          + " and no Set-Cookie")
  void rejectsMissingOriginWithoutRefererFallback(String path) throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
    req.addHeader(HttpHeaders.REFERER, ALLOWED_ORIGIN + "/login");
    req.addHeader(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web");
    MockHttpServletResponse res = new MockHttpServletResponse();
    AtomicBoolean passed = new AtomicBoolean(false);

    filter.doFilter(req, res, (r, s) -> passed.set(true));

    assertThat(passed).isFalse();
    assertThat(res.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(res.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    assertThat(res.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    assertThat(res.getContentAsString()).contains("CSRF_ORIGIN_REJECTED");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "   ", "null", "NULL", "*", "https://evil.example", "http://localhost:5173/"})
  @DisplayName(
      "ADR-005 & SEC-5: Rejects invalid Origin with 403, Vary: Origin, no CORS allow-origin, and no"
          + " Set-Cookie")
  void rejectsInvalidOriginValues(String invalidOrigin) throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/refresh");
    req.addHeader(HttpHeaders.ORIGIN, invalidOrigin);
    req.addHeader(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilter(req, res, (r, s) -> {});

    assertThat(res.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(res.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    assertThat(res.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isNull();
    assertThat(res.getContentAsString()).contains("CSRF_ORIGIN_REJECTED");
  }

  @Test
  @DisplayName(
      "ADR-005 & SEC-5: Rejects missing/invalid X-Casino-Client with 403, Vary: Origin, CORS"
          + " headers for allowed origin, and no Set-Cookie")
  void rejectsMissingOrInvalidClientHeaderWithCorsHeaders() throws Exception {
    MockHttpServletRequest missing = new MockHttpServletRequest("POST", "/v1/auth/logout");
    missing.addHeader(HttpHeaders.ORIGIN, ALLOWED_ORIGIN);
    MockHttpServletResponse resMissing = new MockHttpServletResponse();
    filter.doFilter(missing, resMissing, (r, s) -> {});
    assertThat(resMissing.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(resMissing.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    assertThat(resMissing.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
    assertThat(resMissing.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .isEqualTo(ALLOWED_ORIGIN);
    assertThat(resMissing.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
        .isEqualTo("true");
    assertThat(resMissing.getContentAsString()).contains("INVALID_CLIENT_HEADER");

    MockHttpServletRequest wrong = new MockHttpServletRequest("POST", "/v1/auth/refresh");
    wrong.addHeader(HttpHeaders.ORIGIN, ALLOWED_ORIGIN);
    wrong.addHeader(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "mobile");
    MockHttpServletResponse resWrong = new MockHttpServletResponse();
    filter.doFilter(wrong, resWrong, (r, s) -> {});
    assertThat(resWrong.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(resWrong.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    assertThat(resWrong.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .isEqualTo(ALLOWED_ORIGIN);
    assertThat(resWrong.getContentAsString()).contains("INVALID_CLIENT_HEADER");
  }

  @Test
  @DisplayName(
      "WI-OC-04: Throwing header access during CSRF checks is contained as RFC 7807 503 without"
          + " invoking the filter chain")
  void throwingHeaderAccessReturns503WithoutChain() throws Exception {
    MockHttpServletRequest req = spy(new MockHttpServletRequest("POST", "/v1/auth/refresh"));
    when(req.getHeaders(anyString()))
        .thenThrow(new IllegalStateException("header-store secret-detail"));
    MockHttpServletResponse res = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(res.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(res.getContentAsString())
        .contains("\"status\":503")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail")
        .doesNotContain("IllegalStateException");
    assertThat(res.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName(
      "WI-OC-04/HIGH-2: Throwing X-Casino-Client read is contained as 503 WITH short-circuit CORS"
          + " headers and no Set-Cookie")
  void throwingClientHeaderReadReturns503WithCorsWithoutChain() throws Exception {
    MockHttpServletRequest req = spy(new MockHttpServletRequest("POST", "/v1/auth/refresh"));
    when(req.getHeaders(HttpHeaders.ORIGIN))
        .thenAnswer(
            invocation -> java.util.Collections.enumeration(java.util.List.of(ALLOWED_ORIGIN)));
    when(req.getHeaders(CookieAuthCsrfFilter.CLIENT_HEADER_NAME))
        .thenThrow(new IllegalStateException("client-header secret-detail"));
    MockHttpServletResponse res = new MockHttpServletResponse();
    FilterChain chain = mock(FilterChain.class);

    filter.doFilter(req, res, chain);

    assertThat(res.getHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo(ALLOWED_ORIGIN);
    assertThat(res.getHeader(HttpHeaders.VARY)).contains(HttpHeaders.ORIGIN);
    assertThat(res.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.value());
    assertThat(res.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    assertThat(res.getContentAsString())
        .contains("\"status\":503")
        .contains("\"errorCode\":\"SERVICE_UNAVAILABLE\"")
        .doesNotContain("secret-detail");
    assertThat(res.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    verify(chain, never()).doFilter(any(), any());
  }

  @Test
  @DisplayName("ADR-005: Does not block login, register, or OPTIONS preflight requests")
  void ignoresNonProtectedPathsAndOptionsPreflight() throws Exception {
    MockHttpServletRequest loginReq = new MockHttpServletRequest("POST", "/v1/auth/login");
    AtomicBoolean loginPassed = new AtomicBoolean(false);
    filter.doFilter(loginReq, new MockHttpServletResponse(), (r, s) -> loginPassed.set(true));
    assertThat(loginPassed).isTrue();

    MockHttpServletRequest optionsReq = new MockHttpServletRequest("OPTIONS", "/v1/auth/refresh");
    AtomicBoolean optionsPassed = new AtomicBoolean(false);
    filter.doFilter(optionsReq, new MockHttpServletResponse(), (r, s) -> optionsPassed.set(true));
    assertThat(optionsPassed).isTrue();
  }
}
