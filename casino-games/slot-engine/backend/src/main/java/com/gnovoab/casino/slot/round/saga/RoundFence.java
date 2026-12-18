package com.gnovoab.casino.slot.round.saga;

import com.gnovoab.casino.slot.round.RoundStatus;
import java.util.UUID;

/**
 * Fencing context for one guarded round transition: the expected persisted status and the caller's
 * current {@code lease_token} (ADR-SL-02/05, §8.3).
 */
public record RoundFence(UUID roundId, RoundStatus expectedStatus, UUID leaseToken) {}
