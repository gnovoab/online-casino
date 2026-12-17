package com.gnovoab.casino.slot.math.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("MathValidator — fail-fast gates 1–8 & negative fixtures")
class MathValidatorFixtureTest {

  private static final EffectiveLimits LIMITS = EffectiveLimits.adrDefaults();

  @Test
  @DisplayName("Valid classic-3reel artifacts pass all gates 1–8")
  void validClassicArtifactsPass() {
    MathValidator.validateFull(
        ConfigTestSupport.baseDescriptor(),
        ConfigTestSupport.DESCRIPTOR_SOURCE,
        ConfigTestSupport.baseLoadedPack(),
        ConfigTestSupport.baseReport(),
        ConfigTestSupport.REPORT_SOURCE,
        LIMITS);
  }

  @Test
  @DisplayName(
      "AC-MATH-1: descriptor presentation/bet edit keeps mathHash and RNG evaluation stable")
  void descriptorEditDoesNotAffectMathHash() {
    LoadedMathPack loaded = ConfigTestSupport.baseLoadedPack();
    String originalHash = loaded.mathHash();
    String edited =
        ConfigTestSupport.fixtureString(ConfigTestSupport.DESCRIPTOR_SOURCE)
            .replace("\"stripPreviewPadding\": 1", "\"stripPreviewPadding\": 2")
            .replace("\"defaultCoinValueMinorUnits\": 20", "\"defaultCoinValueMinorUnits\": 50");
    GameDescriptor descriptor =
        GameDescriptorLoader.parse(edited.getBytes(StandardCharsets.UTF_8), "edited.json");
    MathValidator.validateFull(
        descriptor,
        "edited.json",
        loaded,
        ConfigTestSupport.baseReport(),
        ConfigTestSupport.REPORT_SOURCE,
        LIMITS);
    assertThat(descriptor.presentation().stripPreviewPadding()).isEqualTo(2);
    assertThat(descriptor.betting().defaultCoinValueMinorUnits()).isEqualTo(50L);
    assertThat(loaded.mathHash()).isEqualTo(originalHash);
  }

  @Test
  @DisplayName("Every committed negative fixture is rejected with a file and field error")
  void allNegativeFixturesFailFast() throws Exception {
    Path root = negativeFixtureDirectory();
    List<Path> files;
    try (Stream<Path> walk = Files.walk(root)) {
      files =
          walk.filter(Files::isRegularFile)
              .filter(p -> p.toString().endsWith(".json"))
              .sorted()
              .toList();
    }
    assertThat(files).isNotEmpty();
    List<String> unexpected = new ArrayList<>();
    for (Path file : files) {
      String relative = root.relativize(file).toString();
      try {
        validateFixture(file, relative);
        unexpected.add(relative + " was accepted");
      } catch (MathValidationException expected) {
        if (expected.source() == null
            || expected.source().isBlank()
            || expected.field() == null
            || expected.field().isBlank()) {
          unexpected.add(relative + " missing source/field: " + expected.getMessage());
        }
      } catch (RuntimeException other) {
        unexpected.add(relative + " threw non-validation error: " + other);
      }
    }
    assertThat(unexpected).isEmpty();
  }

  private static void validateFixture(Path file, String relative) {
    String name = file.getFileName().toString();
    if (relative.startsWith("overflow-")) {
      Path dir = java.util.Objects.requireNonNull(file.getParent());
      GameDescriptor descriptor =
          GameDescriptorLoader.parse(
              read(dir.resolve("descriptor.json")), "slots/games/classic-3reel.json");
      LoadedMathPack loaded =
          MathPackLoader.parse(
              read(dir.resolve("pack.json")), "slots/math/classic-3reel/1.0.0.json");
      MathValidator.validateWithoutReport(
          descriptor, "slots/games/classic-3reel.json", loaded, LIMITS);
    } else if (name.startsWith("report-")) {
      VerificationReport report = VerificationReportLoader.parse(read(file), relative);
      MathValidator.validateFull(
          ConfigTestSupport.baseDescriptor(),
          ConfigTestSupport.DESCRIPTOR_SOURCE,
          ConfigTestSupport.baseLoadedPack(),
          report,
          relative,
          LIMITS);
    } else if (name.startsWith("descriptor-")) {
      GameDescriptor descriptor = GameDescriptorLoader.parse(read(file), relative);
      MathValidator.validateWithoutReport(
          descriptor, relative, ConfigTestSupport.baseLoadedPack(), LIMITS);
    } else {
      LoadedMathPack loaded = MathPackLoader.parse(read(file), relative);
      MathValidator.validateWithoutReport(
          ConfigTestSupport.baseDescriptor(), ConfigTestSupport.DESCRIPTOR_SOURCE, loaded, LIMITS);
    }
  }

