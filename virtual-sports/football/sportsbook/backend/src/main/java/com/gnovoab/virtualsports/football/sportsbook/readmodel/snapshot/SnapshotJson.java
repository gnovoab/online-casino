package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;

/** Strict bounded JSON mapper for Engine Snapshot API responses. */
public final class SnapshotJson {

  public static final int MAX_RESPONSE_BYTES = 1024 * 1024;

  private SnapshotJson() {}

  public static JsonMapper strictMapper() {
    JsonFactory factory =
        JsonFactory.builder()
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(12)
                    .maxStringLength(8192)
                    .maxNameLength(128)
                    .maxDocumentLength(MAX_RESPONSE_BYTES)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    return JsonMapper.builder(factory).build();
  }
}
