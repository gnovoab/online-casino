package com.gnovoab.virtualsports.football.sportsbook.web;

import java.util.List;

/** Paginated ownership-scoped player bet history response. */
public record BetPageResponse(
    List<BetResponse> items, int page, int pageSize, long totalItems, int totalPages) {}
