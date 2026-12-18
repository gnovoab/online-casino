package com.gnovoab.virtualsports.football.engine.testsupport;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import com.gnovoab.virtualsports.football.engine.outbox.OutboxEventType;
import com.gnovoab.virtualsports.football.engine.outbox.payload.OddsSnapshotType;
import com.gnovoab.virtualsports.football.engine.snapshot.security.SnapshotProperties;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/**
 * Typed null values for defensive-validation tests. Justification: rejection paths must receive an
 * actual null; the suppression is confined to this test-only helper.
 */
@SuppressWarnings("NullAway")
public final class NullValues {

  private NullValues() {}

  public static String nullString() {
    return null;
  }

  public static OutboxEventType nullOutboxEventType() {
    return null;
  }

  public static OddsSnapshotType nullOddsSnapshotType() {
    return null;
  }

  public static MarketStatus nullMarketStatus() {
    return null;
  }

  public static SelectionResultValue nullSelectionResultValue() {
    return null;
  }

  public static BigDecimal nullBigDecimal() {
    return null;
  }

  public static Map<String, SnapshotProperties.Reader> nullReaders() {
    return null;
  }

  public static java.time.Instant nullInstant() {
    return null;
  }

  public static UUID nullUuid() {
    return null;
  }

  public static <T> java.util.List<T> nullList() {
    return null;
  }

  public static com.gnovoab.virtualsports.football.engine.outbox.payload.OddsContextInfo
      nullOddsContextInfo() {
    return null;
  }
}
