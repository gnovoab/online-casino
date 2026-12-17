package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

@SuppressWarnings("NullAway")
class MatchReadModelServiceTest {

  private final MatchesRepository matches = mock(MatchesRepository.class);
  private final MarketSelectionsRepository selections = mock(MarketSelectionsRepository.class);
  private final SelectionResultsRepository results = mock(SelectionResultsRepository.class);
  private final MatchReadModelService service =
      new MatchReadModelService(matches, selections, results);
  private final Instant now = Instant.parse("2026-12-17T12:00:00Z");
  private final UUID selectionId = UUID.randomUUID();

  @Test
  void delegatesMatchOperations() {
    MatchRow row = mock(MatchRow.class);
    when(matches.findBySeriesId("s")).thenReturn(Optional.of(row));
    when(matches.lockForUpdate("s")).thenReturn(Optional.of(row));
    when(matches.lockForShare("s")).thenReturn(Optional.of(row));
    when(matches.countAll()).thenReturn(5L);
    when(matches.findPage(10, 2L)).thenReturn(List.of(row));
    when(matches.claimReplayRequests(anyInt(), any(), any(), any())).thenReturn(List.of(row));
    when(matches.clearQuarantineForLease(eq("s"), any(), any())).thenReturn(true);
    when(matches.resetReplayToNoneForLease(eq("s"), any(), any())).thenReturn(true);
    assertThat(service.findMatch("s")).contains(row);
    assertThat(service.existsMatch("s")).isTrue();
    assertThat(service.lockMatchForUpdate("s")).contains(row);
    assertThat(service.lockMatchForShare("s")).contains(row);
    assertThat(service.countMatches()).isEqualTo(5L);
    assertThat(service.findMatchesPage(10, 2L)).containsExactly(row);
    service.insertMatch(row);
    service.insertQuarantinedPlaceholder("s", "UNKNOWN_SERIES", now);
    service.quarantineMatch("s", "INVALID_JSON", now);
    service.updateFixture("s", "c", "C", "h", "a", now, 1, now);
    service.updateLastAppliedSequence("s", 3, now);
    UUID token = UUID.randomUUID();
    assertThat(service.claimReplayRequests(2, "owner", now, Duration.ofSeconds(60)))
        .containsExactly(row);
    assertThat(service.clearQuarantineForLease("s", token, now)).isTrue();
    assertThat(service.resetReplayToNoneForLease("s", token, now)).isTrue();
    verify(matches).insertMatch(row);
    verify(matches).insertQuarantinedPlaceholder("s", "UNKNOWN_SERIES", now);
    verify(matches).quarantineMatch("s", "INVALID_JSON", now);
    verify(matches).updateFixture("s", "c", "C", "h", "a", now, 1, now);
    verify(matches).updateLastAppliedSequence("s", 3, now);
  }

  @Test
  void delegatesSelectionAndResultOperations() {
    MarketSelectionRow row = mock(MarketSelectionRow.class);
    when(selections.findByKey("s", "m", "c")).thenReturn(Optional.of(row));
    when(selections.existsMarket("s", "m")).thenReturn(true);
    when(selections.findBySeriesIdOrdered("s")).thenReturn(List.of(row));
    when(selections.lockBySeriesIdForUpdateOrdered("s")).thenReturn(List.of(row));
    when(selections.lockByIdForShare(selectionId)).thenReturn(Optional.of(row));
    SelectionResultRow result = mock(SelectionResultRow.class);
    when(results.findBySelectionId(selectionId)).thenReturn(Optional.of(result));
    when(results.existsBySelectionId(selectionId)).thenReturn(true);
    when(results.findResultSelectionIdsBySeriesId("s")).thenReturn(List.of(selectionId));
    when(results.insertOnce(result)).thenReturn(true);
    assertThat(service.findSelection("s", "m", "c")).contains(row);
    assertThat(service.marketExists("s", "m")).isTrue();
    assertThat(service.listSelectionsBySeries("s")).containsExactly(row);
    assertThat(service.lockSelectionsForUpdateOrdered("s")).containsExactly(row);
    assertThat(service.lockSelectionForShare(selectionId)).contains(row);
    service.upsertSelection(
        "s", "m", "Market", "c", SelectionStatus.OPEN, BigDecimal.ONE, 1, now, 2, now);
    service.markSelectionSuspended(selectionId, 3, now);
    assertThat(service.findResult(selectionId)).contains(result);
    assertThat(service.resultExists(selectionId)).isTrue();
    assertThat(service.resultSelectionIds("s")).isEqualTo(Set.of(selectionId));
    assertThat(service.insertResultOnce(result)).isTrue();
    verify(selections)
        .upsert("s", "m", "Market", "c", SelectionStatus.OPEN, BigDecimal.ONE, 1, now, 2, now);
    verify(selections).markSuspended(selectionId, 3, now);
    when(matches.findBySeriesId("none")).thenReturn(Optional.empty());
    when(selections.existsMarket("s", "none")).thenReturn(false);
    when(results.existsBySelectionId(UUID.randomUUID())).thenReturn(false);
    when(results.insertOnce(result)).thenReturn(false);
    when(matches.clearQuarantineForLease(eq("s"), any(), any())).thenReturn(false);
    when(matches.resetReplayToNoneForLease(eq("s"), any(), any())).thenReturn(false);
    assertThat(service.existsMatch("none")).isFalse();
    assertThat(service.marketExists("s", "none")).isFalse();
    UUID missingSelection = UUID.randomUUID();
    when(results.existsBySelectionId(missingSelection)).thenReturn(false);
    assertThat(service.resultExists(missingSelection)).isFalse();
    assertThat(service.insertResultOnce(result)).isFalse();
    assertThat(service.clearQuarantineForLease("s", UUID.randomUUID(), now)).isFalse();
    assertThat(service.resetReplayToNoneForLease("s", UUID.randomUUID(), now)).isFalse();
  }
}
