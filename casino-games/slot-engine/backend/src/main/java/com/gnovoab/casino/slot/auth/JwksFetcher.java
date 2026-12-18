package com.gnovoab.casino.slot.auth;

import org.jspecify.annotations.Nullable;

/** Fetches the casino JWKS document, sending If-None-Match when an ETag is cached. */
@FunctionalInterface
public interface JwksFetcher {

  JwksFetchResult fetch(@Nullable String etag);
}
