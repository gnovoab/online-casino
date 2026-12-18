package com.gnovoab.virtualsports.football.engine.testsupport;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Deterministic, controllable Clock for tests. */
public final class MutableClock extends Clock {

  private volatile Instant instant;
  private final ZoneId zone;

  public MutableClock(Instant initial) {
    this(initial, ZoneOffset.UTC);
  }

  public MutableClock(Instant initial, ZoneId zone) {
    this.instant = initial;
    this.zone = zone;
  }

  public void setInstant(Instant newInstant) {
    this.instant = newInstant;
  }

  public void set(Instant newInstant) {
    this.instant = newInstant;
  }

  public void advance(Duration duration) {
    this.instant = this.instant.plus(duration);
  }

  @Override
  public ZoneId getZone() {
    return zone;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return new MutableClock(instant, zone);
  }

  @Override
  public Instant instant() {
    return instant;
  }
}
