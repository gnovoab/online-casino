package com.gnovoab.casino.slot.math.kernel;

/** Mutable-by-design Game Descriptor binding a public gameId to an immutable Math Pack. */
public record GameDescriptor(
    String gameId,
    String displayName,
    String description,
    MathModelRef mathModelRef,
    BettingConfig betting,
    PresentationConfig presentation) {}
