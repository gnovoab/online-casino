package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Fetches the casino JWKS document, honoring an optional ETag for conditional GET. */
@FunctionalInterface
public interface JwksFetcher {

  /**
   * Returns a fetched JWKS document, or empty when the endpoint is unavailable or malformed.
   *
   * @param etag last known ETag (nullable) to send as {@code If-None-Match}
   */
  Optional<FetchedJwks> fetch(@Nullable String etag);
}
