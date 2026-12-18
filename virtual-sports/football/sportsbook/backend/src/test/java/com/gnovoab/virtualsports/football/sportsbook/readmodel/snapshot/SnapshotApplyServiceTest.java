package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.sportsbook.bet.BetStateMachine;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MarketSelectionRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.ReplayState;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultRow;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.MatchSnapshot.SelectionSnapshot;
import com.gnovoab.virtualsports.football.sportsbook.walletclient.WalletCallContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class SnapshotApplyServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-17T12:00:00Z");
  private final MatchReadModelService readModel = mock(MatchReadModelService.class);
  private final BetStateMachine betStateMachine = mock(BetStateMachine.class);
  private final SnapshotApplyService service = new SnapshotApplyService(readModel, betStateMachine);
  private final UUID homeId = UUID.randomUUID();
  private final UUID awayId = UUID.randomUUID();

  private MatchRow match(long lastApplied, boolean quarantined, ReplayState replayState) {
    return new MatchRow(
        "vf-1",
        "league",
        "League",
        "Home",
        "Away",
        NOW.plusSeconds(3600),
        lastApplied,
        quarantined,
        quarantined ? "INVALID_JSON" : null,
        quarantined ? NOW : null,
        replayState,
        null,
        null,
        null,
        null,
        NOW,
        NOW);
  }

  private MarketSelectionRow existingSelection(String code, UUID id) {
    return new MarketSelectionRow(
        id,
        "vf-1",
        "1X2",
        "Match Result",
        code,
        SelectionStatus.OPEN,
        new BigDecimal("2.10"),
        1,
        NOW.plusSeconds(300),
        2,
        NOW,
        NOW);
  }

  private MatchSnapshot snapshot(long sequence, SelectionSnapshot resultSelection) {
    return new MatchSnapshot(
        "vf-1",
        "league",
        "League2",
        "Home2",
        "Away2",
        NOW.plusSeconds(7200),
        sequence,
        List.of(
            new MatchSnapshot.MarketSnapshot(
                "1X2", "Match Result", SelectionStatus.OPEN, List.of(resultSelection))));
  }

  @Test
  void newMatchSeedsMarketsResultsAndSettlesOpenBets() {
    MatchSnapshot.SelectionSnapshot home =
        new MatchSnapshot.SelectionSnapshot(
            "HOME",
            SelectionStatus.OPEN,
            new BigDecimal("2.10"),
            1,
            NOW.plusSeconds(300),
            new MatchSnapshot.ResultSnapshot(SelectionResultValue.WON, false));
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.empty());
    when(readModel.lockSelectionsForUpdateOrdered("vf-1")).thenReturn(List.of());
    when(readModel.findSelection("vf-1", "1X2", "HOME"))
        .thenReturn(Optional.of(existingSelection("HOME", homeId)));
    when(readModel.insertResultOnce(any(SelectionResultRow.class))).thenReturn(true);
    SnapshotApplyResult result = service.applySnapshot(snapshot(3, home), NOW);
    assertThat(result.applied()).isTrue();
    assertThat(result.lastAppliedSequence()).isEqualTo(3);
    verify(readModel)
        .insertMatch(
            org.mockito.ArgumentMatchers.argThat(
                row -> row.seriesId().equals("vf-1") && row.lastAppliedSequence() == 3));
    verify(readModel)
        .upsertSelection(
            eq("vf-1"),
            eq("1X2"),
            eq("Match Result"),
            eq("HOME"),
            eq(SelectionStatus.OPEN),
            eq(new BigDecimal("2.10")),
            eq(1L),
            eq(NOW.plusSeconds(300)),
            eq(3L),
            eq(NOW));
    verify(readModel).insertResultOnce(any(SelectionResultRow.class));
    verify(betStateMachine)
        .settleOpenBetsForSelection(eq(homeId), eq(SelectionResultValue.WON), eq(NOW), any());
  }

  @Test
  void existingMatchAdvancesMonotonicallyAndSuspendsOmittedSelections() {
    MatchSnapshot.SelectionSnapshot home =
        new MatchSnapshot.SelectionSnapshot(
            "HOME",
            SelectionStatus.OPEN,
            new BigDecimal("2.20"),
            2,
            NOW.plusSeconds(400),
            new MatchSnapshot.ResultSnapshot(SelectionResultValue.LOST, true));
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(2, false, ReplayState.NONE)));
    when(readModel.lockSelectionsForUpdateOrdered("vf-1"))
        .thenReturn(List.of(existingSelection("HOME", homeId), existingSelection("AWAY", awayId)));
    when(readModel.findSelection("vf-1", "1X2", "HOME"))
        .thenReturn(Optional.of(existingSelection("HOME", homeId)));
    when(readModel.insertResultOnce(any(SelectionResultRow.class))).thenReturn(false);
    SnapshotApplyResult result = service.applySnapshot(snapshot(4, home), NOW);
    assertThat(result.applied()).isTrue();
    assertThat(result.lastAppliedSequence()).isEqualTo(4);
    verify(readModel)
        .updateFixture(
            eq("vf-1"),
            eq("league"),
            eq("League2"),
            eq("Home2"),
            eq("Away2"),
            eq(NOW.plusSeconds(7200)),
            eq(4L),
            eq(NOW));
    verify(readModel).markSelectionSuspended(awayId, 4L, NOW);
    verify(betStateMachine, never()).settleOpenBetsForSelection(any(), any(), any(), any());
  }

  @Test
  void staleOrQuarantinedSnapshotsAreIgnored() {
    MatchSnapshot.SelectionSnapshot home =
        new MatchSnapshot.SelectionSnapshot(
            "HOME", SelectionStatus.OPEN, new BigDecimal("2.10"), 1, NOW.plusSeconds(300), null);
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(5, false, ReplayState.NONE)));
    SnapshotApplyResult stale = service.applySnapshot(snapshot(5, home), NOW);
    assertThat(stale.applied()).isFalse();
    assertThat(stale.lastAppliedSequence()).isEqualTo(5);
    assertThat(stale.quarantined()).isFalse();
    verify(readModel, never())
        .updateFixture(
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            org.mockito.ArgumentMatchers.anyLong(),
            any());

    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(1, true, ReplayState.REQUESTED)));
    SnapshotApplyResult quarantined = service.applySnapshot(snapshot(9, home), NOW);
    assertThat(quarantined.applied()).isFalse();
    assertThat(quarantined.lastAppliedSequence()).isEqualTo(1);
    assertThat(quarantined.quarantined()).isTrue();
  }

  @Test
  void replayingMatchIsIgnoredAndSuspendedSelectionWithMissingRowDoesNotSettle() {
    MatchSnapshot.SelectionSnapshot suspended =
        new MatchSnapshot.SelectionSnapshot(
            "HOME",
            SelectionStatus.SUSPENDED,
            new BigDecimal("2.10"),
            1,
            NOW.plusSeconds(300),
            new MatchSnapshot.ResultSnapshot(SelectionResultValue.WON, false));
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(1, false, ReplayState.REQUESTED)));
    SnapshotApplyResult replaying = service.applySnapshot(snapshot(4, suspended), NOW);
    assertThat(replaying.applied()).isFalse();
    assertThat(replaying.quarantined()).isTrue();

    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(1, false, ReplayState.NONE)));
    when(readModel.lockSelectionsForUpdateOrdered("vf-1"))
        .thenReturn(List.of(existingSelection("HOME", homeId)));
    when(readModel.findSelection("vf-1", "1X2", "HOME")).thenReturn(Optional.empty());
    SnapshotApplyResult applied = service.applySnapshot(snapshot(4, suspended), NOW);
    assertThat(applied.applied()).isTrue();
    verify(readModel, never()).markSelectionSuspended(any(), anyLong(), any());
    verify(betStateMachine, never()).settleOpenBetsForSelection(any(), any(), any(), any());
    verify(readModel, never())
        .upsertSelection(
            any(),
            any(),
            any(),
            any(),
            eq(SelectionStatus.OPEN),
            any(),
            anyLong(),
            any(),
            anyLong(),
            any());
  }

  @Test
  void snapshotResultsCarrySanitizedRecoveryOrPassedOutboxContext() {
    MatchSnapshot.SelectionSnapshot home =
        new MatchSnapshot.SelectionSnapshot(
            "HOME",
            SelectionStatus.OPEN,
            new BigDecimal("2.10"),
            1,
            NOW.plusSeconds(300),
            new MatchSnapshot.ResultSnapshot(SelectionResultValue.WON, false));
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.empty());
    when(readModel.lockSelectionsForUpdateOrdered("vf-1")).thenReturn(List.of());
    when(readModel.findSelection("vf-1", "1X2", "HOME"))
        .thenReturn(Optional.of(existingSelection("HOME", homeId)));
    when(readModel.insertResultOnce(any(SelectionResultRow.class))).thenReturn(true);
    service.applySnapshot(snapshot(3, home), NOW);
    org.mockito.ArgumentCaptor<WalletCallContext> generated =
        org.mockito.ArgumentCaptor.forClass(WalletCallContext.class);
    verify(betStateMachine)
        .settleOpenBetsForSelection(
            eq(homeId), eq(SelectionResultValue.WON), eq(NOW), generated.capture());
    assertThat(
            com.gnovoab.virtualsports.football.sportsbook.shared.TraceHeaderValidator
                .validTraceParent(generated.getValue().traceParent()))
        .isNotNull();
    assertThat(generated.getValue().correlationId()).isNotBlank();

    String traceParent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    WalletCallContext provided = new WalletCallContext("corr-1", traceParent, "gnovoab=x");
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.empty());
    service.applySnapshot(snapshot(3, home), provided, NOW);
    org.mockito.ArgumentCaptor<WalletCallContext> passed =
        org.mockito.ArgumentCaptor.forClass(WalletCallContext.class);
    verify(betStateMachine, org.mockito.Mockito.times(2))
        .settleOpenBetsForSelection(
            eq(homeId), eq(SelectionResultValue.WON), eq(NOW), passed.capture());
    assertThat(passed.getAllValues().get(1)).isEqualTo(provided);

    WalletCallContext invalid =
        new WalletCallContext(
            "bad corr!", "ff-00000000000000000000000000000000-0000000000000000-01", "Bad=x");
    when(readModel.lockMatchForUpdate("vf-1")).thenReturn(Optional.empty());
    service.applySnapshot(snapshot(3, home), invalid, NOW);
    org.mockito.ArgumentCaptor<WalletCallContext> sanitized =
        org.mockito.ArgumentCaptor.forClass(WalletCallContext.class);
    verify(betStateMachine, org.mockito.Mockito.times(3))
        .settleOpenBetsForSelection(
            eq(homeId), eq(SelectionResultValue.WON), eq(NOW), sanitized.capture());
    WalletCallContext cleaned = sanitized.getAllValues().get(2);
    assertThat(
            com.gnovoab.virtualsports.football.sportsbook.shared.TraceHeaderValidator
                .validTraceParent(cleaned.traceParent()))
        .isNotNull();
    assertThat(cleaned.correlationId()).isNotEqualTo("bad corr!");
    assertThat(cleaned.traceState()).isNull();
  }

  @Test
  void quarantinedInProgressReplayGapSnapshotAppliesPreservingQuarantine() {
    MatchSnapshot.SelectionSnapshot home =
        new MatchSnapshot.SelectionSnapshot(
            "HOME", SelectionStatus.OPEN, new BigDecimal("2.10"), 1, NOW.plusSeconds(300), null);
    when(readModel.lockMatchForUpdate("vf-1"))
        .thenReturn(Optional.of(match(1, true, ReplayState.IN_PROGRESS)));
    when(readModel.lockSelectionsForUpdateOrdered("vf-1")).thenReturn(List.of());
    SnapshotApplyResult result = service.applySnapshot(snapshot(4, home), NOW);
    assertThat(result.applied()).isTrue();
    assertThat(result.lastAppliedSequence()).isEqualTo(4);
    verify(readModel)
        .updateFixture(
            eq("vf-1"),
            eq("league"),
            eq("League2"),
            eq("Home2"),
            eq("Away2"),
            eq(NOW.plusSeconds(7200)),
            eq(4L),
            eq(NOW));
  }
}
