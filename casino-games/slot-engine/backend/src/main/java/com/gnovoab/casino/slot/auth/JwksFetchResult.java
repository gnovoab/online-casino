package com.gnovoab.casino.slot.auth;

import java.security.interfaces.RSAPublicKey;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Typed outcome of one conditional JWKS HTTP fetch. */
public sealed interface JwksFetchResult
    permits JwksFetchResult.Found, JwksFetchResult.NotModified, JwksFetchResult.Failure {

  record Found(Map<String, RSAPublicKey> keys, @Nullable String etag, @Nullable Long maxAgeSeconds)
      implements JwksFetchResult {}

  record NotModified(@Nullable String etag, @Nullable Long maxAgeSeconds)
      implements JwksFetchResult {}

  record Failure() implements JwksFetchResult {
    public static final Failure INSTANCE = new Failure();
  }
}
