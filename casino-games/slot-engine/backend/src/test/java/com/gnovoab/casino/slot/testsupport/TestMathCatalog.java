package com.gnovoab.casino.slot.testsupport;

import com.gnovoab.casino.slot.math.config.EffectiveLimits;
import com.gnovoab.casino.slot.math.config.MathArtifactResource;
import com.gnovoab.casino.slot.math.config.MathArtifactSource;
import com.gnovoab.casino.slot.math.config.MathCatalog;
import com.gnovoab.casino.slot.math.config.MathCatalogLoader;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;

/** Loads the committed classic-3reel artifacts into a real validated catalog for unit tests. */
public final class TestMathCatalog {

  public static final String GAME_ID = "classic-3reel";

  private static final MathCatalog CATALOG =
      MathCatalogLoader.load(new ClasspathSource(), EffectiveLimits.adrDefaults());

  private TestMathCatalog() {}

  public static MathCatalog catalog() {
    return CATALOG;
  }

  private static final class ClasspathSource implements MathArtifactSource {

    private static byte[] read(String path) {
      try (InputStream stream = TestMathCatalog.class.getClassLoader().getResourceAsStream(path)) {
        if (stream == null) {
          throw new IllegalStateException("Missing test classpath resource " + path);
        }
        return stream.readAllBytes();
      } catch (IOException ex) {
        throw new IllegalStateException("Unable to read " + path, ex);
      }
    }

    @Override
    public List<MathArtifactResource> gameDescriptors() {
      return List.of(
          new MathArtifactResource(
              "slots/games/classic-3reel.json", read("slots/games/classic-3reel.json")));
    }

    @Override
    public Optional<MathArtifactResource> mathPack(String mathModelId, String version) {
      String path = "slots/math/" + mathModelId + "/" + version + ".json";
      return Optional.of(new MathArtifactResource(path, read(path)));
    }

    @Override
    public Optional<MathArtifactResource> verificationReport(String mathModelId, String version) {
      String path = "slots/verification/" + mathModelId + "/" + version + ".json";
      return Optional.of(new MathArtifactResource(path, read(path)));
    }
  }
}
