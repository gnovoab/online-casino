package com.gnovoab.casino.slot.web;

import com.gnovoab.casino.slot.auth.PlayerPrincipal;
import com.gnovoab.casino.slot.round.CreateRoundOutcome;
import com.gnovoab.casino.slot.round.GameConfigResponse;
import com.gnovoab.casino.slot.round.RoundResponse;
import com.gnovoab.casino.slot.round.RoundService;
import com.gnovoab.casino.slot.web.error.ApiExceptionHandler;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Public REQ-SL-001 REST routes; thin adapter over {@link RoundService}. */
@RestController
@RequestMapping("/v1/slots/{gameId}")
public class SlotApiController {

  private static final String NO_STORE = "no-store";
  private static final String CONFIG_CACHE = "private, max-age=60";

  private final RoundService roundService;

  public SlotApiController(RoundService roundService) {
    this.roundService = roundService;
  }

  @GetMapping("/config")
  public ResponseEntity<GameConfigResponse> getConfig(
      @AuthenticationPrincipal PlayerPrincipal principal, @PathVariable String gameId) {
    GameConfigResponse response = roundService.getConfig(gameId);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.CACHE_CONTROL, CONFIG_CACHE)
        .body(response);
  }

  @PostMapping("/rounds")
  public ResponseEntity<RoundResponse> createRound(
      @AuthenticationPrincipal PlayerPrincipal principal,
      @PathVariable String gameId,
      @RequestHeader(name = "Idempotency-Key", required = false) @Nullable String idempotencyKey,
      @RequestBody(required = false) @Nullable String body) {
    CreateRoundOutcome outcome =
        roundService.createRound(principal.playerId(), gameId, idempotencyKey, body);
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.status(outcome.httpStatus())
            .contentType(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.CACHE_CONTROL, NO_STORE);
    ApiExceptionHandler.addRateLimit(builder, outcome.rateLimit());
    if (outcome.retryAfterSeconds() != null) {
      builder.header(HttpHeaders.RETRY_AFTER, Integer.toString(outcome.retryAfterSeconds()));
    }
    return builder.body(outcome.round());
  }

  @GetMapping("/rounds/latest")
  public ResponseEntity<RoundResponse> getLatestRound(
      @AuthenticationPrincipal PlayerPrincipal principal, @PathVariable String gameId) {
    Optional<RoundResponse> latest = roundService.getLatest(principal.playerId(), gameId);
    if (latest.isEmpty()) {
      return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, NO_STORE).build();
    }
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
        .body(latest.get());
  }

  @GetMapping("/rounds/{roundId}")
  public ResponseEntity<RoundResponse> getRound(
      @AuthenticationPrincipal PlayerPrincipal principal,
      @PathVariable String gameId,
      @PathVariable String roundId) {
    RoundResponse response = roundService.getRound(principal.playerId(), gameId, roundId);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
        .body(response);
  }
}
