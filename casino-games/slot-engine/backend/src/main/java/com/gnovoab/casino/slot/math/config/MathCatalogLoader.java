package com.gnovoab.casino.slot.math.config;

import com.gnovoab.casino.slot.math.kernel.GameDescriptor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Loads and fully validates every descriptor, referenced pack, and committed report. */
public final class MathCatalogLoader {

  private MathCatalogLoader() {}

  public static MathCatalog load(MathArtifactSource source, EffectiveLimits limits) {
    List<MathArtifactResource> descriptorResources = new ArrayList<>(source.gameDescriptors());
    descriptorResources.sort(Comparator.comparing(MathArtifactResource::path));
    if (descriptorResources.isEmpty()) {
      throw new MathValidationException(
          "slots/games", "$", "no Game Descriptor artifacts were found");
    }

    Map<String, GameDescriptor> games = new HashMap<>();
    Map<MathPackKey, LoadedMathPack> packs = new HashMap<>();
    Map<MathPackKey, VerificationReport> reports = new HashMap<>();
    for (MathArtifactResource descriptorResource : descriptorResources) {
      String descriptorPath = descriptorResource.path();
      GameDescriptor descriptor =
          GameDescriptorLoader.parse(descriptorResource.bytes(), descriptorPath);
      // Validate descriptor identifiers/formats before using them to resolve artifact paths.
      MathValidator.validateDescriptorBasics(descriptor, descriptorPath);
      String expectedDescriptorPath =
          MathArtifactPaths.logicalPath("slots/games", descriptor.gameId() + ".json");
      if (!expectedDescriptorPath.equals(descriptorPath)) {
        throw new MathValidationException(
            descriptorPath,
            "$.gameId",
            "gameId '"
                + descriptor.gameId()
                + "' must match descriptor filename '"
                + expectedDescriptorPath
                + "'");
      }
      if (games.put(descriptor.gameId(), descriptor) != null) {
        throw new MathValidationException(
            descriptorPath, "$.gameId", "duplicate gameId '" + descriptor.gameId() + "'");
      }
      String mathModelId = descriptor.mathModelRef().mathModelId();
      String version = descriptor.mathModelRef().activeVersion();
      String packPath = MathArtifactPaths.logicalPath("slots/math", mathModelId, version + ".json");
      MathArtifactResource packResource =
          source
              .mathPack(mathModelId, version)
              .orElseThrow(() ->
                  new MathValidationException(
                      packPath,
                      "$",
                      "missing Math Pack referenced by descriptor " + descriptorPath));
      LoadedMathPack loadedPack = MathPackLoader.parse(packResource.bytes(), packPath);
      String reportPath =
          MathArtifactPaths.logicalPath("slots/verification", mathModelId, version + ".json");
      MathArtifactResource reportResource =
          source
              .verificationReport(mathModelId, version)
              .orElseThrow(() ->
                  new MathValidationException(
                      reportPath, "$", "missing verification report for Math Pack " + packPath));
      VerificationReport report =
          VerificationReportLoader.parse(reportResource.bytes(), reportPath);
      MathValidator.validateFull(
          descriptor, descriptorPath, loadedPack, report, reportPath, limits);
      packs.put(new MathPackKey(mathModelId, version), loadedPack);
      reports.put(new MathPackKey(mathModelId, version), report);
    }
    return new MathCatalog(new GameCatalog(games), new MathPackCatalog(packs), reports);
  }
}
