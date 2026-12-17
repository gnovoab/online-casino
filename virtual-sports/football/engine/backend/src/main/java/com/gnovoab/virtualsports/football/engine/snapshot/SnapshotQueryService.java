package com.gnovoab.virtualsports.football.engine.snapshot;

import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MarketRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MatchRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.ResultRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.SelectionRow;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only Snapshot query use cases. Each method runs in a single repeatable-read read-only
 * PostgreSQL transaction and never writes or emits outbox rows.
 */
@Service
public class SnapshotQueryService {

  public static final int DEFAULT_PAGE = 0;
  public static final int DEFAULT_PAGE_SIZE = 20;
  public static final int MAX_PAGE_SIZE = 100;

  private static final Pattern SERIES_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");

  private final SnapshotQueryRepository repository;
  private final SnapshotMapper mapper;
  private final Clock clock;

  public SnapshotQueryService(
      SnapshotQueryRepository repository, SnapshotMapper mapper, Clock clock) {
    this.repository = repository;
    this.mapper = mapper;
    this.clock = clock;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public ActiveMatchesSnapshotResponse listActive(
      @Nullable String pageParam, @Nullable String pageSizeParam) {
    int page = parsePage(pageParam);
    int pageSize = parsePageSize(pageSizeParam);
    Instant generatedAt = clock.instant();
    long totalItems = repository.countActiveMatches();
    long offset = (long) page * pageSize;
    List<MatchRow> matches =
        totalItems == 0 || offset >= totalItems
            ? List.of()
            : repository.findActiveMatches(pageSize, offset);
    List<MatchSnapshot> items = assemble(matches);
    int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + pageSize - 1) / pageSize);
    return new ActiveMatchesSnapshotResponse(
        generatedAt, items, page, pageSize, totalItems, totalPages);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public MatchSnapshotResponse getMatchSnapshot(@Nullable String seriesId) {
    if (seriesId == null || !SERIES_ID.matcher(seriesId).matches()) {
      throw new MatchNotFoundException();
    }
    MatchRow match =
        repository.findMatchBySeriesId(seriesId).orElseThrow(MatchNotFoundException::new);
    Instant generatedAt = clock.instant();
    MatchSnapshot snapshot = assemble(List.of(match)).get(0);
    return new MatchSnapshotResponse(generatedAt, snapshot);
  }

  private List<MatchSnapshot> assemble(List<MatchRow> matches) {
    if (matches.isEmpty()) {
      return List.of();
    }
    List<String> seriesIds = matches.stream().map(MatchRow::seriesId).toList();
    Map<String, List<MarketRow>> marketsBySeries = new HashMap<>();
    for (MarketRow market : repository.findMarketsBySeriesIds(seriesIds)) {
      marketsBySeries.computeIfAbsent(market.seriesId(), key -> new ArrayList<>()).add(market);
    }
    Map<UUID, List<SelectionRow>> selectionsByMarket = new HashMap<>();
    for (SelectionRow selection : repository.findSelectionsBySeriesIds(seriesIds)) {
      selectionsByMarket
          .computeIfAbsent(selection.marketId(), key -> new ArrayList<>())
          .add(selection);
    }
    Map<UUID, ResultRow> resultsBySelection = new HashMap<>();
    for (ResultRow result : repository.findResultsBySeriesIds(seriesIds)) {
      resultsBySelection.put(result.selectionId(), result);
    }
    return matches.stream()
        .map(match ->
            mapper.toSnapshot(
                match,
                marketsBySeries.getOrDefault(match.seriesId(), List.of()),
                selectionsByMarket,
                resultsBySelection))
        .toList();
  }

  private static int parsePage(@Nullable String raw) {
    if (raw == null || raw.isBlank()) {
      return DEFAULT_PAGE;
    }
    int value;
    try {
      value = Integer.parseInt(raw);
    } catch (NumberFormatException ex) {
      throw new RequestValidationException("page", "must be a valid integer");
    }
    if (value < 0) {
      throw new RequestValidationException("page", "must be greater than or equal to 0");
    }
    return value;
  }

  private static int parsePageSize(@Nullable String raw) {
    if (raw == null || raw.isBlank()) {
      return DEFAULT_PAGE_SIZE;
    }
    int value;
    try {
      value = Integer.parseInt(raw);
    } catch (NumberFormatException ex) {
      throw new RequestValidationException("pageSize", "must be a valid integer");
    }
    if (value < 1) {
      throw new RequestValidationException("pageSize", "must be greater than or equal to 1");
    }
    if (value > MAX_PAGE_SIZE) {
      throw new RequestValidationException(
          "pageSize", "must be less than or equal to " + MAX_PAGE_SIZE);
    }
    return value;
  }
}
