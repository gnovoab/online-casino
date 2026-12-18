package com.gnovoab.casino.slot.testsupport;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Deterministic mutable UTC clock for tests. */
public final class MutableClock extends Clock {

  private volatile Instant current;

  public MutableClock(Instant initial) {
    this.current = initial;
  }

  public synchronized void set(Instant instant) {
    this.current = instant;
  }

  public synchronized void advance(Duration duration) {
    this.current = this.current.plus(duration);
  }

  public synchronized void advanceSeconds(long seconds) {
    this.current = this.current.plusSeconds(seconds);
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return this;
  }

  @Override
  public Instant instant() {
    return current;
  }
}
