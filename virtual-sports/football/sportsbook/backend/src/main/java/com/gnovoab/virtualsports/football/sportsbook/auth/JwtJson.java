package com.gnovoab.virtualsports.football.sportsbook.auth;

import com.gnovoab.virtualsports.football.sportsbook.shared.StrictJson;
import tools.jackson.databind.json.JsonMapper;

/** Builds the strict duplicate-detecting JSON mapper used for JWT headers and claims. */
public final class JwtJson {

  private JwtJson() {}

  public static JsonMapper strictMapper() {
    return StrictJson.mapper(10, 2048, 256, 65536);
  }
}
