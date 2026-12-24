package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import com.gnovoab.virtualsports.football.sportsbook.shared.StrictJson;
import tools.jackson.databind.json.JsonMapper;

/** Strict bounded JSON mapper for Engine Snapshot API responses. */
public final class SnapshotJson {

  public static final int MAX_RESPONSE_BYTES = 1024 * 1024;

  private SnapshotJson() {}

  public static JsonMapper strictMapper() {
    return StrictJson.mapper(12, 8192, 128, MAX_RESPONSE_BYTES);
  }
}
