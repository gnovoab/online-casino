package com.gnovoab.virtualsports.football.engine.shared;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** Shared decoded-path classifier for the Snapshot API route boundary. */
public final class SnapshotPaths {

  private static final PathPattern PATTERN =
      PathPatternParser.defaultInstance.parse("/v1/matches/**");

  private SnapshotPaths() {}

  public static boolean matches(HttpServletRequest request) {
    try {
      PathContainer path = ServletRequestPathUtils.parseAndCache(request).pathWithinApplication();
      return PATTERN.matches(path);
    } catch (IllegalArgumentException ex) {
      return false;
    }
  }
}
