package com.gnovoab.casino.shared.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(
    properties = {
      "casino.security.internal-services.wager-rate-limit-per-minute=20",
      "casino.security.internal-services.payout-rate-limit-per-minute=20",
      "casino.security.internal-services.lookup-rate-limit-per-minute=2"
    })
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Internal LOOKUP Rate-Limit Budget Integration Tests (AC-WG-20, TM-M1)")
class InternalLookupRateLimitIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalSecurityTestTokens.registerTestKey(registry);
  }

  @Autowired private MockMvc mockMvc;

  @Test
  @DisplayName("LOOKUP budget 429s independently while WAGER/PAYOUT budgets remain open")
  void lookupBudgetIsolatedFromWagerAndPayout() throws Exception {
    String token = InternalSecurityTestTokens.validServiceToken();
    String playerId = UUID.randomUUID().toString();
    String lookupPath = "/v1/internal/wallets/" + playerId + "/ledger-entries";

    for (int i = 0; i < 2; i++) {
      mockMvc
          .perform(
              get(lookupPath)
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .queryParam("externalReferenceId", "round-001")
                  .queryParam("type", "WAGER")
                  .queryParam("gameId", "classic-3reel"))
          .andExpect(status().isNotFound())
          .andExpect(header().string("RateLimit-Limit", "2"))
          .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND"));
    }

    mockMvc
        .perform(
            get(lookupPath)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .queryParam("externalReferenceId", "round-001")
                .queryParam("type", "WAGER")
                .queryParam("gameId", "classic-3reel"))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));

    // WAGER and PAYOUT budgets for the same service remain unaffected.
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + playerId + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "wager:round-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isForbidden())
        .andExpect(header().string("RateLimit-Limit", "20"))
        .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + playerId + "/payouts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "payout:round-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isForbidden())
        .andExpect(header().string("RateLimit-Limit", "20"))
        .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
  }
}
