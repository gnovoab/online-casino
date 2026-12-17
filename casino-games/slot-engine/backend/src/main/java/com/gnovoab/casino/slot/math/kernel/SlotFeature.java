package com.gnovoab.casino.slot.math.kernel;

/**
 * Discriminated feature declaration. Slice 1 supports an empty {@code features[]} list only; the
 * loader rejects unknown feature types fail-fast.
 */
public record SlotFeature(String type) {}
