package com.gnovoab.virtualsports.football.sportsbook.bet;

import java.util.List;

/** Paginated ownership-scoped bet history. */
public record BetPage(
    List<BetView> items, int page, int pageSize, long totalItems, int totalPages) {}
