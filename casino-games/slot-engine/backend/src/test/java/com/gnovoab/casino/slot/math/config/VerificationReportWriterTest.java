package com.gnovoab.casino.slot.math.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalDouble;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("VerificationReportWriter — deterministic byte-stable JSON serialization")
class VerificationReportWriterTest {

  @Test
  @DisplayName("Writes deterministic bytes and round-trips through the strict report loader")
  void deterministicWriteAndRoundTrip(@TempDir Path tempDir) throws Exception {
    VerificationReport report = ConfigTestSupport.baseReport();
    String first = VerificationReportWriter.toJson(report);
    String second = VerificationReportWriter.toJson(report);
    assertThat(first).isEqualTo(second);
    assertThat(first).contains("\"status\": \"PASSED\"");
    Path path = tempDir.resolve("report.json");
    VerificationReportWriter.write(report, path);
    assertThat(Files.readAllBytes(path)).isEqualTo(first.getBytes(StandardCharsets.UTF_8));
    VerificationReport parsed =
        VerificationReportLoader.parse(Files.readAllBytes(path), path.toString());
    assertThat(parsed).isEqualTo(report);

    VerificationReport withoutExact =
        new VerificationReport(
            "model",
            "2.0.0",
            "a".repeat(64),
            VerificationReport.MODE_MC_ONLY,
            7L,
            10_000_000L,
            4,
            OptionalDouble.empty(),
            0.95,
            1.0,
            0.25,
            10L,
            0.949,
            0.951,
            "PASSED");
    String noExactJson = VerificationReportWriter.toJson(withoutExact);
    assertThat(noExactJson).doesNotContain("exactRtpBps");
    Path noExactPath = tempDir.resolve("nested/report.json");
    VerificationReportWriter.write(withoutExact, noExactPath);
    assertThat(VerificationReportLoader.parse(Files.readAllBytes(noExactPath), "r.json"))
        .isEqualTo(withoutExact);
  }
}
