package com.gnovoab.virtualsports.football.sportsbook.auth;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Verified claims extracted from a player JWT (no raw token retained). */
public record PlayerJwtClaims(UUID playerId, @Nullable String jti) {}
