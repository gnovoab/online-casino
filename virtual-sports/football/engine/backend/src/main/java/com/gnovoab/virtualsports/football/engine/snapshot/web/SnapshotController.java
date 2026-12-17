package com.gnovoab.virtualsports.football.engine.snapshot.web;

import com.gnovoab.virtualsports.football.engine.snapshot.ActiveMatchesSnapshotResponse;
import com.gnovoab.virtualsports.football.engine.snapshot.MatchSnapshotResponse;
import com.gnovoab.virtualsports.football.engine.snapshot.SnapshotQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only Snapshot REST controller: only GET mappings exist, no mutation route. */
@RestController
@RequestMapping("/v1/matches")
@Tag(name = "Snapshot", description = "Read-only Engine Snapshot queries (GET only; no mutations)")
public class SnapshotController {

  private final SnapshotQueryService queryService;

  public SnapshotController(SnapshotQueryService queryService) {
    this.queryService = queryService;
  }

  @GetMapping("/active")
  @Operation(
      operationId = "listActiveMatches",
      summary = "List currently active matches with current market/selection state")
  public ActiveMatchesSnapshotResponse listActiveMatches(
      @RequestParam(name = "page", required = false) String page,
      @RequestParam(name = "pageSize", required = false) String pageSize) {
    return queryService.listActive(page, pageSize);
  }

  @GetMapping("/{seriesId}/snapshot")
  @Operation(
      operationId = "getMatchSnapshot",
      summary = "Get a consistent point-in-time snapshot for one match")
  public MatchSnapshotResponse getMatchSnapshot(@PathVariable("seriesId") String seriesId) {
    return queryService.getMatchSnapshot(seriesId);
  }
}
