package com.gnovoab.virtualsports.football.sportsbook.bet;

import com.gnovoab.virtualsports.football.sportsbook.bet.persistence.BetsRepository;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelQueryService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchRow;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** Ownership-scoped read service for GET /v1/bets and GET /v1/bets/{betId}. */
@Service
public class BetQueryService {

  private final BetsRepository bets;
  private final MatchReadModelQueryService matches;

  public BetQueryService(BetsRepository bets, MatchReadModelQueryService matches) {
    this.bets = bets;
    this.matches = matches;
  }

  public BetView getBet(UUID playerId, UUID betId) {
    BetRow row =
        bets.findByIdAndPlayerId(betId, playerId)
            .orElseThrow(() -> new SportsbookApiException(SportsbookErrorCode.BET_NOT_FOUND));
    return toView(row);
  }

  public BetPage listBets(UUID playerId, @Nullable BetStatus status, int page, int pageSize) {
    long totalItems = bets.countByPlayer(playerId, status);
    int totalPages = totalItems == 0 ? 0 : (int) ((totalItems + pageSize - 1L) / pageSize);
    long offset = (long) page * pageSize;
    List<BetView> items = new ArrayList<>();
    if (offset < totalItems) {
      for (BetRow row : bets.findPageByPlayer(playerId, status, pageSize, offset)) {
        items.add(toView(row));
      }
    }
    return new BetPage(items, page, pageSize, totalItems, totalPages);
  }

  public BetView toView(BetRow row) {
    Optional<MatchRow> match = matches.findMatchRow(row.seriesId());
    String homeTeam = match.map(MatchRow::homeTeam).orElse("UNKNOWN");
    String awayTeam = match.map(MatchRow::awayTeam).orElse("UNKNOWN");
    Instant kickoffAt = match.map(MatchRow::kickoffAt).orElse(row.createdAt());
    String acceptedOdds = MatchReadModelQueryService.formatOdds(row.acceptedOdds());
    BigDecimal payoutAmount = row.status().isWinningSettlement() ? row.payoutAmount() : null;
    String failureCode = row.status() == BetStatus.FAILED ? row.failureCode() : null;
    return new BetView(
        row.id(),
        row.status(),
        "PLAY",
        row.seriesId(),
        row.marketId(),
        row.selectionCode(),
        row.stake(),
        acceptedOdds,
        row.oddsVersion(),
        payoutAmount,
        failureCode,
        homeTeam,
        awayTeam,
        kickoffAt,
        row.createdAt(),
        row.updatedAt());
  }
}
