package com.gnovoab.casino.slot.round;

import java.time.Duration;

/** Bounded saga lease/grace/retry timings (tunable deployment config, not wire contract). */
public record RoundSettings(
    Duration syncWagerGrace,
    Duration syncPayoutGrace,
    Duration initialWagerBackoff,
    int pollRetryAfterSeconds) {}
