package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Result of fetching the casino JWKS document (200 with keys, or 304 not modified). */
public record FetchedJwks(
    Map<String, RSAPublicKey> keys,
    @Nullable String etag,
    @Nullable Duration maxAge,
    boolean notModified) {

  public FetchedJwks {
    keys = Map.copyOf(keys);
  }

  public static FetchedJwks notModifiedResponse() {
    return new FetchedJwks(Map.of(), null, null, true);
  }
}
