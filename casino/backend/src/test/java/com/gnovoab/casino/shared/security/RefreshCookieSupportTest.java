package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

@DisplayName("RefreshCookieSupport Unit Tests (ADR-005, SEC-4, PD-2)")
class RefreshCookieSupportTest {

  private RefreshCookieSupport cookieSupport;

  @BeforeEach
  void setUp() {
    JwtProperties jwtProperties = new JwtProperties(null, null, 900L, 7L, null, null, true, null);
    cookieSupport = new RefreshCookieSupport(jwtProperties);
  }

  @Test
  @DisplayName(
      "ADR-005: createRefreshCookie sets host-only __Secure-casino_rt with HttpOnly, Secure,"
          + " SameSite=Strict, Path=/v1/auth, Max-Age=604800 and no Domain")
  void createRefreshCookieEmitsExactAttributes() {
    String header = cookieSupport.createRefreshCookie("rt_sample123").toString();

    assertThat(header)
        .contains("__Secure-casino_rt=rt_sample123")
        .contains("Path=/v1/auth")
        .contains("Max-Age=604800")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .doesNotContain("Domain=");
  }

  @Test
  @DisplayName(
      "ADR-005: clearRefreshCookie sets exact matching attributes with Max-Age=0 and no Domain")
  void clearRefreshCookieEmitsExactAttributes() {
    String header = cookieSupport.clearRefreshCookie().toString();

    assertThat(header)
        .contains("__Secure-casino_rt=")
        .contains("Path=/v1/auth")
        .contains("Max-Age=0")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .doesNotContain("Domain=");
  }

  @Test
  @DisplayName("ADR-005: extractRefreshToken handles missing, single, blank, and duplicate cookies")
  void extractRefreshTokenHandlesServletCookies() {
    MockHttpServletRequest emptyReq = new MockHttpServletRequest();
    assertThat(cookieSupport.extractRefreshToken(emptyReq))
        .isInstanceOf(RefreshCookieSupport.CookieExtraction.Missing.class);

    MockHttpServletRequest singleReq = new MockHttpServletRequest();
    singleReq.setCookies(new Cookie("__Secure-casino_rt", "rt_valid"));
    assertThat(cookieSupport.extractRefreshToken(singleReq))
        .isEqualTo(new RefreshCookieSupport.CookieExtraction.Present("rt_valid"));

    MockHttpServletRequest blankReq = new MockHttpServletRequest();
    blankReq.setCookies(new Cookie("__Secure-casino_rt", "   "));
    assertThat(cookieSupport.extractRefreshToken(blankReq))
        .isInstanceOf(RefreshCookieSupport.CookieExtraction.Missing.class);

    MockHttpServletRequest dupReq = new MockHttpServletRequest();
    dupReq.setCookies(
        new Cookie("__Secure-casino_rt", "rt_one"), new Cookie("__Secure-casino_rt", "rt_two"));
    assertThat(cookieSupport.extractRefreshToken(dupReq))
        .isInstanceOf(RefreshCookieSupport.CookieExtraction.Duplicate.class);
  }

  @Test
  @DisplayName(
      "SEC-4 & PD-2: Inspects raw Cookie headers first, detects duplicates across multiple Cookie"
          + " headers and valueless/malformed segments, and unwraps RFC 6265 quotes")
  void extractRefreshTokenHandlesRawHeadersQuotesAndMalformedDuplicates() {
    // Multiple separate Cookie headers
    MockHttpServletRequest multiHeader = new MockHttpServletRequest();
    multiHeader.addHeader(HttpHeaders.COOKIE, "__Secure-casino_rt=rt_one");
    multiHeader.addHeader(HttpHeaders.COOKIE, "__Secure-casino_rt=rt_two");
    assertThat(cookieSupport.extractRefreshToken(multiHeader))
        .isInstanceOf(RefreshCookieSupport.CookieExtraction.Duplicate.class);

    // Valueless duplicate segment + valid cookie
    MockHttpServletRequest valuelessDup = new MockHttpServletRequest();
    valuelessDup.addHeader(HttpHeaders.COOKIE, "__Secure-casino_rt; __Secure-casino_rt=rt_valid");
    assertThat(cookieSupport.extractRefreshToken(valuelessDup))
        .isInstanceOf(RefreshCookieSupport.CookieExtraction.Duplicate.class);

    // Raw header takes precedence over servlet getCookies() even when servlet parsed only one
    MockHttpServletRequest bothPresent = new MockHttpServletRequest();
    bothPresent.setCookies(new Cookie("__Secure-casino_rt", "rt_valid"));
    bothPresent.addHeader(HttpHeaders.COOKIE, "__Secure-casino_rt; __Secure-casino_rt=rt_valid");
    assertThat(cookieSupport.extractRefreshToken(bothPresent))
        .isInstanceOf(RefreshCookieSupport.CookieExtraction.Duplicate.class);

    // RFC 6265 quoted value unwrapping on raw header and servlet cookie
    MockHttpServletRequest quotedRaw = new MockHttpServletRequest();
    quotedRaw.addHeader(HttpHeaders.COOKIE, "other=1; __Secure-casino_rt=\"rt_quoted_value\"");
    assertThat(cookieSupport.extractRefreshToken(quotedRaw))
        .isEqualTo(new RefreshCookieSupport.CookieExtraction.Present("rt_quoted_value"));

    MockHttpServletRequest quotedServlet = new MockHttpServletRequest();
    quotedServlet.setCookies(new Cookie("__Secure-casino_rt", "\"rt_servlet_quoted\""));
    assertThat(cookieSupport.extractRefreshToken(quotedServlet))
        .isEqualTo(new RefreshCookieSupport.CookieExtraction.Present("rt_servlet_quoted"));
  }
}
