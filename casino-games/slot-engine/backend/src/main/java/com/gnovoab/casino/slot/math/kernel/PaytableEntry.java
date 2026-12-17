package com.gnovoab.casino.slot.math.kernel;

/** A single strictly positive integer paytable award in credits at coin value 1. */
public record PaytableEntry(
    String symbolId, int matchCount, PaytableScope scope, long payInCredits) {}
