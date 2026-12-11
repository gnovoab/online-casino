package com.gnovoab.casino.shared.security;

import java.util.UUID;

public record AuthenticatedPlayer(UUID playerId, String username) {}
