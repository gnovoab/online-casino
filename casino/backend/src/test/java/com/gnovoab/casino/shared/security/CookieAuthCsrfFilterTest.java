package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("CookieAuthCsrfFilter Unit Tests (ADR-005)")
class CookieAuthCsrfFilterTest {

  private static final String ALLOWED_ORIGIN = "http://localhost:5173";

  private CookieAuthCsrfFilter filter;

  @BeforeEach
  void setUp() {
    filter = new CookieAuthCsrfFilter(new CorsProperties(List.of(ALLOWED_ORIGIN)));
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
    assertThat(res.getContentAsString()).contains("CSRF_ORIGIN_REJECTED");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "   ", "null", "NULL", "*", "https://evil.example", "http://localhost:5173/"})
  @DisplayName(
      "ADR-005: Rejects blank, null, wildcard, or foreign Origin with 403 and no Set-Cookie")
  void rejectsInvalidOriginValues(String invalidOrigin) throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/refresh");
    req.addHeader(HttpHeaders.ORIGIN, invalidOrigin);
    req.addHeader(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "web");
    MockHttpServletResponse res = new MockHttpServletResponse();

    filter.doFilter(req, res, (r, s) -> {});

    assertThat(res.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(res.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    assertThat(res.getContentAsString()).contains("CSRF_ORIGIN_REJECTED");
  }

  @Test
  @DisplayName("ADR-005: Rejects missing or invalid X-Casino-Client with 403 and no Set-Cookie")
  void rejectsMissingOrInvalidClientHeader() throws Exception {
    MockHttpServletRequest missing = new MockHttpServletRequest("POST", "/v1/auth/logout");
    missing.addHeader(HttpHeaders.ORIGIN, ALLOWED_ORIGIN);
    MockHttpServletResponse resMissing = new MockHttpServletResponse();
    filter.doFilter(missing, resMissing, (r, s) -> {});
    assertThat(resMissing.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(resMissing.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    assertThat(resMissing.getContentAsString()).contains("INVALID_CLIENT_HEADER");

    MockHttpServletRequest wrong = new MockHttpServletRequest("POST", "/v1/auth/refresh");
    wrong.addHeader(HttpHeaders.ORIGIN, ALLOWED_ORIGIN);
    wrong.addHeader(CookieAuthCsrfFilter.CLIENT_HEADER_NAME, "mobile");
    MockHttpServletResponse resWrong = new MockHttpServletResponse();
    filter.doFilter(wrong, resWrong, (r, s) -> {});
    assertThat(resWrong.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    assertThat(resWrong.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    assertThat(resWrong.getContentAsString()).contains("INVALID_CLIENT_HEADER");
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
