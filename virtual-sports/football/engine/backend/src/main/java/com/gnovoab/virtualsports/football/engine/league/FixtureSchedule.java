package com.gnovoab.virtualsports.football.engine.league;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Optional;

/**
 * Real-time 90-minute fixture cadence derived purely from the injected clock instant. Slot
 * boundaries are fixed multiples of the match duration; a fixture for the next slot is created once
 * (at most the fixture lead before kickoff).
 */
public final class FixtureSchedule {

  private static final DateTimeFormatter SERIES_DATE =
      DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

  private final long slotDurationSeconds;
  private final long fixtureLeadSeconds;

  public FixtureSchedule(long slotDurationMinutes, long fixtureLeadMinutes) {
    if (slotDurationMinutes <= 0 || fixtureLeadMinutes <= 0) {
      throw new IllegalArgumentException("schedule durations must be positive");
    }
    this.slotDurationSeconds = Math.multiplyExact(slotDurationMinutes, 60L);
    this.fixtureLeadSeconds = Math.multiplyExact(fixtureLeadMinutes, 60L);
  }

  /** Next slot kickoff strictly after {@code now} (equals now + at most one slot duration). */
  public Instant nextKickoff(Instant now) {
    long epochSecond = now.getEpochSecond();
    long slotIndex = Math.floorDiv(epochSecond, slotDurationSeconds) + 1;
    return Instant.ofEpochSecond(slotIndex * slotDurationSeconds);
  }

  /** Instant from which the next slot is due for fixture creation (kickoff - lead). */
  public Instant creationDueAt(Instant kickoff) {
    return kickoff.minusSeconds(fixtureLeadSeconds);
  }

  /**
   * Kickoff of the slot whose bounded creation window contains {@code now}, or empty when no slot
   * is due (including cold starts after the window for an imminent slot, which must be skipped).
   */
  public Optional<Instant> dueKickoff(Instant now) {
    Instant kickoff = nextKickoff(now);
    Instant dueAt = creationDueAt(kickoff);
    long graceSeconds = Math.min(60L, Math.max(0L, fixtureLeadSeconds / 2));
    if (now.isBefore(dueAt) || now.isAfter(dueAt.plusSeconds(graceSeconds))) {
      return Optional.empty();
    }
    return Optional.of(kickoff);
  }

  /** Stable opaque series identifier for a slot, e.g. {@code vf-20261217-010}. */
  public String seriesIdFor(Instant kickoff) {
    LocalDate date;
    try {
      date = LocalDate.ofInstant(kickoff, ZoneOffset.UTC);
    } catch (DateTimeException ex) {
      throw new IllegalArgumentException("kickoff instant is out of representable range", ex);
    }
    long midnight = date.atStartOfDay(ZoneOffset.UTC).toEpochSecond();
    long secondsIntoDay = ChronoUnit.SECONDS.between(Instant.ofEpochSecond(midnight), kickoff);
    long slotOfDay = (secondsIntoDay / slotDurationSeconds) + 1;
    return String.format(Locale.ROOT, "vf-%s-%03d", SERIES_DATE.format(kickoff), slotOfDay);
  }
}
