package com.gnovoab.casino.shared.security;

import java.time.Instant;

/** Test-only fixture proving the security Clock rule rejects Instant.now(). */
public class SecurityClockFixture {

  public Instant now() {
    return Instant.now();
  }
}
