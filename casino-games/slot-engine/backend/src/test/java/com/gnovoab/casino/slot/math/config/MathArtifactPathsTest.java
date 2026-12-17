package com.gnovoab.casino.slot.math.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@DisplayName("MathArtifactPaths — safe logical and filesystem path resolution")
class MathArtifactPathsTest {

  @Test
  @DisplayName("Builds safe logical paths and rejects traversal/separator segments")
  void logicalPaths() {
    assertThat(MathArtifactPaths.logicalPath("slots/math", "classic-3reel", "1.0.0.json"))
        .isEqualTo("slots/math/classic-3reel/1.0.0.json");
    for (String bad : new String[] {null, "", " ", ".", "..", "../evil", "a/b", "a\\b"}) {
      assertThatThrownBy(() -> MathArtifactPaths.logicalPath("slots/math", bad))
          .as("segment %s", bad)
          .isInstanceOf(MathValidationException.class)
          .hasMessageContaining("unsafe artifact path segment");
    }
  }

  @Test
  @DisplayName("Resolves within a filesystem root and rejects escaping paths")
  void resolveWithin(@TempDir Path tempDir) {
    Path resolved = MathArtifactPaths.resolveWithin(tempDir, "classic-3reel", "1.0.0.json");
    assertThat(resolved.toString()).startsWith(tempDir.toAbsolutePath().normalize().toString());
    assertThat(resolved.getFileName().toString()).isEqualTo("1.0.0.json");
    assertThatThrownBy(() -> MathArtifactPaths.resolveWithin(tempDir, "..", "escape.json"))
        .isInstanceOf(MathValidationException.class)
        .hasMessageContaining("unsafe artifact path segment");
  }
}
