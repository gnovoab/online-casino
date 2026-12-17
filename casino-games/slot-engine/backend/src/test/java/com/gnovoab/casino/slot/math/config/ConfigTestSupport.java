package com.gnovoab.casino.slot.math.config;

import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

final class ConfigTestSupport {

  static final String DESCRIPTOR_SOURCE = "slots/games/classic-3reel.json";
  static final String PACK_SOURCE = "slots/math/classic-3reel/1.0.0.json";
  static final String REPORT_SOURCE = "slots/verification/classic-3reel/1.0.0.json";
  static final String CLASSIC_HASH =
      "16db0ba7ef4e7666d27c2a448b9c403060bff86400f23c112220d2e876931d58";

  private ConfigTestSupport() {}

  static byte[] fixture(String path) {
    try (InputStream stream = ConfigTestSupport.class.getClassLoader().getResourceAsStream(path)) {
      if (stream == null) {
        throw new IllegalStateException("Missing test resource: " + path);
      }
      return stream.readAllBytes();
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  static String fixtureString(String path) {
    return new String(fixture(path), StandardCharsets.UTF_8);
  }

  static GameDescriptor baseDescriptor() {
    return GameDescriptorLoader.parse(fixture(DESCRIPTOR_SOURCE), DESCRIPTOR_SOURCE);
  }

  static LoadedMathPack baseLoadedPack() {
    return MathPackLoader.parse(fixture(PACK_SOURCE), PACK_SOURCE);
  }

  static VerificationReport baseReport() {
    return VerificationReportLoader.parse(fixture(REPORT_SOURCE), REPORT_SOURCE);
  }
}
