package com.gnovoab.casino.slot.math.config;

import java.util.OptionalDouble;

/** Committed checksummed math verification report (architecture §11.5, ADR-SL-12). */
public record VerificationReport(
    String mathModelId,
    String mathVersion,
    String mathHash,
    String verificationMode,
    long seed,
    long spinCount,
    int shardCount,
    OptionalDouble exactRtpBps,
    double observedRtp,
    double stdDev,
    double hitFreq,
    long maxObservedWinCredits,
    double ci95Low,
    double ci95High,
    String status) {}
