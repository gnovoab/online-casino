package com.gnovoab.virtualsports.football.sportsbook.readmodel;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Local read-model query for GET /v1/matches (no casino/Engine calls per request). */
@Service
public class MatchReadModelQueryService {

  private final MatchReadModelService readModel;
  private final MarketStateEvaluator evaluator;
  private final Clock clock;

  public MatchReadModelQueryService(
      MatchReadModelService readModel, MarketStateEvaluator evaluator, Clock clock) {
    this.readModel = readModel;
    this.evaluator = evaluator;
    this.clock = clock;
  }

  public MatchListView listMatches(int page, int pageSize) {
    Instant now = clock.instant();
    long totalItems = readModel.countMatches();
    int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + pageSize - 1L) / pageSize);
    long offset = (long) page * pageSize;
    List<MatchView> items = new ArrayList<>();
    if (offset < totalItems) {
      List<MatchRow> rows = readModel.findMatchesPage(pageSize, offset);
      for (MatchRow match : rows) {
        items.add(toMatchView(match, now));
      }
    }
    return new MatchListView(now, items, page, pageSize, totalItems, totalPages);
  }

  public java.util.Optional<MatchRow> findMatchRow(String seriesId) {
    return readModel.findMatch(seriesId);
  }

  public MatchRow getMatch(String seriesId) {
    return readModel
        .findMatch(seriesId)
        .orElseThrow(() ->
            new com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException(
                com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode
                    .MATCH_NOT_FOUND));
  }

  private MatchView toMatchView(MatchRow match, Instant now) {
    List<MarketSelectionRow> selectionRows = readModel.listSelectionsBySeries(match.seriesId());
    Set<UUID> resultSelectionIds = readModel.resultSelectionIds(match.seriesId());
    Map<String, List<MarketSelectionRow>> byMarket = new LinkedHashMap<>();
    for (MarketSelectionRow row : selectionRows) {
      byMarket.computeIfAbsent(row.marketId(), ignored -> new ArrayList<>()).add(row);
    }
    List<MarketView> markets = new ArrayList<>();
    for (Map.Entry<String, List<MarketSelectionRow>> entry : byMarket.entrySet()) {
      List<MarketSelectionRow> marketRows =
          entry.getValue().stream()
              .sorted(Comparator.comparing(MarketSelectionRow::selectionCode))
              .toList();
      List<SelectionView> selectionViews = new ArrayList<>();
      MarketState worst = null;
      for (MarketSelectionRow row : marketRows) {
        MarketState state = evaluate(match, row, resultSelectionIds.contains(row.id()), now);
        if (worst == null || state.ordinal() < worst.ordinal()) {
          worst = state;
        }
        selectionViews.add(
            new SelectionView(
                row.selectionCode(),
                state.toAvailability().name(),
                formatOdds(row.oddsValue()),
                row.oddsVersion(),
                row.validUntil()));
      }
      MarketState marketState = worst == null ? MarketState.ODDS_SUSPENDED : worst;
      String name = marketRows.get(0).marketName();
      if (name == null || name.isBlank()) {
        name = entry.getKey();
      }
      markets.add(
          new MarketView(
              entry.getKey(), name, marketState.toAvailability().name(), selectionViews));
    }
    markets.sort(Comparator.comparing(MarketView::marketId));
    return new MatchView(
        match.seriesId(),
        match.competitionId(),
        match.competitionName(),
        match.homeTeam(),
        match.awayTeam(),
        match.kickoffAt(),
        markets);
  }

  private MarketState evaluate(
      MatchRow match, MarketSelectionRow row, boolean resultRecorded, Instant now) {
    return evaluator.evaluate(
        match.quarantined(),
        resultRecorded,
        row.status(),
        row.validUntil(),
        match.kickoffAt(),
        now);
  }

  /** Formats exact decimal odds as a contract decimal string (scale <= 4, no exponent). */
  public static String formatOdds(BigDecimal odds) {
    BigDecimal normalized = odds.stripTrailingZeros();
    if (normalized.scale() < 0) {
      normalized = normalized.setScale(0);
    }
    if (normalized.scale() == 1) {
      normalized = normalized.setScale(2);
    }
    return normalized.toPlainString();
  }

  public record MatchListView(
      Instant generatedAt,
      List<MatchView> items,
      int page,
      int pageSize,
      long totalItems,
      int totalPages) {}

  public record MatchView(
      String seriesId,
      String competitionId,
      String competitionName,
      String homeTeam,
      String awayTeam,
      Instant kickoffAt,
      List<MarketView> markets) {}

  public record MarketView(
      String marketId, String name, String status, List<SelectionView> selections) {}

  public record SelectionView(
      String selectionCode, String status, String odds, long oddsVersion, Instant validUntil) {}
}
