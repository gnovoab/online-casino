package com.gnovoab.casino.slot.math.config;

import java.nio.file.Path;

/** Safe construction of logical and filesystem artifact paths from validated identifiers. */
public final class MathArtifactPaths {

  private MathArtifactPaths() {}

  /** Joins validated path segments under a logical root, rejecting traversal segments. */
  public static String logicalPath(String root, String... segments) {
    StringBuilder out = new StringBuilder(root);
    for (String segment : segments) {
      requireSafeSegment(segment, root);
      out.append('/').append(segment);
    }
    return out.toString();
  }

  /** Resolves validated path segments under a filesystem root and proves containment. */
  public static Path resolveWithin(Path root, String... segments) {
    Path normalizedRoot = root.toAbsolutePath().normalize();
    Path resolved = normalizedRoot;
    for (String segment : segments) {
      requireSafeSegment(segment, root.toString());
      resolved = resolved.resolve(segment);
    }
    resolved = resolved.normalize();
    if (!resolved.startsWith(normalizedRoot)) {
      throw new MathValidationException(
          root.toString(), "$", "resolved artifact path escapes root: " + resolved);
    }
    return resolved;
  }

  private static void requireSafeSegment(String segment, String root) {
    if (segment == null
        || segment.isBlank()
        || ".".equals(segment)
        || "..".equals(segment)
        || segment.indexOf('/') >= 0
        || segment.indexOf('\\') >= 0) {
      throw new MathValidationException(
          root, "$", "unsafe artifact path segment '" + segment + "'");
    }
  }
}
