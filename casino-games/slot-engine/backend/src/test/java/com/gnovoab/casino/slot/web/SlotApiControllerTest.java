package com.gnovoab.casino.slot.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.slot.auth.PlayerPrincipal;
import com.gnovoab.casino.slot.round.CreateRoundOutcome;
import com.gnovoab.casino.slot.round.GameConfigResponse;
import com.gnovoab.casino.slot.round.RoundResponse;
import com.gnovoab.casino.slot.round.RoundService;
import com.gnovoab.casino.slot.round.RoundStatus;
import com.gnovoab.casino.slot.shared.RateLimitSnapshot;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@DisplayName("SlotApiController — thin REST adapter, headers, and status mapping")
class SlotApiControllerTest {

  private static final Instant T0 = Instant.parse("2026-12-17T12:00:00Z");

  private final RoundService roundService = mock(RoundService.class);
  private final SlotApiController controller = new SlotApiController(roundService);
  private final PlayerPrincipal principal = new PlayerPrincipal(UUID.randomUUID());

  private RoundResponse roundResponse(RoundStatus status) {
    return new RoundResponse(
        UUID.randomUUID(),
        "classic-3reel",
        status,
        null,
        null,
        null,
        new BigDecimal("1.00"),
        null,
        null,
        null,
        "PLAY",
        null,
        T0,
        null);
  }

  @Test
  @DisplayName("GET config returns 200 JSON with private max-age=60 caching")
  void getConfigReturnsCachedJson() {
    GameConfigResponse config =
        new GameConfigResponse(
            "classic-3reel",
            "Classic 3-Reel",
            "desc",
            "classic-3reel",
            "1.0.0",
            "FIXED_PAYLINES",
            9600,
            5L,
            new GameConfigResponse.GridDimensions(3, List.of(3, 3, 3)),
            List.of(),
            List.of(),
            List.of(),
            List.of(20L),
            20L,
            100L,
            500L,
            100L,
            new GameConfigResponse.PresentationView("theme", 1));
    when(roundService.getConfig("classic-3reel")).thenReturn(config);

    ResponseEntity<GameConfigResponse> response = controller.getConfig(principal, "classic-3reel");

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
        .isEqualTo("private, max-age=60");
    assertThat(response.getBody()).isSameAs(config);
  }

  @Test
  @DisplayName("POST rounds maps 200/202 bodies, no-store, rate-limit, and Retry-After headers")
  void createRoundMapsHeaders() {
    UUID playerId = principal.playerId();
    CreateRoundOutcome outcome200 =
        new CreateRoundOutcome(
            roundResponse(RoundStatus.SETTLED), 200, null, new RateLimitSnapshot(120, 119, 60));
    when(roundService.createRound(playerId, "classic-3reel", "idem-key-1", "{\"x\":1}"))
        .thenReturn(outcome200);

    ResponseEntity<RoundResponse> response200 =
        controller.createRound(principal, "classic-3reel", "idem-key-1", "{\"x\":1}");
    assertThat(response200.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response200.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response200.getHeaders().getFirst("RateLimit-Limit")).isEqualTo("120");
    assertThat(response200.getHeaders().getFirst("RateLimit-Remaining")).isEqualTo("119");
    assertThat(response200.getHeaders().getFirst("RateLimit-Reset")).isEqualTo("60");
    assertThat(response200.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isNull();
    assertThat(response200.getBody()).isSameAs(outcome200.round());

    CreateRoundOutcome outcome202 =
        new CreateRoundOutcome(
            roundResponse(RoundStatus.WAGER_UNKNOWN), 202, 2, new RateLimitSnapshot(120, 118, 30));
    when(roundService.createRound(playerId, "classic-3reel", "idem-key-2", null))
        .thenReturn(outcome202);
    ResponseEntity<RoundResponse> response202 =
        controller.createRound(principal, "classic-3reel", "idem-key-2", null);
    assertThat(response202.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    assertThat(response202.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
    assertThat(response202.getHeaders().getFirst("RateLimit-Remaining")).isEqualTo("118");
    verify(roundService).createRound(playerId, "classic-3reel", "idem-key-2", null);
  }

  @Test
  @DisplayName("GET latest maps empty to 204 no-store and present to 200 JSON no-store")
  void getLatestMapsNoContentAndJson() {
    UUID playerId = principal.playerId();
    when(roundService.getLatest(playerId, "classic-3reel")).thenReturn(Optional.empty());
    ResponseEntity<RoundResponse> empty = controller.getLatestRound(principal, "classic-3reel");
    assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(empty.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");

    RoundResponse existing = roundResponse(RoundStatus.SETTLED);
    when(roundService.getLatest(playerId, "classic-3reel")).thenReturn(Optional.of(existing));
    ResponseEntity<RoundResponse> found = controller.getLatestRound(principal, "classic-3reel");
    assertThat(found.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(found.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    assertThat(found.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(found.getBody()).isSameAs(existing);
  }

  @Test
  @DisplayName("GET round returns 200 JSON no-store")
  void getRoundReturnsJsonNoStore() {
    UUID playerId = principal.playerId();
    RoundResponse existing = roundResponse(RoundStatus.SETTLED);
    when(roundService.getRound(playerId, "classic-3reel", "round-1")).thenReturn(existing);
    ResponseEntity<RoundResponse> response =
        controller.getRound(principal, "classic-3reel", "round-1");
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    assertThat(response.getBody()).isSameAs(existing);
  }
}
