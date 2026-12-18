package com.gnovoab.casino.slot.shared;

/** One contract {@code fieldErrors[]} entry for a validation problem. */
public record FieldError(String field, String message) {}
