package com.gnovoab.casino.player.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gnovoab.casino.player.domain.SelfExclusionDuration;
import com.gnovoab.casino.player.domain.SelfExclusionRequest;
import com.gnovoab.casino.player.domain.SelfExclusionResponse;
import com.gnovoab.casino.player.service.SelfExclusionService;
import com.gnovoab.casino.shared.security.AuthenticatedPlayer;
import com.gnovoab.casino.shared.security.JwtProperties;
import com.gnovoab.casino.shared.security.RefreshCookieSupport;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@DisplayName("SelfExclusionController Unit Tests")
class SelfExclusionControllerTest {

  private SelfExclusionService selfExclusionService;
  private SelfExclusionController controller;

  @BeforeEach
  void setUp() {
    selfExclusionService = mock(SelfExclusionService.class);
    RefreshCookieSupport refreshCookieSupport =
        new RefreshCookieSupport(new JwtProperties(null, null, 900L, 7L, null, null, true, null));
    controller = new SelfExclusionController(selfExclusionService, refreshCookieSupport);
  }

  @Test
  @DisplayName(
      "AC-SE-1 & ADR-005: selfExclude returns 201 Created with response body and ClearCookie header")
  void selfExcludeReturns201WithClearCookie() {
    UUID playerId = UUID.randomUUID();
    AuthenticatedPlayer principal = new AuthenticatedPlayer(playerId, "jane_doe");
    SelfExclusionRequest request =
        new SelfExclusionRequest(SelfExclusionDuration.SIX_MONTHS, "StrongPass123!");
    SelfExclusionResponse expected =
        new SelfExclusionResponse(
            UUID.randomUUID(),
            SelfExclusionDuration.SIX_MONTHS,
            Instant.parse("2026-12-11T10:35:00Z"),
            Instant.parse("2027-06-11T10:35:00Z"));
    when(selfExclusionService.selfExclude(playerId, request)).thenReturn(expected);

    ResponseEntity<SelfExclusionResponse> response = controller.selfExclude(principal, request);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.getBody()).isEqualTo(expected);
    assertThat(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE))
        .contains("__Secure-casino_rt=")
        .contains("Max-Age=0")
        .contains("Path=/v1/auth")
        .contains("HttpOnly")
        .contains("Secure")
        .contains("SameSite=Strict")
        .doesNotContain("Domain=");
    verify(selfExclusionService).selfExclude(playerId, request);
  }
}
