package com.gnovoab.casino.slot.auth;

import java.util.UUID;

/** Verified player identity extracted solely from the player JWT {@code sub}. */
public record PlayerPrincipal(UUID playerId) {}
