package com.gnovoab.casino.slot.round;

import com.gnovoab.casino.slot.shared.RateLimitSnapshot;
import org.jspecify.annotations.Nullable;

/** Controller-facing success outcome of POST /rounds with contract status/headers metadata. */
public record CreateRoundOutcome(
    RoundResponse round,
    int httpStatus,
    @Nullable Integer retryAfterSeconds,
    RateLimitSnapshot rateLimit) {}
