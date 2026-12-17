package com.gnovoab.virtualsports.football.engine.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MarketRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MatchRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.SelectionRow;
import com.gnovoab.virtualsports.football.engine.testsupport.MutableClock;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("SnapshotQueryService — read-only queries, pagination, and fail-closed validation")
class SnapshotQueryServiceTest {

  private final MutableClock clock = new MutableClock(Instant.parse("2026-12-17T12:05:30Z"));
  private SnapshotQueryRepository repository;
  private SnapshotQueryService service;

  @BeforeEach
  void setUp() {
    repository = mock(SnapshotQueryRepository.class);
    service = new SnapshotQueryService(repository, new SnapshotMapper(), clock);
  }

  private static MatchRow matchRow() {
    return new MatchRow(
        "vf-20261217-010",
        "virtual-league-s1",
        "Virtual Soccer League — Slice 1",
        "Northbridge FC",
        "Riverside Athletic",
        Instant.parse("2026-12-17T13:30:00Z"),
        2L);
  }

  private void stubRelatedRows() {
    UUID marketId = UUID.randomUUID();
    when(repository.findMarketsBySeriesIds(List.of("vf-20261217-010")))
        .thenReturn(
            List.of(
                new MarketRow(
                    marketId,
                    "vf-20261217-010",
                    "1X2",
                    "Match Result (1X2)",
                    MarketStatus.OPEN,
                    1)));
    when(repository.findSelectionsBySeriesIds(List.of("vf-20261217-010")))
        .thenReturn(
            List.of(
                new SelectionRow(
                    UUID.randomUUID(),
                    marketId,
                    "HOME",
                    MarketStatus.OPEN,
                    new BigDecimal("2.10"),
                    1L,
                    Instant.parse("2026-12-17T12:06:00Z"),
                    0)));
    when(repository.findResultsBySeriesIds(List.of("vf-20261217-010"))).thenReturn(List.of());
  }

  @Test
  @DisplayName("listActive defaults to page 0/pageSize 20 and assembles active match snapshots")
  void listsActiveMatchesWithDefaults() {
    when(repository.countActiveMatches()).thenReturn(1L);
    when(repository.findActiveMatches(20, 0L)).thenReturn(List.of(matchRow()));
    stubRelatedRows();

    ActiveMatchesSnapshotResponse response = service.listActive(null, null);

    assertThat(response.generatedAt()).isEqualTo(Instant.parse("2026-12-17T12:05:30Z"));
    assertThat(response.page()).isZero();
    assertThat(response.pageSize()).isEqualTo(20);
    assertThat(response.totalItems()).isEqualTo(1L);
    assertThat(response.totalPages()).isEqualTo(1);
    assertThat(response.items()).hasSize(1);
    assertThat(response.items().get(0).seriesId()).isEqualTo("vf-20261217-010");
    assertThat(response.items().get(0).markets().get(0).selections().get(0).odds())
        .isEqualTo("2.10");
  }

  @Test
  @DisplayName("listActive returns an empty page when no active matches exist")
  void listsEmptyActiveMatches() {
    when(repository.countActiveMatches()).thenReturn(0L);

    ActiveMatchesSnapshotResponse response = service.listActive("", "");

    assertThat(response.items()).isEmpty();
    assertThat(response.totalItems()).isZero();
    assertThat(response.totalPages()).isZero();
    verify(repository, never()).findActiveMatches(anyInt(), anyLong());
    verify(repository, never()).findMarketsBySeriesIds(org.mockito.ArgumentMatchers.anyList());
  }

  @Test
  @DisplayName("listActive computes totalPages and returns empty items past the last page")
  void handlesPaginationBeyondLastPage() {
    when(repository.countActiveMatches()).thenReturn(5L);

    ActiveMatchesSnapshotResponse response = service.listActive("2", "3");

    assertThat(response.page()).isEqualTo(2);
    assertThat(response.pageSize()).isEqualTo(3);
    assertThat(response.totalItems()).isEqualTo(5L);
    assertThat(response.totalPages()).isEqualTo(2);
    assertThat(response.items()).isEmpty();
    verify(repository, never()).findActiveMatches(anyInt(), anyLong());

    when(repository.countActiveMatches()).thenReturn(5L);
    when(repository.findActiveMatches(3, 3L)).thenReturn(List.of(matchRow()));
    stubRelatedRows();
    ActiveMatchesSnapshotResponse secondPage = service.listActive("1", "3");
    assertThat(secondPage.items()).hasSize(1);
    verify(repository).findActiveMatches(3, 3L);
  }

  @Test
  @DisplayName("listActive rejects invalid page and pageSize values with field errors")
  void validatesPaginationParameters() {
    assertValidation(() -> service.listActive("-1", null), "page", "greater than or equal to 0");
    assertValidation(() -> service.listActive("abc", null), "page", "valid integer");
    assertValidation(() -> service.listActive(null, "0"), "pageSize", "greater than or equal to 1");
    assertValidation(
        () -> service.listActive(null, "101"), "pageSize", "less than or equal to 100");
    assertValidation(() -> service.listActive(null, "ten"), "pageSize", "valid integer");
  }

  private void assertValidation(Runnable action, String field, String message) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            RequestValidationException.class,
            ex -> {
              assertThat(ex.field()).isEqualTo(field);
              assertThat(ex.fieldMessage()).contains(message);
            });
  }

  @Test
  @DisplayName("getMatchSnapshot returns one consistent snapshot for a known seriesId")
  void returnsMatchSnapshot() {
    when(repository.findMatchBySeriesId("vf-20261217-010"))
        .thenReturn(java.util.Optional.of(matchRow()));
    stubRelatedRows();

    MatchSnapshotResponse response = service.getMatchSnapshot("vf-20261217-010");

    assertThat(response.generatedAt()).isEqualTo(Instant.parse("2026-12-17T12:05:30Z"));
    assertThat(response.snapshot().seriesId()).isEqualTo("vf-20261217-010");
    assertThat(response.snapshot().lastSequenceNumber()).isEqualTo(2L);
    assertThat(response.snapshot().markets()).hasSize(1);
  }

  @Test
  @DisplayName("getMatchSnapshot fails closed for unknown or malformed seriesIds")
  void rejectsUnknownAndMalformedSeriesIds() {
    when(repository.findMatchBySeriesId("unknown")).thenReturn(java.util.Optional.empty());

    assertThatThrownBy(() -> service.getMatchSnapshot("unknown"))
        .isInstanceOf(MatchNotFoundException.class);
    assertThatThrownBy(() -> service.getMatchSnapshot(null))
        .isInstanceOf(MatchNotFoundException.class);
    assertThatThrownBy(() -> service.getMatchSnapshot(""))
        .isInstanceOf(MatchNotFoundException.class);
    assertThatThrownBy(() -> service.getMatchSnapshot("../etc/passwd"))
        .isInstanceOf(MatchNotFoundException.class);
    assertThatThrownBy(() -> service.getMatchSnapshot("a".repeat(65)))
        .isInstanceOf(MatchNotFoundException.class);
    verify(repository, never()).findMatchBySeriesId(eq("../etc/passwd"));
    verify(repository, never()).findMatchBySeriesId(eq("a".repeat(65)));
  }
}
