package com.gnovoab.casino.shared.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * Builds and parses the ADR-005 host-only {@code __Secure-casino_rt} refresh token cookie.
 *
 * <p>{@code Secure} is always set and never toggled by configuration in any profile. No {@code
 * Domain} attribute is emitted so the cookie remains strictly host-only.
 */
@Component
public class RefreshCookieSupport {

  public static final String COOKIE_NAME = "__Secure-casino_rt";
  public static final String COOKIE_PATH = "/v1/auth";
  public static final String SAME_SITE = "Strict";

  private final Duration refreshTokenTtl;

  public RefreshCookieSupport(JwtProperties jwtProperties) {
    this.refreshTokenTtl = Duration.ofDays(jwtProperties.effectiveRefreshTokenTtlDays());
  }

  public ResponseCookie createRefreshCookie(String rawRefreshToken) {
    return ResponseCookie.from(COOKIE_NAME, rawRefreshToken)
        .httpOnly(true)
        .secure(true)
        .sameSite(SAME_SITE)
        .path(COOKIE_PATH)
        .maxAge(refreshTokenTtl)
        .build();
  }

  public ResponseCookie clearRefreshCookie() {
    return ResponseCookie.from(COOKIE_NAME, "")
        .httpOnly(true)
        .secure(true)
        .sameSite(SAME_SITE)
        .path(COOKIE_PATH)
        .maxAge(Duration.ZERO)
        .build();
  }

  public CookieExtraction extractRefreshToken(HttpServletRequest request) {
    List<String> values = collectRefreshCookieValues(request);
    if (values.isEmpty()) {
      return new CookieExtraction.Missing();
    }
    if (values.size() > 1) {
      return new CookieExtraction.Duplicate();
    }
    String value = values.getFirst();
    if (value == null || value.isBlank()) {
      return new CookieExtraction.Missing();
    }
    return new CookieExtraction.Present(value);
  }

  private static List<String> collectRefreshCookieValues(HttpServletRequest request) {
    List<String> values = new ArrayList<>();
    Cookie[] cookies = request.getCookies();
    if (cookies != null) {
      for (Cookie cookie : cookies) {
        if (COOKIE_NAME.equals(cookie.getName())) {
          values.add(cookie.getValue());
        }
      }
      return values;
    }

    // Fallback for raw Cookie headers when the servlet container/mock did not pre-parse cookies.
    Enumeration<String> cookieHeaders = request.getHeaders(HttpHeaders.COOKIE);
    if (cookieHeaders == null) {
      return values;
    }
    while (cookieHeaders.hasMoreElements()) {
      String header = cookieHeaders.nextElement();
      if (header == null || header.isBlank()) {
        continue;
      }
      for (String pair : header.split(";", -1)) {
        String trimmed = pair.trim();
        int eqIdx = trimmed.indexOf('=');
        if (eqIdx <= 0) {
          continue;
        }
        String name = trimmed.substring(0, eqIdx).trim();
        if (COOKIE_NAME.equals(name)) {
          values.add(trimmed.substring(eqIdx + 1).trim());
        }
      }
    }
    return values;
  }

  public sealed interface CookieExtraction {
    record Missing() implements CookieExtraction {}

    record Present(String value) implements CookieExtraction {}

    record Duplicate() implements CookieExtraction {}
  }
}
