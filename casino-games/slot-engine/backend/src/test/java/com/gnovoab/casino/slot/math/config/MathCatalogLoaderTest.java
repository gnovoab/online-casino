package com.gnovoab.casino.slot.math.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("MathCatalogLoader & catalogs — classpath artifact assembly and fail-fast errors")
class MathCatalogLoaderTest {

  private static final String DESCRIPTOR_PATH = "slots/games/classic-3reel.json";
  private static final String PACK_PATH = "slots/math/classic-3reel/1.0.0.json";
  private static final String REPORT_PATH = "slots/verification/classic-3reel/1.0.0.json";

  private static final class MemorySource implements MathArtifactSource {
    private final List<MathArtifactResource> descriptors;
    private final Optional<MathArtifactResource> pack;
    private final Optional<MathArtifactResource> report;

    private MemorySource(
        List<MathArtifactResource> descriptors,
        Optional<MathArtifactResource> pack,
        Optional<MathArtifactResource> report) {
      this.descriptors = descriptors;
      this.pack = pack;
      this.report = report;
    }

    @Override
    public List<MathArtifactResource> gameDescriptors() {
      return descriptors;
    }

    @Override
    public Optional<MathArtifactResource> mathPack(String mathModelId, String version) {
      return pack;
    }

    @Override
    public Optional<MathArtifactResource> verificationReport(String mathModelId, String version) {
      return report;
    }
  }

  private static MathArtifactResource descriptor() {
    return new MathArtifactResource(DESCRIPTOR_PATH, ConfigTestSupport.fixture(DESCRIPTOR_PATH));
  }

  private static MathArtifactResource pack() {
    return new MathArtifactResource(PACK_PATH, ConfigTestSupport.fixture(PACK_PATH));
  }

  private static MathArtifactResource report() {
    return new MathArtifactResource(REPORT_PATH, ConfigTestSupport.fixture(REPORT_PATH));
  }

  private static MathCatalog load(
      List<MathArtifactResource> descriptors,
      MathArtifactResource pack,
      MathArtifactResource report) {
    return loadOptional(descriptors, Optional.of(pack), Optional.of(report));
  }

  private static MathCatalog loadOptional(
      List<MathArtifactResource> descriptors,
      Optional<MathArtifactResource> pack,
      Optional<MathArtifactResource> report) {
    return MathCatalogLoader.load(
        new MemorySource(descriptors, pack, report), EffectiveLimits.adrDefaults());
  }

  @Test
  @DisplayName("Loads valid artifacts into indexed GameCatalog, MathPackCatalog and reports")
  void loadsValidCatalog() {
    MathCatalog catalog = load(List.of(descriptor()), pack(), report());
    assertThat(catalog.games().find("classic-3reel")).isPresent();
    assertThat(catalog.games().find("missing")).isEmpty();
    assertThat(catalog.games().all()).containsOnlyKeys("classic-3reel");
    assertThat(catalog.packs().find("classic-3reel", "1.0.0"))
        .get()
        .extracting(LoadedMathPack::mathHash)
        .isEqualTo(ConfigTestSupport.CLASSIC_HASH);
    assertThat(catalog.packs().find("classic-3reel", "2.0.0")).isEmpty();
    assertThat(catalog.packs().all()).hasSize(1);
    assertThat(catalog.reports()).hasSize(1);
  }

  @Test
  @DisplayName("Fails fast when no descriptors, pack, or report are present")
  void missingArtifactsFail() {
    assertThatThrownBy(() -> load(List.of(), pack(), report()))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("slots/games");
    assertThatThrownBy(
            () -> loadOptional(List.of(descriptor()), Optional.empty(), Optional.of(report())))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining(PACK_PATH)
        .hasMessageContaining("missing Math Pack");
    assertThatThrownBy(
            () -> loadOptional(List.of(descriptor()), Optional.of(pack()), Optional.empty()))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining(REPORT_PATH)
        .hasMessageContaining("missing verification report");
  }

  @Test
  @DisplayName("Enforces descriptor filename/gameId match and unique gameIds")
  void descriptorPathAndDuplicateRules() {
    MathArtifactResource wrongPath =
        new MathArtifactResource(
            "slots/games/other.json", ConfigTestSupport.fixture(DESCRIPTOR_PATH));
    assertThatThrownBy(() -> load(List.of(wrongPath), pack(), report()))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("slots/games/other.json")
        .hasMessageContaining("$.gameId");
    assertThatThrownBy(() -> load(List.of(descriptor(), descriptor()), pack(), report()))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("duplicate gameId");
  }

  @Test
  @DisplayName("Malformed pack/report payloads inside catalog loading identify their logical path")
  void badNestedArtifactsFailWithLogicalPath() {
    MathArtifactResource badPack =
        new MathArtifactResource(
            PACK_PATH, "{\"schemaVersion\":1}".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> load(List.of(descriptor()), badPack, report()))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining(PACK_PATH);
    MathArtifactResource badReport =
        new MathArtifactResource(
            REPORT_PATH, "{\"status\":\"PASSED\"}".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> load(List.of(descriptor()), pack(), badReport))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining(REPORT_PATH);
  }

  @Test
  @DisplayName("Traversal descriptor identifiers fail validation before any source lookup")
  void traversalDescriptorRejectedBeforeLookup() {
    String badDescriptor =
        new String(ConfigTestSupport.fixture(DESCRIPTOR_PATH), StandardCharsets.UTF_8)
            .replace("\"mathModelId\": \"classic-3reel\"", "\"mathModelId\": \"../evil\"");
    MathArtifactResource badResource =
        new MathArtifactResource(DESCRIPTOR_PATH, badDescriptor.getBytes(StandardCharsets.UTF_8));
    MathArtifactSource hostileSource =
        new MathArtifactSource() {
          @Override
          public List<MathArtifactResource> gameDescriptors() {
            return List.of(badResource);
          }

          @Override
          public Optional<MathArtifactResource> mathPack(String mathModelId, String version) {
            throw new AssertionError(
                "mathPack lookup must not happen before descriptor validation");
          }

          @Override
          public Optional<MathArtifactResource> verificationReport(String modelId, String version) {
            throw new AssertionError(
                "verificationReport lookup must not happen before descriptor validation");
          }
        };
    assertThatThrownBy(() -> MathCatalogLoader.load(hostileSource, EffectiveLimits.adrDefaults()))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("$.mathModelRef.mathModelId");
  }

  @Test
  @DisplayName("Resource copies are defensive and records expose all values")
  void resourceDefensiveCopies() {
    byte[] original = {1, 64};
    MathArtifactResource resource = new MathArtifactResource("p", original);
    original[0] = 2;
    byte[] first = resource.bytes();
    first[0] = 3;
    assertThat(resource.bytes()[0]).isEqualTo((byte) 1);
    assertThat(resource.path()).isEqualTo("p");
    MathPackKey key = new MathPackKey("classic-3reel", "1.0.0");
    assertThat(key).isEqualTo(new MathPackKey("classic-3reel", "1.0.0"));
  }
}
