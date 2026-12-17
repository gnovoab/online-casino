package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelQueryService;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.MatchReadModelQueryService.MatchListView;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated player fixtures/pre-match odds read with honest availability. */
@RestController
@RequestMapping("/v1/matches")
@Tag(name = "Matches")
public class MatchesController {

  private final MatchReadModelQueryService queryService;

  public MatchesController(MatchReadModelQueryService queryService) {
    this.queryService = queryService;
  }

  @GetMapping
  @Operation(
      summary = "List Slice 1 matches with current pre-match markets and honest availability")
  public MatchListView listMatches(
      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int pageSize) {
    if (page < 0) {
      throw SportsbookApiException.validation("page", "must be greater than or equal to 0");
    }
    if (pageSize < 1 || pageSize > 100) {
      throw SportsbookApiException.validation("pageSize", "must be between 1 and 100");
    }
    return queryService.listMatches(page, pageSize);
  }
}
