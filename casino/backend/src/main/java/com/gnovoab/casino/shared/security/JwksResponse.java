package com.gnovoab.casino.shared.security;

import java.util.List;

public record JwksResponse(List<RsaJwk> keys) {}
