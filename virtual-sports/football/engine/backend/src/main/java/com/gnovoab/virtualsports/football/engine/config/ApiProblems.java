package com.gnovoab.virtualsports.football.engine.config;

import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** Builds leak-free RFC 7807 problem details with stable snake-case error codes. */
public final class ApiProblems {

  private ApiProblems() {}

  public static ProblemDetail create(
      String baseUri, HttpStatus status, String errorCode, String title, String detail) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setTitle(title);
    problem.setType(URI.create(normalizeBaseUri(baseUri) + "/" + slug(errorCode)));
    problem.setProperty("errorCode", errorCode);
    return problem;
  }

  public static String slug(String errorCode) {
    return errorCode.toLowerCase(Locale.ROOT).replace('_', '-');
  }

  private static String normalizeBaseUri(String baseUri) {
    if (baseUri == null || baseUri.isBlank()) {
      return "https://engine.gnovoab.com/errors";
    }
    return baseUri.endsWith("/") ? baseUri.substring(0, baseUri.length() - 1) : baseUri;
  }
}
