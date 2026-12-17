package com.gnovoab.casino.slot.shared;

import java.util.Map;

/** Supplies outbound W3C trace and correlation headers for casino HTTP calls. */
@FunctionalInterface
public interface TracePropagation {

  Map<String, String> currentHeaders();
}
