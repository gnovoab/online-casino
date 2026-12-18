package com.gnovoab.casino.slot.shared;

/** Bounded per-player fixed-window rate-limit result for contract headers. */
public record RateLimitSnapshot(int limit, int remaining, int resetSeconds) {}
