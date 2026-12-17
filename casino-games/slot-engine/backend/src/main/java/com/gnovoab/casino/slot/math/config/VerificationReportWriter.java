package com.gnovoab.casino.slot.math.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Deterministic pretty JSON writer for committed verification reports. */
public final class VerificationReportWriter {

  private VerificationReportWriter() {}

  public static String toJson(VerificationReport report) {
    StringBuilder out = new StringBuilder();
    out.append("{\n");
    appendString(out, "  \"mathModelId\": ", report.mathModelId(), true);
    appendString(out, "  \"mathVersion\": ", report.mathVersion(), true);
    appendString(out, "  \"mathHash\": ", report.mathHash(), true);
    appendString(out, "  \"verificationMode\": ", report.verificationMode(), true);
    out.append("  \"seed\": ").append(report.seed()).append(",\n");
    out.append("  \"spinCount\": ").append(report.spinCount()).append(",\n");
    out.append("  \"shardCount\": ").append(report.shardCount()).append(",\n");
    if (report.exactRtpBps().isPresent()) {
      out.append("  \"exactRtpBps\": ")
          .append(Double.toString(report.exactRtpBps().getAsDouble()))
          .append(",\n");
    }
    out.append("  \"observedRtp\": ").append(Double.toString(report.observedRtp())).append(",\n");
    out.append("  \"stdDev\": ").append(Double.toString(report.stdDev())).append(",\n");
    out.append("  \"hitFreq\": ").append(Double.toString(report.hitFreq())).append(",\n");
    out.append("  \"maxObservedWinCredits\": ")
        .append(report.maxObservedWinCredits())
        .append(",\n");
    out.append("  \"ci95Low\": ").append(Double.toString(report.ci95Low())).append(",\n");
    out.append("  \"ci95High\": ").append(Double.toString(report.ci95High())).append(",\n");
    appendString(out, "  \"status\": ", report.status(), false);
    out.append("}\n");
    return out.toString();
  }

  public static void write(VerificationReport report, Path path) {
    try {
      Path parent = path.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.writeString(path, toJson(report), StandardCharsets.UTF_8);
    } catch (IOException ex) {
      throw new IllegalStateException("Unable to write verification report " + path, ex);
    }
  }

  private static void appendString(StringBuilder out, String prefix, String value, boolean comma) {
    out.append(prefix);
    StrictJson.appendString(out, value);
    if (comma) {
      out.append(',');
    }
    out.append('\n');
  }
}