  private static byte[] read(Path file) {
    try {
      return Files.readAllBytes(file);
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  private static Path negativeFixtureDirectory() throws URISyntaxException {
    URL url = MathValidatorFixtureTest.class.getClassLoader().getResource("math-fixtures/negative");
    assertThat(url).isNotNull();
    return Path.of(url.toURI());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "pack-symbol-lowercase.json",
        "pack-symbol-non-ascii.json",
        "pack-symbol-whitespace.json",
        "pack-symbol-duplicate-id.json",
        "pack-symbol-empty.json",
        "pack-symbol-blank-label.json",
        "pack-paytable-unknown-symbol.json",
        "pack-paytable-duplicate-key.json",
        "pack-paytable-scope-regular-scatter.json",
        "pack-paytable-scope-scatter-payline.json",
        "pack-paytable-matchcount-zero.json",
        "pack-paytable-matchcount-high.json",
        "pack-paytable-pay-zero.json",
        "pack-paytable-empty.json",
        "pack-reel-count-mismatch.json",
        "pack-reel-strip-short.json",
        "pack-reel-unknown-symbol.json",
        "pack-payline-short.json",
        "pack-payline-out-of-bounds.json",
        "pack-payline-negative-row.json",
        "pack-payline-duplicate-id.json",
        "pack-payline-duplicate-path.json",
        "pack-paylines-empty.json",
        "pack-board-empty.json",
        "pack-board-height-zero.json",
        "pack-reelsets-empty.json",
        "pack-reelset-mode-unsupported.json",
        "pack-reelset-duplicate-id.json",
        "pack-weighted-zero-weight.json",
        "pack-weighted-negative-weight.json",
        "pack-weighted-ceiling-field.json",
        "pack-weighted-unknown-symbol.json",
        "pack-weighted-overflow.json",
        "pack-weighted-total-int.json",
        "pack-weighted-empty-entries.json",
        "pack-weighted-duplicate-table.json",
        "pack-features-unsupported.json",
        "pack-caps-missing.json",
        "pack-caps-steps-zero.json",
        "pack-caps-steps-inconsistent.json",
        "pack-caps-win-cap-zero.json",
        "pack-caps-feature-negative.json",
        "pack-caps-feature-nonzero.json",
        "pack-caps-respin-negative.json",
        "pack-cap-exceeds-multiplier.json"
      })
  @DisplayName("Structural/scope/weight/cap negative fixtures are rejected by validation")
  void packValidationNegatives(String fixture) {
    String source = "slots/math/classic-3reel/1.0.0.json";
    assertThatThrownBy(
            () -> {
              LoadedMathPack loaded =
                  MathPackLoader.parse(
                      ConfigTestSupport.fixture("math-fixtures/negative/" + fixture), source);
              MathValidator.validateWithoutReport(
                  ConfigTestSupport.baseDescriptor(),
                  ConfigTestSupport.DESCRIPTOR_SOURCE,
                  loaded,
                  LIMITS);
            })
        .isInstanceOf(MathValidationException.class)
        .satisfies(ex -> {
          MathValidationException validation = (MathValidationException) ex;
          assertThat(validation.source()).isNotBlank();
          assertThat(validation.field()).startsWith("$");
        });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "descriptor-coins-not-ascending.json",
        "descriptor-coin-zero.json",
        "descriptor-default-not-allowed.json",
        "descriptor-empty-coins.json",
        "descriptor-max-multiplier-zero.json",
        "descriptor-max-bet-exceeds.json",
        "descriptor-max-payout-exceeds.json",
        "descriptor-trademark.json",
        "descriptor-bad-game-id.json",
        "descriptor-bad-semver.json"
      })
  @DisplayName("Descriptor betting/ceiling/provenance negative fixtures are rejected")
  void descriptorValidationNegatives(String fixture) {
    assertThatThrownBy(
            () -> {
              GameDescriptor descriptor =
                  GameDescriptorLoader.parse(
                      ConfigTestSupport.fixture("math-fixtures/negative/" + fixture), fixture);
              MathValidator.validateWithoutReport(
                  descriptor, fixture, ConfigTestSupport.baseLoadedPack(), LIMITS);
            })
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining(fixture);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "pack-provenance-empty-urls.json",
        "pack-provenance-blank-license.json",
        "pack-provenance-trademark.json",
        "pack-schema-version-unsupported.json",
        "pack-mechanic-unsupported.json",
        "pack-target-rtp-invalid.json",
        "pack-evaluation-mode-unsupported.json",
        "pack-cost-zero.json"
      })
  @DisplayName("Header and provenance/trademark negative fixtures are rejected")
  void packProvenanceAndHeaderNegatives(String fixture) {
    assertThatThrownBy(
            () -> {
              LoadedMathPack loaded =
                  MathPackLoader.parse(
                      ConfigTestSupport.fixture("math-fixtures/negative/" + fixture),
                      "slots/math/classic-3reel/1.0.0.json");
              MathValidator.validateWithoutReport(
                  ConfigTestSupport.baseDescriptor(),
                  ConfigTestSupport.DESCRIPTOR_SOURCE,
                  loaded,
                  LIMITS);
            })
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("slots/math/classic-3reel/1.0.0.json");
  }

  @Test
  @DisplayName("Overflow negative fixtures report the offending artifact and field")
  void overflowFixturesReportField() {
    for (String name : List.of("overflow-paytable", "overflow-sum")) {
      Path dir = Path.of("src/test/resources/math-fixtures/negative", name);
      assertThatThrownBy(
              () -> {
                GameDescriptor descriptor =
                    GameDescriptorLoader.parse(
                        Files.readAllBytes(dir.resolve("descriptor.json")),
                        "slots/games/classic-3reel.json");
                LoadedMathPack loaded =
                    MathPackLoader.parse(
                        read(dir.resolve("pack.json")), "slots/math/classic-3reel/1.0.0.json");
                MathValidator.validateWithoutReport(
                    descriptor, "slots/games/classic-3reel.json", loaded, LIMITS);
              })
          .isInstanceOf(MathValidationException.class)
          .hasMessageContaining("overflows 64-bit");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "report-status-failed.json",
        "report-hash-mismatch.json",
        "report-model-mismatch.json",
        "report-spins-too-low.json",
        "report-observed-outside-ci.json",
        "report-exact-outside-tolerance.json",
        "report-exact-outside-ci.json",
        "report-stddev-negative.json",
        "report-hitfreq-invalid.json",
        "report-maxwin-cap-exceeded.json",
        "report-ci-reversed.json",
        "report-shard-zero.json",
        "report-mode-blank.json"
      })
  @DisplayName("Report parity and threshold negative fixtures fail gate 8")
  void reportValidationNegatives(String fixture) {
    assertThatThrownBy(
            () -> {
              VerificationReport report =
                  VerificationReportLoader.parse(
                      ConfigTestSupport.fixture("math-fixtures/negative/" + fixture), fixture);
              MathValidator.validateFull(
                  ConfigTestSupport.baseDescriptor(),
                  ConfigTestSupport.DESCRIPTOR_SOURCE,
                  ConfigTestSupport.baseLoadedPack(),
                  report,
                  fixture,
                  LIMITS);
            })
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining(fixture);
  }

  @Test
  @DisplayName("Gate 8 exact-proof metadata, mode, observed range and CI consistency are enforced")
  void reportExactProofAndCicChecks() {
    for (String[] pair :
        new String[][] {
          {"report-missing-exact-rtp.json", "$.exactRtpBps"},
          {"report-mode-wrong.json", "$.verificationMode"},
          {"report-observed-zero.json", "$.observedRtp"},
          {"report-observed-negative.json", "$.observedRtp"},
          {"report-ci-overly-wide.json", "$.ci95Low"},
          {"report-ci-inconsistent-stddev.json", "$.ci95Low"},
          {"report-ci-midpoint-inconsistent.json", "$.observedRtp"}
        }) {
      VerificationReport report =
          VerificationReportLoader.parse(
              ConfigTestSupport.fixture("math-fixtures/negative/" + pair[0]), pair[0]);
      MathValidationException ex =
          org.assertj.core.api.Assertions.catchThrowableOfType(
              () ->
                  MathValidator.validateFull(
                      ConfigTestSupport.baseDescriptor(),
                      ConfigTestSupport.DESCRIPTOR_SOURCE,
                      ConfigTestSupport.baseLoadedPack(),
                      report,
                      pair[0],
                      LIMITS),
              MathValidationException.class);
      assertThat(ex).as(pair[0]).isNotNull();
      assertThat(ex.field()).as(pair[0]).isEqualTo(pair[1]);
    }
  }

  @Test
  @DisplayName("Trademark hygiene applies to every descriptor and pack text field class")
  void trademarkFieldClasses() {
    for (String[] pair :
        new String[][] {
          {"descriptor-trademark-game-id.json", "$.gameId"},
          {"descriptor-trademark-model-id.json", "$.mathModelRef.mathModelId"},
          {"descriptor-trademark-theme-key.json", "$.presentation.themeKey"},
          {"pack-trademark-payline-id.json", "$.evaluation.paylines[0].id"},
          {"pack-trademark-reelset-id.json", "$.reelSets[0].reelSetId"},
          {"pack-trademark-weighted-table-id.json", "$.weightedTables[0].tableId"},
          {"pack-trademark-symbol-label.json", "$.symbols[0].label"},
          {"pack-trademark-mechanic-type.json", "$.mechanicType"},
          {"pack-trademark-provenance-url.json", "$.provenance.referenceUrls[0]"}
        }) {
      String fixture = pair[0];
      byte[] bytes = ConfigTestSupport.fixture("math-fixtures/negative/" + fixture);
      MathValidationException ex =
          org.assertj.core.api.Assertions.catchThrowableOfType(
              () -> {
                if (fixture.startsWith("descriptor-")) {
                  GameDescriptor descriptor = GameDescriptorLoader.parse(bytes, fixture);
                  MathValidator.validateWithoutReport(
                      descriptor, fixture, ConfigTestSupport.baseLoadedPack(), LIMITS);
                } else {
                  LoadedMathPack loaded = MathPackLoader.parse(bytes, fixture);
                  MathValidator.validateWithoutReport(
                      ConfigTestSupport.baseDescriptor(),
                      ConfigTestSupport.DESCRIPTOR_SOURCE,
                      loaded,
                      LIMITS);
                }
              },
              MathValidationException.class);
      assertThat(ex).as(fixture).isNotNull();
      assertThat(ex.field()).as(fixture).isEqualTo(pair[1]);
      assertThat(ex.getMessage()).as(fixture).contains("prohibited trademark term");
    }
  }

  @Test
  @DisplayName("Tighter effective ceilings reject bindings that exceed per-service caps")
  void tighterEffectiveLimitsReject() {
    LoadedMathPack loaded = ConfigTestSupport.baseLoadedPack();
    GameDescriptor descriptor = ConfigTestSupport.baseDescriptor();
    EffectiveLimits tightWager = new EffectiveLimits(2_400L, 100_000_000L);
    assertThatThrownBy(() ->
            MathValidator.validateWithoutReport(
                descriptor, ConfigTestSupport.DESCRIPTOR_SOURCE, loaded, tightWager))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("effectiveMaxWagerAmount");
    EffectiveLimits tightPayout = new EffectiveLimits(2_500L, 249_999L);
    assertThatThrownBy(() ->
            MathValidator.validateWithoutReport(
                descriptor, ConfigTestSupport.DESCRIPTOR_SOURCE, loaded, tightPayout))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("effectiveMaxPayoutAmount");
  }

  @Test
  @DisplayName("EffectiveLimits enforces ADR-006 global bounds")
  void effectiveLimitsBounds() {
    assertThat(EffectiveLimits.adrDefaults().maxWagerAmountMinorUnits()).isEqualTo(1_000_000L);
    assertThat(EffectiveLimits.adrDefaults().maxPayoutAmountMinorUnits()).isEqualTo(100_000_000L);
    assertThatThrownBy(() -> new EffectiveLimits(0L, 100L))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new EffectiveLimits(1_000_001L, 100_000_000L))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new EffectiveLimits(100L, 99L))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new EffectiveLimits(100L, 100_000_001L))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("Trademark policy is case-insensitive and rejects denylisted mechanic names")
  void trademarkPolicy() {
    TrademarkPolicy.check("f.json", "$.x", "Original fruit slot", "label");
    assertThatThrownBy(
            () -> TrademarkPolicy.check("f.json", "$.license", "MEGAWAYS inspired", "license"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("megaways");
    assertThatThrownBy(() -> TrademarkPolicy.check("f.json", "$.x", "Hold And Win bonus", "label"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("hold and win");
  }

  @Test
  @DisplayName("Validation feedback identifies source file and field path")
  void failureIdentifiesFileAndField() {
    byte[] bytes = ConfigTestSupport.fixture("math-fixtures/negative/pack-unknown-field.json");
    assertThatThrownBy(
            () -> {
              LoadedMathPack loaded = MathPackLoader.parse(bytes, "some/pack.json");
              MathValidator.validateWithoutReport(
                  ConfigTestSupport.baseDescriptor(),
                  ConfigTestSupport.DESCRIPTOR_SOURCE,
                  loaded,
                  LIMITS);
            })
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("some/pack.json")
        .hasMessageContaining("$.extraField");
  }
}
