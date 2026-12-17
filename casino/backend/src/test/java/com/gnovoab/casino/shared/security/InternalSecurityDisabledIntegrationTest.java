package com.gnovoab.casino.shared.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(properties = {"casino.security.internal-services.enabled=false"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Internal Chain Disabled Fail-Closed Tests (TM-H3)")
class InternalSecurityDisabledIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtService jwtService;

  @Test
  @DisplayName("enabled=false with completely missing Authorization header returns 403 FORBIDDEN")
  void disabledChainMissingAuthorizationFailsClosedWith403() throws Exception {
    mockMvc
        .perform(
            get("/v1/internal/wallets/" + UUID.randomUUID() + "/ledger-entries")
                .queryParam("externalReferenceId", "round-001")
                .queryParam("type", "WAGER")
                .queryParam("gameId", "classic-3reel")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173"))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
  }

  @Test
  @DisplayName("enabled=false denies all /v1/internal/** with 403 FORBIDDEN, never falling through")
  void disabledChainDeniesAllInternalRequests() throws Exception {
    String playerToken = jwtService.issueAccessToken(UUID.randomUUID(), "disabled_user");
    for (String token :
        new String[] {
          "not-a-real-service-jwt", playerToken, InternalSecurityTestTokens.validServiceToken()
        }) {
      mockMvc
          .perform(
              get("/v1/internal/wallets/" + UUID.randomUUID() + "/ledger-entries")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .queryParam("externalReferenceId", "round-001")
                  .queryParam("type", "WAGER")
                  .queryParam("gameId", "classic-3reel"))
          .andExpect(status().isForbidden())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
    }

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-service-jwt")
                .header("Idempotency-Key", "wager:round-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isForbidden())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
  }
}
