package com.gnovoab.casino.slot.math.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import com.gnovoab.casino.slot.math.kernel.MathPack;
import com.gnovoab.casino.slot.math.kernel.PaytableScope;
import com.gnovoab.casino.slot.math.kernel.SymbolRole;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Math Artifact Loaders — strict schema mapping & canonical mathHash")
class ArtifactLoaderTest {

  @Test
  @DisplayName("Loads classic-3reel descriptor, pack and report from real resources")
  void loadsRealArtifacts() {
    GameDescriptor descriptor = ConfigTestSupport.baseDescriptor();
    assertThat(descriptor.gameId()).isEqualTo("classic-3reel");
    assertThat(descriptor.displayName()).isEqualTo("Classic 3-Reel");
    assertThat(descriptor.mathModelRef().mathModelId()).isEqualTo("classic-3reel");
    assertThat(descriptor.mathModelRef().activeVersion()).isEqualTo("1.0.0");
    assertThat(descriptor.betting().coinValuesMinorUnits())
        .containsExactly(1L, 5L, 10L, 20L, 50L, 100L, 200L, 500L);
    assertThat(descriptor.betting().defaultCoinValueMinorUnits()).isEqualTo(20L);
    assertThat(descriptor.betting().maxWinMultiplier()).isEqualTo(100L);
    assertThat(descriptor.presentation().themeKey()).isEqualTo("classic-3reel-fruit");
    assertThat(descriptor.presentation().stripPreviewPadding()).isEqualTo(1);

    LoadedMathPack loaded = ConfigTestSupport.baseLoadedPack();
    assertThat(loaded.mathHash()).isEqualTo(ConfigTestSupport.CLASSIC_HASH);
    assertThat(loaded.canonicalJson()).startsWith("{\"board\":{\"defaultReelHeights\":[3,3,3]},");
    MathPack pack = loaded.pack();
    assertThat(pack.schemaVersion()).isEqualTo(1);
    assertThat(pack.mathModelId()).isEqualTo("classic-3reel");
    assertThat(pack.version()).isEqualTo("1.0.0");
    assertThat(pack.mechanicType()).isEqualTo("FIXED_PAYLINES");
    assertThat(pack.targetRtpBps()).isEqualTo(9600);
    assertThat(pack.provenance().referenceUrls()).hasSize(4);
    assertThat(pack.board().defaultReelHeights()).containsExactly(3, 3, 3);
    assertThat(pack.reelCount()).isEqualTo(3);
    assertThat(pack.symbols()).hasSize(7);
    assertThat(pack.symbols().get(0).role()).isEqualTo(SymbolRole.REGULAR);
    assertThat(pack.evaluation().mode()).isEqualTo("PAYLINES_LEFT_TO_RIGHT");
    assertThat(pack.evaluation().costInCredits()).isEqualTo(5L);
    assertThat(pack.evaluation().paylines()).hasSize(5);
    assertThat(pack.paytable()).hasSize(8);
    assertThat(pack.paytable().get(0).scope()).isEqualTo(PaytableScope.PAYLINE);
    assertThat(pack.reelSets()).hasSize(1);
    assertThat(pack.baseReelSet().reelSetId()).isEqualTo("BASE");
    assertThat(pack.weightedTables()).isEmpty();
    assertThat(pack.features()).isEmpty();
    assertThat(pack.maxFeatureSpins()).isZero();
    assertThat(pack.maxRespins()).isZero();
    assertThat(pack.maxStepsPerRound()).isEqualTo(7);
    assertThat(pack.maxWinCapInCredits()).isEqualTo(500);

    VerificationReport report = ConfigTestSupport.baseReport();
    assertThat(report.mathModelId()).isEqualTo("classic-3reel");
    assertThat(report.mathVersion()).isEqualTo("1.0.0");
    assertThat(report.mathHash()).isEqualTo(ConfigTestSupport.CLASSIC_HASH);
    assertThat(report.exactRtpBps()).hasValue(9597.47314453125);
    assertThat(report.spinCount()).isEqualTo(10_000_000L);
    assertThat(report.shardCount()).isEqualTo(8);
    assertThat(report.status()).isEqualTo("PASSED");
  }

  @Test
  @DisplayName("Canonical hash ignores formatting-only edits of the same semantic pack")
  void formattingDoesNotChangeHash() {
    LoadedMathPack original = ConfigTestSupport.baseLoadedPack();
    String compact =
        ConfigTestSupport.fixtureString(ConfigTestSupport.PACK_SOURCE)
            .replace("\n", "")
            .replace("  ", "");
    LoadedMathPack parsed =
        MathPackLoader.parse(compact.getBytes(StandardCharsets.UTF_8), "reformatted.json");
    assertThat(parsed.mathHash()).isEqualTo(original.mathHash());
    assertThat(parsed.canonicalJson()).isEqualTo(original.canonicalJson());
  }

