package com.gnovoab.casino.slot.math.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;

/** Strict loader for committed checksummed verification report JSON files. */
public final class VerificationReportLoader {

  private static final Set<String> REPORT_FIELDS =
      Set.of(
          "mathModelId",
          "mathVersion",
          "mathHash",
          "verificationMode",
          "seed",
          "spinCount",
          "shardCount",
          "exactRtpBps",
          "observedRtp",
          "stdDev",
          "hitFreq",
          "maxObservedWinCredits",
          "ci95Low",
          "ci95High",
          "status");

  private VerificationReportLoader() {}

  public static VerificationReport load(Path path) {
    try {
      return parse(Files.readAllBytes(path), path.toString());
    } catch (IOException ex) {
      throw new MathValidationException(
          path.toString(), "$", "unable to read file: " + ex.getMessage(), ex);
    }
  }

  public static VerificationReport parse(byte[] bytes, String sourceName) {
    StrictJson.Value root = StrictJson.parse(bytes, sourceName);
    StrictJson.ObjectValue object =
        StrictSchema.object(root, sourceName, "$", "verification report");
    StrictSchema.rejectUnknown(object, sourceName, "$", REPORT_FIELDS, "verification report");
    Map<String, StrictJson.Value> fields = object.fields();

    String mathModelId =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "mathModelId"),
            sourceName,
            "$.mathModelId",
            "mathModelId");
    String mathVersion =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "mathVersion"),
            sourceName,
            "$.mathVersion",
            "mathVersion");
    String mathHash =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "mathHash"),
            sourceName,
            "$.mathHash",
            "mathHash");
    String verificationMode =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "verificationMode"),
            sourceName,
            "$.verificationMode",
            "verificationMode");
    long seed =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "seed"),
            sourceName,
            "$.seed",
            "seed");
    long spinCount =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "spinCount"),
            sourceName,
            "$.spinCount",
            "spinCount");
    int shardCount =
        StrictSchema.intValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "shardCount"),
            sourceName,
            "$.shardCount",
            "shardCount");
    OptionalDouble exactRtpBps = OptionalDouble.empty();
    if (fields.containsKey("exactRtpBps")) {
      double parsed =
          StrictSchema.decimalValue(
              StrictSchema.requireField(object, fields, sourceName, "$", "exactRtpBps"),
              sourceName,
              "$.exactRtpBps",
              "exactRtpBps");
      exactRtpBps = OptionalDouble.of(parsed);
    }
    double observedRtp =
        StrictSchema.decimalValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "observedRtp"),
            sourceName,
            "$.observedRtp",
            "observedRtp");
    double stdDev =
        StrictSchema.decimalValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "stdDev"),
            sourceName,
            "$.stdDev",
            "stdDev");
    double hitFreq =
        StrictSchema.decimalValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "hitFreq"),
            sourceName,
            "$.hitFreq",
            "hitFreq");
    long maxObservedWinCredits =
        StrictSchema.longValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "maxObservedWinCredits"),
            sourceName,
            "$.maxObservedWinCredits",
            "maxObservedWinCredits");
    double ci95Low =
        StrictSchema.decimalValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "ci95Low"),
            sourceName,
            "$.ci95Low",
            "ci95Low");
    double ci95High =
        StrictSchema.decimalValue(
            StrictSchema.requireField(object, fields, sourceName, "$", "ci95High"),
            sourceName,
            "$.ci95High",
            "ci95High");
    String status =
        StrictSchema.string(
            StrictSchema.requireField(object, fields, sourceName, "$", "status"),
            sourceName,
            "$.status",
            "status");

    return new VerificationReport(
        mathModelId,
        mathVersion,
        mathHash,
        verificationMode,
        seed,
        spinCount,
        shardCount,
        exactRtpBps,
        observedRtp,
        stdDev,
        hitFreq,
        maxObservedWinCredits,
        ci95Low,
        ci95High,
        status);
  }
}
