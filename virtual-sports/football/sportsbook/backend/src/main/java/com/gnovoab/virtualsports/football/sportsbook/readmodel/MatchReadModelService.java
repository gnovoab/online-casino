package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Published mutation/query facade for the read model. Other modules mutate matches,
 * market_selections and selection_results only through this service inside the caller's short
 * transaction (never holding a transaction across HTTP).
 */
@Service
public class MatchReadModelService {

  private final MatchesRepository matches;
  private final MarketSelectionsRepository selections;
  private final SelectionResultsRepository results;

  public MatchReadModelService(
      MatchesRepository matches,
      MarketSelectionsRepository selections,
      SelectionResultsRepository results) {
    this.matches = matches;
    this.selections = selections;
    this.results = results;
  }

  public Optional<MatchRow> findMatch(String seriesId) {
    return matches.findBySeriesId(seriesId);
  }

  public boolean existsMatch(String seriesId) {
    return matches.findBySeriesId(seriesId).isPresent();
  }

  public long countMatches() {
    return matches.countAll();
  }

  public List<MatchRow> findQuarantinedMatches() {
    return matches.findQuarantined();
  }

  public List<MatchRow> findMatchesPage(int limit, long offset) {
    return matches.findPage(limit, offset);
  }

  public Optional<MatchRow> lockMatchForUpdate(String seriesId) {
    return matches.lockForUpdate(seriesId);
  }

  public Optional<MatchRow> lockMatchForShare(String seriesId) {
    return matches.lockForShare(seriesId);
  }

  public void insertMatch(MatchRow row) {
    matches.insertMatch(row);
  }

  public void insertQuarantinedPlaceholder(String seriesId, String reason, Instant now) {
    matches.insertQuarantinedPlaceholder(seriesId, reason, now);
  }

  public void quarantineMatch(String seriesId, String reason, Instant now) {
    matches.quarantineMatch(seriesId, reason, now);
  }

  public void updateFixture(
      String seriesId,
      String competitionId,
      String competitionName,
      String homeTeam,
      String awayTeam,
      Instant kickoffAt,
      long sequenceNumber,
      Instant now) {
    matches.updateFixture(
        seriesId,
        competitionId,
        competitionName,
        homeTeam,
        awayTeam,
        kickoffAt,
        sequenceNumber,
        now);
  }

  public void updateLastAppliedSequence(String seriesId, long sequenceNumber, Instant now) {
    matches.updateLastAppliedSequence(seriesId, sequenceNumber, now);
  }

  public Optional<MarketSelectionRow> findSelection(
      String seriesId, String marketId, String selectionCode) {
    return selections.findByKey(seriesId, marketId, selectionCode);
  }

  public boolean marketExists(String seriesId, String marketId) {
    return selections.existsMarket(seriesId, marketId);
  }

  public List<MarketSelectionRow> listSelectionsBySeries(String seriesId) {
    return selections.findBySeriesIdOrdered(seriesId);
  }

  public List<MarketSelectionRow> lockSelectionsForUpdateOrdered(String seriesId) {
    return selections.lockBySeriesIdForUpdateOrdered(seriesId);
  }

  public Optional<MarketSelectionRow> lockSelectionForShare(UUID id) {
    return selections.lockByIdForShare(id);
  }

  public void upsertSelection(
      String seriesId,
      String marketId,
      String marketName,
      String selectionCode,
      SelectionStatus status,
      BigDecimal oddsValue,
      long oddsVersion,
      Instant validUntil,
      long lastFeedSequence,
      Instant now) {
    selections.upsert(
        seriesId,
        marketId,
        marketName,
        selectionCode,
        status,
        oddsValue,
        oddsVersion,
        validUntil,
        lastFeedSequence,
        now);
  }

  public void markSelectionSuspended(UUID selectionId, long lastFeedSequence, Instant now) {
    selections.markSuspended(selectionId, lastFeedSequence, now);
  }

  public Optional<SelectionResultRow> findResult(UUID selectionId) {
    return results.findBySelectionId(selectionId);
  }

  public boolean resultExists(UUID selectionId) {
    return results.existsBySelectionId(selectionId);
  }

  public Set<UUID> resultSelectionIds(String seriesId) {
    return Set.copyOf(results.findResultSelectionIdsBySeriesId(seriesId));
  }

  public boolean insertResultOnce(SelectionResultRow row) {
    return results.insertOnce(row);
  }

  public List<MatchRow> claimReplayRequests(
      int batchSize, String leaseOwner, Instant now, Duration leaseTtl) {
    return matches.claimReplayRequests(batchSize, leaseOwner, now, now.plus(leaseTtl));
  }

  public boolean clearQuarantineForLease(String seriesId, UUID leaseToken, Instant now) {
    return matches.clearQuarantineForLease(seriesId, leaseToken, now);
  }

  public boolean resetReplayToNoneForLease(String seriesId, UUID leaseToken, Instant now) {
    return matches.resetReplayToNoneForLease(seriesId, leaseToken, now);
  }

  public boolean releaseReplayLeaseForGap(String seriesId, UUID leaseToken, Instant now) {
    return matches.releaseReplayLeaseForGap(seriesId, leaseToken, now);
  }
}
