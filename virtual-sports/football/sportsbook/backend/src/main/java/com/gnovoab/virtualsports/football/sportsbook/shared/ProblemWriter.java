package com.gnovoab.virtualsports.football.sportsbook.shared;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import tools.jackson.databind.json.JsonMapper;

/** Writes RFC 7807 ProblemDetail responses from filters without leaking details. */
public final class ProblemWriter {

  private ProblemWriter() {}

  public static void write(
      HttpServletResponse response,
      JsonMapper jsonMapper,
      String problemTypeBaseUri,
      HttpStatus status,
      SportsbookErrorCode errorCode)
      throws IOException {
    write(
        response,
        jsonMapper,
        problemTypeBaseUri,
        status,
        errorCode.title(),
        errorCode.detail(),
        errorCode.name());
  }

  public static void write(
      HttpServletResponse response,
      JsonMapper jsonMapper,
      String problemTypeBaseUri,
      HttpStatus status,
      String title,
      String detail,
      String errorCode)
      throws IOException {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
    problem.setTitle(title);
    problem.setType(
        URI.create(
            problemTypeBaseUri + "/" + errorCode.toLowerCase(Locale.ROOT).replace('_', '-')));
    problem.setProperty("errorCode", errorCode);
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setCharacterEncoding("UTF-8");
    response.setHeader("Cache-Control", "no-store");
    response.getWriter().write(jsonMapper.writeValueAsString(problem));
    response.getWriter().flush();
  }
}
