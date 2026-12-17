package com.gnovoab.virtualsports.football.sportsbook.auth;

import java.util.UUID;

/** Verified player principal; playerId comes only from the player JWT {@code sub}. */
public record AuthenticatedPlayer(UUID playerId) {}