  @Test
  @DisplayName("Paytable scope is optional and defaults to PAYLINE")
  void optionalScopeDefaultsToPayline() {
    String json =
        ConfigTestSupport.fixtureString(ConfigTestSupport.PACK_SOURCE)
            .replace("\"scope\": \"PAYLINE\", ", "");
    LoadedMathPack loaded =
        MathPackLoader.parse(json.getBytes(StandardCharsets.UTF_8), "no-scope.json");
    assertThat(loaded.pack().paytable().get(0).scope()).isEqualTo(PaytableScope.PAYLINE);
  }

  @Test
  @DisplayName("weightedTables is optional and defaults to an empty list when omitted")
  void optionalWeightedTablesDefaultsEmpty() {
    String original = ConfigTestSupport.fixtureString(ConfigTestSupport.PACK_SOURCE);
    String without = original.replace("  \"weightedTables\": [],\n", "");
    assertThat(without).isNotEqualTo(original).doesNotContain("weightedTables");
    LoadedMathPack loaded =
        MathPackLoader.parse(without.getBytes(StandardCharsets.UTF_8), "no-weighted.json");
    assertThat(loaded.pack().weightedTables()).isEmpty();
    MathValidator.validateWithoutReport(
        ConfigTestSupport.baseDescriptor(),
        ConfigTestSupport.DESCRIPTOR_SOURCE,
        loaded,
        EffectiveLimits.adrDefaults());
  }

  @Test
  @DisplayName("Path loaders read valid artifacts and wrap IO failures")
  void pathLoaders(@TempDir Path tempDir) throws Exception {
    Path descriptorFile = tempDir.resolve("descriptor.json");
    Path packFile = tempDir.resolve("pack.json");
    Path reportFile = tempDir.resolve("report.json");
    Files.write(descriptorFile, ConfigTestSupport.fixture(ConfigTestSupport.DESCRIPTOR_SOURCE));
    Files.write(packFile, ConfigTestSupport.fixture(ConfigTestSupport.PACK_SOURCE));
    Files.write(reportFile, ConfigTestSupport.fixture(ConfigTestSupport.REPORT_SOURCE));

    assertThat(GameDescriptorLoader.load(descriptorFile).gameId()).isEqualTo("classic-3reel");
    assertThat(MathPackLoader.load(packFile).mathHash()).isEqualTo(ConfigTestSupport.CLASSIC_HASH);
    assertThat(VerificationReportLoader.load(reportFile).status()).isEqualTo("PASSED");

    Path missing = tempDir.resolve("missing.json");
    assertThatThrownBy(() -> GameDescriptorLoader.load(missing))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("unable to read file");
    assertThatThrownBy(() -> MathPackLoader.load(missing))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("unable to read file");
    assertThatThrownBy(() -> VerificationReportLoader.load(missing))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("unable to read file");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "pack-malformed.json",
        "pack-trailing-token.json",
        "pack-trailing-comma.json",
        "pack-duplicate-key.json",
        "pack-unknown-field.json",
        "pack-coercion-string-pay.json",
        "pack-coercion-float-pay.json",
        "pack-coercion-boolean-schema.json",
        "pack-symbol-unknown-role.json",
        "pack-paytable-unknown-scope.json",
        "pack-caps-missing.json",
        "pack-features-unsupported.json"
      })
  @DisplayName("Math Pack strict parsing rejects malformed, duplicate, unknown and coercion inputs")
  void rejectsBadPackSyntax(String fixture) {
    byte[] bytes = ConfigTestSupport.fixture("math-fixtures/negative/" + fixture);
    assertThatThrownBy(() -> MathPackLoader.parse(bytes, "slash/ice.json"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("slash/ice.json");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "descriptor-malformed.json",
        "descriptor-duplicate-key.json",
        "descriptor-unknown-field.json",
        "descriptor-coercion-string-coin.json",
        "descriptor-coercion-float-coin.json",
        "descriptor-coercion-boolean-padding.json"
      })
  @DisplayName(
      "Game Descriptor strict parsing rejects malformed, duplicate, unknown and coercion inputs")
  void rejectsBadDescriptorSyntax(String fixture) {
    byte[] bytes = ConfigTestSupport.fixture("math-fixtures/negative/" + fixture);
    assertThatThrownBy(() -> GameDescriptorLoader.parse(bytes, "games/bad.json"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("games/bad.json");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "report-missing-field.json",
        "report-unknown-field.json",
        "report-coercion-string-seed.json"
      })
  @DisplayName("Verification report strict parsing rejects missing/unknown/coercion fields")
  void rejectsBadReportSyntax(String fixture) {
    byte[] bytes = ConfigTestSupport.fixture("math-fixtures/negative/" + fixture);
    assertThatThrownBy(() -> VerificationReportLoader.parse(bytes, "report/bad.json"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("report/bad.json");
  }

  @Test
  @DisplayName("Root type errors identify file and field for all three loaders")
  void rejectsWrongRootTypes() {
    byte[] array = "[]".getBytes(StandardCharsets.UTF_8);
    assertThatThrownBy(() -> GameDescriptorLoader.parse(array, "d.json"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("must be a JSON object");
    assertThatThrownBy(() -> MathPackLoader.parse(array, "p.json"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("must be a JSON object");
    assertThatThrownBy(() -> VerificationReportLoader.parse(array, "r.json"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("must be a JSON object");
  }
}
