package com.gnovoab.casino.shared.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import org.jspecify.annotations.Nullable;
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
    RawHeaderScan rawScan = collectFromRawHeaders(request);
    List<String> servletValues = collectFromServletCookies(request);

    if (rawScan.values().size() > 1 || servletValues.size() > 1) {
      return new CookieExtraction.Duplicate();
    }

    List<String> authoritative = rawScan.headerPresent() ? rawScan.values() : servletValues;
    if (authoritative.isEmpty()) {
      return new CookieExtraction.Missing();
    }
    String value = authoritative.getFirst();
    if (value == null || value.isBlank()) {
      return new CookieExtraction.Missing();
    }
    return new CookieExtraction.Present(value);
  }

  private static RawHeaderScan collectFromRawHeaders(HttpServletRequest request) {
    List<String> values = new ArrayList<>();
    boolean headerPresent = false;
    Enumeration<String> cookieHeaders = request.getHeaders(HttpHeaders.COOKIE);
    if (cookieHeaders == null) {
      return new RawHeaderScan(false, values);
    }
    while (cookieHeaders.hasMoreElements()) {
      headerPresent = true;
      String header = cookieHeaders.nextElement();
      if (header == null || header.isBlank()) {
        continue;
      }
      for (String segment : header.split(";", -1)) {
        String trimmed = segment.trim();
        if (trimmed.isEmpty()) {
          continue;
        }
        int eqIdx = trimmed.indexOf('=');
        String name = eqIdx >= 0 ? trimmed.substring(0, eqIdx).trim() : trimmed;
        if (COOKIE_NAME.equals(name)) {
          String rawValue = eqIdx >= 0 ? trimmed.substring(eqIdx + 1).trim() : "";
          values.add(unwrapQuotes(rawValue));
        }
      }
    }
    return new RawHeaderScan(headerPresent, values);
  }

  private static List<String> collectFromServletCookies(HttpServletRequest request) {
    List<String> values = new ArrayList<>();
    Cookie[] cookies = request.getCookies();
    if (cookies == null) {
      return values;
    }
    for (Cookie cookie : cookies) {
      if (COOKIE_NAME.equals(cookie.getName())) {
        values.add(unwrapQuotes(cookie.getValue()));
      }
    }
    return values;
  }

  private static String unwrapQuotes(@Nullable String value) {
    if (value == null) {
      return "";
    }
    if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
      return value.substring(1, value.length() - 1);
    }
    return value;
  }

  private record RawHeaderScan(boolean headerPresent, List<String> values) {}

  public sealed interface CookieExtraction {
    record Missing() implements CookieExtraction {}

    record Present(String value) implements CookieExtraction {}

    record Duplicate() implements CookieExtraction {}
  }
}
