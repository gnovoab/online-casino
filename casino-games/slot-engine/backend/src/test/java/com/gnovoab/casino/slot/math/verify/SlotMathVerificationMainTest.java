package com.gnovoab.casino.slot.math.verify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.config.MathValidationException;
import com.gnovoab.casino.slot.math.config.VerificationReport;
import com.gnovoab.casino.slot.math.config.VerificationReportLoader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("verifySlotMath runner — immutability, path safety, parity & byte reproducibility")
class SlotMathVerificationMainTest {

  private static final String DESCRIPTOR_RESOURCE = "slots/games/classic-3reel.json";
  private static final String PACK_RESOURCE = "slots/math/classic-3reel/1.0.0.json";
  private static final String REPORT_RESOURCE = "slots/verification/classic-3reel/1.0.0.json";

  private static byte[] resource(String path) {
    try (InputStream stream =
        SlotMathVerificationMainTest.class.getClassLoader().getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("Missing test resource " + path);
      }
      return stream.readAllBytes();
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  private static Path writeArtifacts(Path gamesDir, Path mathDir) throws IOException {
    Files.createDirectories(gamesDir);
    Path packDir = mathDir.resolve("classic-3reel");
    Files.createDirectories(packDir);
    Path descriptorPath = gamesDir.resolve("classic-3reel.json");
    Path packPath = packDir.resolve("1.0.0.json");
    Files.write(descriptorPath, resource(DESCRIPTOR_RESOURCE));
    Files.write(packPath, resource(PACK_RESOURCE));
    return packPath;
  }

  @Test
  @DisplayName("Small fixed config runs twice produce byte-identical report bytes in output dirs")
  void smallFixedRunIsByteReproducible(@TempDir Path tempDir) throws Exception {
    Path gamesDir = tempDir.resolve("games");
    Path mathDir = tempDir.resolve("math");
    Path committedDir = tempDir.resolve("committed");
    Path out1 = tempDir.resolve("out1");
    Path out2 = tempDir.resolve("out2");
    Files.createDirectories(committedDir);
    writeArtifacts(gamesDir, mathDir);

    List<Path> first =
        SlotMathVerificationMain.run(
            gamesDir, mathDir, out1, committedDir, 77L, 200_000L, 2, true, 1L);
    List<Path> second =
        SlotMathVerificationMain.run(
            gamesDir, mathDir, out2, committedDir, 77L, 200_000L, 2, true, 1L);
    assertThat(first).hasSize(1);
    assertThat(second).hasSize(1);
    assertThat(first).doesNotContain(second.get(0));
    byte[] bytes1 = Files.readAllBytes(first.get(0));
    byte[] bytes2 = Files.readAllBytes(second.get(0));
    assertThat(bytes1).isEqualTo(bytes2);
    VerificationReport report = VerificationReportLoader.parse(bytes1, "candidate.json");
    assertThat(report.mathHash())
        .isEqualTo("16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58");
    assertThat(report.seed()).isEqualTo(77L);
    assertThat(report.spinCount()).isEqualTo(200_000L);
    assertThat(report.shardCount()).isEqualTo(2);
    assertThat(report.verificationMode()).isEqualTo(VerificationReport.MODE_EXACT_AND_MC);
    assertThat(report.status()).isEqualTo("PASSED");
  }

  @Test
  @DisplayName("Missing committed report is refused by default; explicit opt-in writes only output")
  void missingCommittedReportDefaultRefusalAndOptIn(@TempDir Path tempDir) throws Exception {
    Path gamesDir = tempDir.resolve("games");
    Path mathDir = tempDir.resolve("math");
    Path committedDir = tempDir.resolve("committed");
    Path outDir = tempDir.resolve("out");
    Files.createDirectories(committedDir);
    writeArtifacts(gamesDir, mathDir);

    assertThatThrownBy(() ->
            SlotMathVerificationMain.run(
                gamesDir, mathDir, outDir, committedDir, 1L, 200_000L, 2, false, 1L))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("missing committed verification report");
    assertThat(Files.exists(outDir.resolve("classic-3reel/1.0.0.json"))).isFalse();

    SlotMathVerificationMain.run(
        gamesDir, mathDir, outDir, committedDir, 1L, 200_000L, 2, true, 1L);
    assertThat(Files.isRegularFile(outDir.resolve("classic-3reel/1.0.0.json"))).isTrue();
    assertThat(Files.exists(committedDir.resolve("classic-3reel/1.0.0.json"))).isFalse();
  }

  @Test
  @DisplayName(
      "Edited immutable pack with existing report hash fails before recomputation/overwrite")
  void editedPackWithoutSemverBumpFails(@TempDir Path tempDir) throws Exception {
    Path gamesDir = tempDir.resolve("games");
    Path mathDir = tempDir.resolve("math");
    Path committedDir = tempDir.resolve("committed");
    Path outDir = tempDir.resolve("out");
    Path packPath = writeArtifacts(gamesDir, mathDir);
    String editedPack =
        new String(Files.readAllBytes(packPath), StandardCharsets.UTF_8)
            .replace("\"payInCredits\": 400", "\"payInCredits\": 401");
    Files.writeString(packPath, editedPack, StandardCharsets.UTF_8);
    Path committedPath = committedDir.resolve("classic-3reel/1.0.0.json");
    Files.createDirectories(committedPath.getParent());
    Files.write(committedPath, resource(REPORT_RESOURCE));
    byte[] committedBefore = Files.readAllBytes(committedPath);

    assertThatThrownBy(() ->
            SlotMathVerificationMain.run(
                gamesDir, mathDir, outDir, committedDir, 1L, 200_000L, 2, false, 1L))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("$.mathHash")
        .hasMessageContaining("SemVer");
    assertThat(Files.readAllBytes(committedPath)).isEqualTo(committedBefore);
    assertThat(Files.exists(outDir.resolve("classic-3reel/1.0.0.json"))).isFalse();
  }

  @Test
  @DisplayName("Regenerated report differing from committed report fails without overwriting it")
  void differingRegeneratedReportFails(@TempDir Path tempDir) throws Exception {
    Path gamesDir = tempDir.resolve("games");
    Path mathDir = tempDir.resolve("math");
    Path committedDir = tempDir.resolve("committed");
    Path out = tempDir.resolve("out");
    writeArtifacts(gamesDir, mathDir);
    SlotMathVerificationMain.run(
        gamesDir, mathDir, committedDir, committedDir, 77L, 200_000L, 2, true, 1L);
    Path committedPath = committedDir.resolve("classic-3reel/1.0.0.json");
    byte[] committedBytes = Files.readAllBytes(committedPath);

    assertThatThrownBy(() ->
            SlotMathVerificationMain.run(
                gamesDir, mathDir, out, committedDir, 78L, 200_000L, 2, false, 1L))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("differs from committed report");
    assertThat(Files.readAllBytes(committedPath)).isEqualTo(committedBytes);
  }

  @Test
  @DisplayName("Descriptor filename/gameId mismatch fails fast before certification")
  void descriptorFilenameMismatchRejected(@TempDir Path tempDir) throws Exception {
    Path gamesDir = tempDir.resolve("games");
    Path mathDir = tempDir.resolve("math");
    Path committedDir = tempDir.resolve("committed");
    Path outDir = tempDir.resolve("out");
    Files.createDirectories(gamesDir);
    Files.createDirectories(committedDir);
    Files.writeString(
        gamesDir.resolve("wrong-name.json"),
        new String(resource(DESCRIPTOR_RESOURCE), StandardCharsets.UTF_8));
    Path packDir = mathDir.resolve("classic-3reel");
    Files.createDirectories(packDir);
    Files.write(packDir.resolve("1.0.0.json"), resource(PACK_RESOURCE));

    assertThatThrownBy(() ->
            SlotMathVerificationMain.run(
                gamesDir, mathDir, outDir, committedDir, 1L, 200_000L, 2, true, 1L))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("$.gameId")
        .hasMessageContaining("must match descriptor filename");
  }

  @Test
  @DisplayName("Traversal identifiers are rejected by descriptor basics before path resolution")
  void traversalIdentifiersRejected(@TempDir Path tempDir) throws Exception {
    Path gamesDir = tempDir.resolve("games");
    Path mathDir = tempDir.resolve("math");
    Path committedDir = tempDir.resolve("committed");
    Path outDir = tempDir.resolve("out");
    writeArtifacts(gamesDir, mathDir);
    Files.createDirectories(committedDir);
    String descriptor =
        new String(resource(DESCRIPTOR_RESOURCE), StandardCharsets.UTF_8)
            .replace("\"mathModelId\": \"classic-3reel\"", "\"mathModelId\": \"../evil\"");
    Files.writeString(gamesDir.resolve("classic-3reel.json"), descriptor, StandardCharsets.UTF_8);

    assertThatThrownBy(() ->
            SlotMathVerificationMain.run(
                gamesDir, mathDir, outDir, committedDir, 1L, 200_000L, 2, true, 1L))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("$.mathModelRef.mathModelId");
  }
}
