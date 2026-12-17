package com.gnovoab.virtualsports.football.sportsbook.quarantine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.feed.DlqErrorCode;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class QuarantineServiceTest {

  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final QuarantineBufferRepository buffer = mock(QuarantineBufferRepository.class);
  private final QuarantineMetrics metrics =
      new QuarantineMetrics(new SimpleMeterRegistry(), buffer);
  private final QuarantineService service = new QuarantineService(readModel, buffer, metrics);
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");
  private final byte[] payload = {1, 2};

  private MatchRow match(String seriesId) {
    return new MatchRow(
        seriesId,
        "league",
        "League",
        "Home",
        "Away",
        now,
        1,
        false,
        null,
        null,
        ReplayState.NONE,
        null,
        null,
        null,
        null,
        now,
        now);
  }

  @Test
  void quarantinesExistingMatchAndInsertsTrigger() {
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.of(match("vf-1")));
    service.quarantineTrigger(
        "t", 0, 1L, "vf-1", null, null, null, payload, "{}", DlqErrorCode.INVALID_JSON, now);
    verify(readModel).lockMatchForUpdate("vf-1");
    verify(readModel).quarantineMatch("vf-1", "INVALID_JSON", now);
    verify(buffer)
        .insertIfAbsent(
            eq("t"),
            eq(0),
            eq(1L),
            eq("vf-1"),
            isNull(),
            isNull(),
            isNull(),
            eq(payload),
            eq("{}"),
            eq("INVALID_JSON"),
            eq(true),
            eq(now));
  }

  @Test
  void insertsPlaceholderForUnknownSeries() {
    when(readModel.lockMatchForUpdate("vf-new")).thenReturn(Optional.empty());
    service.quarantineTrigger(
        "t", 0, 2L, "vf-new", null, null, null, payload, "{}", DlqErrorCode.UNKNOWN_SELECTION, now);
    verify(readModel).insertQuarantinedPlaceholder("vf-new", "UNKNOWN_SERIES", now);
  }

  @Test
  void unattributedSentinelDoesNotTouchMatches() {
    service.quarantineTrigger(
        "t",
        0,
        3L,
        QuarantineService.UNATTRIBUTED_SERIES,
        null,
        null,
        null,
        payload,
        "{}",
        DlqErrorCode.UNATTRIBUTED_KEY,
        now);
    verify(readModel, org.mockito.Mockito.never()).lockMatchForUpdate(any());
    verify(readModel, org.mockito.Mockito.never())
        .insertQuarantinedPlaceholder(any(), any(), any());
    verify(buffer)
        .insertIfAbsent(
            eq("t"),
            eq(0),
            eq(3L),
            eq(QuarantineService.UNATTRIBUTED_SERIES),
            isNull(),
            isNull(),
            isNull(),
            eq(payload),
            eq("{}"),
            eq("UNATTRIBUTED_KEY"),
            eq(true),
            eq(now));
  }

  @Test
  void buffersEventAndDelegatesReplayMarkers() {
    service.bufferEvent("t", 1, 9L, "vf-1", null, 2L, 1, payload, "{\"a\":1}", now);
    verify(buffer)
        .insertIfAbsent("t", 1, 9L, "vf-1", null, 2L, 1, payload, "{\"a\":1}", null, false, now);
    when(buffer.markApplied(5L, now, "APPLIED")).thenReturn(true);
    when(buffer.markReplayFailed(5L, now)).thenReturn(true);
    assertThat(service.markRowReplayedApplied(5L, "APPLIED", now)).isTrue();
    assertThat(service.markRowReplayFailed(5L, now)).isTrue();
    service.clearDlqPublishedForSeriesTriggers("vf-1");
    verify(buffer).clearDlqPublishedForSeriesTriggers("vf-1");
    verify(buffer).markApplied(5L, now, "APPLIED");
    verify(buffer).markReplayFailed(5L, now);
  }
}
