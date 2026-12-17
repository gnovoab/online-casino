package com.gnovoab.virtualsports.football.sportsbook.web;

import com.gnovoab.virtualsports.football.sportsbook.auth.AuthenticatedPlayer;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetPage;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetQueryService;
import com.gnovoab.virtualsports.football.sportsbook.bet.BetStatus;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlaceBetRequest;
import com.gnovoab.virtualsports.football.sportsbook.bet.PlacementResult;
import com.gnovoab.virtualsports.football.sportsbook.bet.placement.BetPlacementService;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookApiException;
import com.gnovoab.virtualsports.football.sportsbook.shared.SportsbookErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated player single-bet placement and ownership-scoped bet reads. */
@RestController
@RequestMapping("/v1/bets")
@Tag(name = "Bets")
public class BetsController {

  private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[\\x21-\\x7E]{8,128}$");
  private static final Pattern UUID_PATTERN =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

  private final BetPlacementService placementService;
  private final BetQueryService queryService;
  private final PlaceBetRequestParser requestParser;

  public BetsController(
      BetPlacementService placementService,
      BetQueryService queryService,
      PlaceBetRequestParser requestParser) {
    this.placementService = placementService;
    this.queryService = queryService;
    this.requestParser = requestParser;
  }

  @PostMapping
  @Operation(
      summary = "Place a play-money single bet with client idempotency and honest final state")
  public ResponseEntity<BetResponse> placeBet(
      Authentication authentication,
      HttpServletRequest request,
      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) byte[] body) {
    UUID playerId = playerId(authentication);
    if (idempotencyKey == null || !IDEMPOTENCY_KEY_PATTERN.matcher(idempotencyKey).matches()) {
      throw SportsbookApiException.validationWithDetail(
          "Invalid or missing Idempotency-Key header.", List.of());
    }
    PlaceBetRequest placeBetRequest = requestParser.parse(body);
    PlacementResult result =
        placementService.place(
            playerId, idempotencyKey, placeBetRequest, WebCallContextFactory.from(request));
    HttpStatus status =
        switch (result.disposition()) {
          case CREATED -> HttpStatus.CREATED;
          case REPLAYED -> HttpStatus.OK;
          case PENDING -> HttpStatus.ACCEPTED;
        };
    return ResponseEntity.status(status).body(BetResponse.from(result.bet()));
  }

  @GetMapping
  @Operation(summary = "List the authenticated player's bet history with honest states")
  public BetPageResponse listBets(
      Authentication authentication,
      @RequestParam(required = false) String status,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(defaultValue = "20") int pageSize) {
    UUID playerId = playerId(authentication);
    if (page < 0) {
      throw SportsbookApiException.validation("page", "must be greater than or equal to 0");
    }
    if (pageSize < 1 || pageSize > 100) {
      throw SportsbookApiException.validation("pageSize", "must be between 1 and 100");
    }
    BetStatus statusFilter = null;
    if (status != null) {
      if (status.isBlank()) {
        throw SportsbookApiException.validation("status", "must be a valid BetStatus");
      }
      try {
        statusFilter = BetStatus.valueOf(status);
      } catch (IllegalArgumentException ex) {
        throw SportsbookApiException.validation("status", "must be a valid BetStatus");
      }
    }
    BetPage result = queryService.listBets(playerId, statusFilter, page, pageSize);
    List<BetResponse> items = result.items().stream().map(BetResponse::from).toList();
    return new BetPageResponse(
        items, result.page(), result.pageSize(), result.totalItems(), result.totalPages());
  }

  @GetMapping("/{betId}")
  @Operation(summary = "Get one authenticated player's bet with honest state")
  public BetResponse getBet(Authentication authentication, @PathVariable String betId) {
    UUID playerId = playerId(authentication);
    if (!UUID_PATTERN.matcher(betId).matches()) {
      throw SportsbookApiException.validation("betId", "must be a valid UUID");
    }
    UUID parsedBetId = UUID.fromString(betId);
    return BetResponse.from(queryService.getBet(playerId, parsedBetId));
  }

  private static UUID playerId(Authentication authentication) {
    if (authentication != null
        && authentication.getPrincipal() instanceof AuthenticatedPlayer player) {
      return player.playerId();
    }
    throw new SportsbookApiException(SportsbookErrorCode.UNAUTHORIZED);
  }
}
