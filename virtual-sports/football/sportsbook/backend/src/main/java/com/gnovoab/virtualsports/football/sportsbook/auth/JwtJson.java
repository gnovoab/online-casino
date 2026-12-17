package com.gnovoab.virtualsports.football.sportsbook.auth;

import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;

/** Builds the strict duplicate-detecting JSON mapper used for JWT headers and claims. */
public final class JwtJson {

  private JwtJson() {}

  public static JsonMapper strictMapper() {
    JsonFactory factory =
        JsonFactory.builder()
            .streamReadConstraints(
                StreamReadConstraints.builder()
                    .maxNestingDepth(10)
                    .maxStringLength(2048)
                    .maxNameLength(256)
                    .maxDocumentLength(65536)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    return JsonMapper.builder(factory).build();
  }
}
