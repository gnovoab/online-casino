package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.security.KeyPair;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(
    properties = {"casino.security.internal-services.clients.virtual-football.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Missing key isolation: enabled client without key is UNAVAILABLE while casino works")
class InternalUnavailableClientIntegrationTest {

  private static final KeyPair FOOTBALL_KEY = ServiceJwtTestSupport.generateKeyPair();

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    registry.add(
        "casino.security.internal-services.clients.slot-engine.keys.slot-engine-2026-01", () -> "");
    registry.add(
        "casino.security.internal-services.clients.virtual-football.keys.virtual-football-2026-01",
        () -> ServiceJwtTestSupport.publicPem(FOOTBALL_KEY));
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private DataSource dataSource;

  @Test
  @DisplayName("Missing slot-engine key keeps startup up; slot token is 503 while football works")
  void missingKeyClientUnavailableButAppStarts() throws Exception {
    String slotToken =
        ServiceJwtTestSupport.signServiceToken(
            InternalSecurityTestTokens.SERVICE_KEY,
            "slot-engine-2026-01",
            "slot-engine",
            Instant.now().getEpochSecond(),
            null);
    String footballToken =
        ServiceJwtTestSupport.signServiceToken(
            FOOTBALL_KEY,
            "virtual-football-2026-01",
            "virtual-football",
            Instant.now().getEpochSecond(),
            null);
    long players = count("players");
    long wallets = count("wallets");
    long ledger = count("ledger_entries");

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + slotToken)
                .header("Idempotency-Key", "wager:slot-unavailable")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));

    // The other active client still authenticates and reaches the controller game-id guard.
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + footballToken)
                .header("Idempotency-Key", "wager:football-active")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));

    assertThat(count("players")).isEqualTo(players);
    assertThat(count("wallets")).isEqualTo(wallets);
    assertThat(count("ledger_entries")).isEqualTo(ledger);
  }

  private long count(String table) {
    Long value =
        new JdbcTemplate(dataSource).queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    return value == null ? 0L : value;
  }
}
