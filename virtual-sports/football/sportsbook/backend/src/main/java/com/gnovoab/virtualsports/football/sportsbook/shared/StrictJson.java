package com.gnovoab.virtualsports.football.sportsbook.shared;

import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;

/** Shared bounded Jackson mapper factory (depth, string, name, document limits + duplicates). */
public final class StrictJson {

  private StrictJson() {}

  public static JsonMapper mapper(
      int maxNestingDepth, int maxStringLength, int maxNameLength, int maxDocumentLength) {
    JsonFactory factory =
        JsonFactory.builder()
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(maxNestingDepth)
                    .maxStringLength(maxStringLength)
                    .maxNameLength(maxNameLength)
                    .maxDocumentLength(maxDocumentLength)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    return JsonMapper.builder(factory).build();
  }
}
