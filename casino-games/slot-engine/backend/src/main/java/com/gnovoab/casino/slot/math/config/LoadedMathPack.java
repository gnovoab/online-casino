package com.gnovoab.casino.slot.math.config;

import com.gnovoab.casino.slot.math.kernel.MathPack;

/** Parsed Math Pack plus its canonical JSON serialization and SHA-256 certification hash. */
public record LoadedMathPack(
    MathPack pack, String mathHash, String canonicalJson, String sourceName) {}
