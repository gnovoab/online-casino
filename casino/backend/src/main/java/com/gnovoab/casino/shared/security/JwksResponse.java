package com.gnovoab.casino.shared.security;

import java.util.List;

/** RFC 7517 JWK Set response containing the active player access-token public key(s). */
public record JwksResponse(List<RsaJwk> keys) {}
