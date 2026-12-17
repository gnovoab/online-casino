package com.gnovoab.casino.slot.math.config;

import java.util.List;
import java.util.Optional;

/** Supplies Game Descriptor, Math Pack, and verification report artifacts for validation. */
public interface MathArtifactSource {

  List<MathArtifactResource> gameDescriptors();

  Optional<MathArtifactResource> mathPack(String mathModelId, String version);

  Optional<MathArtifactResource> verificationReport(String mathModelId, String version);
}
