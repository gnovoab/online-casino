package com.gnovoab.casino.shared.security;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "casino.security.identity-hash")
public record IdentityHashProperties(@Nullable String pepper, boolean allowDevDefault) {}
