package com.gnovoab.casino.slot.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.config.GameCatalog;
import com.gnovoab.casino.slot.math.config.MathArtifactResource;
import com.gnovoab.casino.slot.math.config.MathArtifactSource;
import com.gnovoab.casino.slot.math.config.MathCatalog;
import com.gnovoab.casino.slot.math.config.MathPackCatalog;
import com.gnovoab.casino.slot.math.config.MathValidationException;
import com.gnovoab.casino.slot.math.kernel.PaylineSlotEvaluator;
import com.gnovoab.casino.slot.math.kernel.SlotEvaluator;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

@DisplayName("Spring MathConfig startup validation integration")
class MathConfigStartupTest {

  private static final String DESCRIPTOR_PATH = "slots/games/classic-3reel.json";
  private static final String PACK_PATH = "slots/math/classic-3reel/1.0.0.json";
  private static final String REPORT_PATH = "slots/verification/classic-3reel/1.0.0.json";

  private static byte[] resource(String path) {
    try (var stream = MathConfigStartupTest.class.getClassLoader().getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("Missing resource " + path);
      }
      return stream.readAllBytes();
    } catch (java.io.IOException ex) {
      throw new IllegalStateException(ex);
    }
  }

  private static MathArtifactSource source(byte[] descriptor, byte[] pack, byte[] report) {
    return new MathArtifactSource() {
      @Override
      public List<MathArtifactResource> gameDescriptors() {
        return List.of(new MathArtifactResource(DESCRIPTOR_PATH, descriptor));
      }

      @Override
      public Optional<MathArtifactResource> mathPack(String mathModelId, String version) {
        return Optional.of(new MathArtifactResource(PACK_PATH, pack));
      }

      @Override
      public Optional<MathArtifactResource> verificationReport(String modelId, String version) {
        return Optional.of(new MathArtifactResource(REPORT_PATH, report));
      }
    };
  }

  @Test
  @DisplayName("Starts with real classpath artifacts and wires catalogs, RNG and evaluator beans")
  void defaultClasspathStartupLoadsCatalog() {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.register(MathConfig.class);
      context.refresh();
      MathCatalog catalog = context.getBean(MathCatalog.class);
      assertThat(catalog.games().find("classic-3reel")).isPresent();
      assertThat(context.getBean(GameCatalog.class).all()).containsKey("classic-3reel");
      assertThat(context.getBean(MathPackCatalog.class).all()).hasSize(1);
      assertThat(context.getBean(RngPort.class)).isNotNull();
      assertThat(context.getBean(SlotEvaluator.class)).isInstanceOf(PaylineSlotEvaluator.class);
    }
  }

  @Test
  @DisplayName("Invalid artifact replacement fails application startup with file+field error")
  void invalidArtifactAbortsStartup() {
    byte[] validDescriptor = resource(DESCRIPTOR_PATH);
    byte[] validPack = resource(PACK_PATH);
    byte[] validReport = resource(REPORT_PATH);
    byte[] badPack =
        new String(validPack, StandardCharsets.UTF_8)
            .replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1,\n  \"extraField\": true,")
            .getBytes(StandardCharsets.UTF_8);

    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  new AnnotationConfigApplicationContext()) {
                context.registerBean(
                    MathArtifactSource.class, () -> source(validDescriptor, badPack, validReport));
                context.register(MathConfig.class);
                context.refresh();
              }
            })
        .satisfies(ex ->
            assertThat(rootCause(ex))
                .isInstanceOf(MathValidationException.class)
                .hasMessageContaining(PACK_PATH)
                .hasMessageContaining("$.extraField"));
  }

  @Test
  @DisplayName("Missing committed verification report aborts startup")
  void missingReportAbortsStartup() {
    byte[] validDescriptor = resource(DESCRIPTOR_PATH);
    byte[] validPack = resource(PACK_PATH);
    MathArtifactSource missingReport =
        new MathArtifactSource() {
          @Override
          public List<MathArtifactResource> gameDescriptors() {
            return List.of(new MathArtifactResource(DESCRIPTOR_PATH, validDescriptor));
          }

          @Override
          public Optional<MathArtifactResource> mathPack(String mathModelId, String version) {
            return Optional.of(new MathArtifactResource(PACK_PATH, validPack));
          }

          @Override
          public Optional<MathArtifactResource> verificationReport(String modelId, String version) {
            return Optional.empty();
          }
        };
    assertThatThrownBy(
            () -> {
              try (AnnotationConfigApplicationContext context =
                  new AnnotationConfigApplicationContext()) {
                context.registerBean(MathArtifactSource.class, () -> missingReport);
                context.register(MathConfig.class);
                context.refresh();
              }
            })
        .satisfies(ex ->
            assertThat(rootCause(ex))
                .isInstanceOf(MathValidationException.class)
                .hasMessageContaining(REPORT_PATH)
                .hasMessageContaining("missing verification report"));
  }

  @Test
  @DisplayName("Effective ceiling properties are configured for slot.math and accepted")
  void validationPropertiesBeanUsesConfiguredTightCaps() {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.register(MathConfig.class);
      context.registerBean(
          MathArtifactSource.class,
          () ->
              new MathArtifactSource() {
                @Override
                public List<MathArtifactResource> gameDescriptors() {
                  return List.of(
                      new MathArtifactResource(DESCRIPTOR_PATH, resource(DESCRIPTOR_PATH)));
                }

                @Override
                public Optional<MathArtifactResource> mathPack(String id, String version) {
                  return Optional.of(new MathArtifactResource(PACK_PATH, resource(PACK_PATH)));
                }

                @Override
                public Optional<MathArtifactResource> verificationReport(
                    String id, String version) {
                  return Optional.of(new MathArtifactResource(REPORT_PATH, resource(REPORT_PATH)));
                }
              });
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(
              new MapPropertySource("test", Map.of("slot.math.max-wager-minor-units", "2500")));
      context.refresh();
      MathValidationProperties properties = context.getBean(MathValidationProperties.class);
      assertThat(properties.getMaxWagerMinorUnits()).isEqualTo(2500L);
      assertThat(properties.toEffectiveLimits().maxWagerAmountMinorUnits()).isEqualTo(2500L);
      assertThat(context.getBean(MathCatalog.class).games().find("classic-3reel")).isPresent();
    }
  }

  private static Throwable rootCause(Throwable throwable) {
    Throwable current = throwable;
    while (current.getCause() != null && current.getCause() != current) {
      current = current.getCause();
    }
    return current;
  }
}
