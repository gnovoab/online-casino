package com.gnovoab.casino.slot.auth;

import java.security.interfaces.RSAPublicKey;

/** Result of resolving a JWT {@code kid} against the cached casino JWKS. */
public sealed interface JwksKeyLookup
    permits JwksKeyLookup.Found, JwksKeyLookup.Unknown, JwksKeyLookup.Unavailable {

  record Found(RSAPublicKey publicKey) implements JwksKeyLookup {}

  record Unknown() implements JwksKeyLookup {}

  record Unavailable() implements JwksKeyLookup {}
}
