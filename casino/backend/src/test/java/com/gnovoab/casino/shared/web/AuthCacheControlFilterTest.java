package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("AuthCacheControlFilter Unit Tests (ADR-005, SEC-1, PD-6)")
class AuthCacheControlFilterTest {

  private final AuthCacheControlFilter filter = new AuthCacheControlFilter();

  @Test
  @DisplayName("ADR-005 & SEC-1: Emits Cache-Control: no-store on /v1/auth/* and encoded paths")
  void setsNoStoreOnAuthAndEncodedPaths() throws Exception {
    for (String path :
        new String[] {
          "/v1/auth/login",
          "/v1/auth/register",
          "/v1/auth/refresh",
          "/v1/auth/logout",
          "/v1/auth/%72efresh",
          "/%761/auth/login"
        }) {
      MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(req, res, (r, s) -> {});
      assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }
  }

  @Test
  @DisplayName("PD-6: Runs on ERROR dispatch and emits Cache-Control: no-store for auth error URIs")
  void setsNoStoreOnErrorDispatchForAuthUri() throws Exception {
    assertThat(filter.shouldNotFilterErrorDispatch()).isFalse();

    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/error");
    req.setDispatcherType(DispatcherType.ERROR);
    req.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/v1/auth/refresh");
    MockHttpServletResponse res = new MockHttpServletResponse();
    filter.doFilter(req, res, (r, s) -> {});

    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
  }

  @Test
  @DisplayName(
      "SEC-1: Fails closed with 400 Bad Request and no-store on malformed percent-encoding")
  void failsClosedOnMalformedPercentEncoding() throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("POST", "/v1/auth/%ZZ");
    MockHttpServletResponse res = new MockHttpServletResponse();
    filter.doFilter(req, res, (r, s) -> {});

    assertThat(res.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(res.getContentAsString()).contains("MALFORMED_REQUEST_PATH");
  }

  @Test
  @DisplayName("Does not set Cache-Control on non-auth routes")
  void leavesNonAuthPathsUntouched() throws Exception {
    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/v1/lobby/games");
    MockHttpServletResponse res = new MockHttpServletResponse();
    filter.doFilter(req, res, (r, s) -> {});
    assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isNull();
  }
}
