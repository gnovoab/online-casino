package com.gnovoab.virtualsports.football.sportsbook.shared;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;

/** Contained decoded-path parsing for filters and security matchers (never raw request URIs). */
public final class RequestPaths {

  private RequestPaths() {}

  public static @Nullable PathContainer pathWithinApplication(HttpServletRequest request) {
    try {
      return ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
    } catch (IllegalArgumentException ex) {
      return null;
    }
  }

  public static @Nullable String pathValue(HttpServletRequest request) {
    PathContainer path = pathWithinApplication(request);
    return path == null ? null : path.value();
  }

  public static boolean matchesAny(HttpServletRequest request, List<PathPattern> patterns) {
    PathContainer path = pathWithinApplication(request);
    if (path == null) {
      return false;
    }
    return patterns.stream().anyMatch(pattern -> pattern.matches(path));
  }
}
