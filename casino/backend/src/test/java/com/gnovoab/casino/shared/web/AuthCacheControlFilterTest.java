package com.gnovoab.casino.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("AuthCacheControlFilter Unit Tests (ADR-005)")
class AuthCacheControlFilterTest {

  private final AuthCacheControlFilter filter = new AuthCacheControlFilter();

  @Test
  @DisplayName("ADR-005: Emits Cache-Control: no-store on all /v1/auth/* routes")
  void setsNoStoreOnAuthPaths() throws Exception {
    for (String path :
        new String[] {
          "/v1/auth/login", "/v1/auth/register", "/v1/auth/refresh", "/v1/auth/logout"
        }) {
      MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
      MockHttpServletResponse res = new MockHttpServletResponse();
      filter.doFilter(req, res, (r, s) -> {});
      assertThat(res.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }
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
