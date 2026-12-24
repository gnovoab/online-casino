package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
    properties = {
      "casino.security.internal-services.clients.slot-engine.allowed-operations[0]=wagers",
      "casino.security.internal-services.clients.slot-engine.allowed-operations[1]=payouts",
      "casino.security.internal-services.clients.slot-engine.allowed-operations[2]=ledger-entries",
      "casino.security.internal-services.clients.slot-engine.wager-rate-limit-per-minute=20",
      "casino.security.internal-services.clients.slot-engine.payout-rate-limit-per-minute=1",
      "casino.security.internal-services.clients.slot-engine.lookup-rate-limit-per-minute=20",
      "casino.security.internal-services.clients.slot-engine.refund-rate-limit-per-minute=10",
      "casino.security.internal-services.clients.virtual-football.enabled=true",
      "casino.security.internal-services.clients.virtual-football.allowed-operations[0]=wagers",
      "casino.security.internal-services.clients.virtual-football.allowed-operations[1]=payouts",
      "casino.security.internal-services.clients.virtual-football.allowed-operations[2]=refunds",
      "casino.security.internal-services.clients.virtual-football.allowed-operations[3]=ledger-entries",
      "casino.security.internal-services.clients.virtual-football.wager-rate-limit-per-minute=20",
      "casino.security.internal-services.clients.virtual-football.payout-rate-limit-per-minute=2",
      "casino.security.internal-services.clients.virtual-football.lookup-rate-limit-per-minute=20",
      "casino.security.internal-services.clients.virtual-football.refund-rate-limit-per-minute=10"
    })
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Shared two-client runtime enforcement integration tests (boards #440, #451)")
class InternalRuntimeEnforcementIntegrationTest {

  private static final KeyPair FOOTBALL_KEY = ServiceJwtTestSupport.generateKeyPair();
  private static final String SLOT_KID = "slot-engine-2026-01";
  private static final String FOOTBALL_KID = "virtual-football-2026-01";
  private static final String ORIGIN = "http://localhost:5173";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalSecurityTestTokens.registerTestKey(registry);
    registry.add(
        "casino.security.internal-services.clients.virtual-football.keys.virtual-football-2026-01",
        () -> ServiceJwtTestSupport.publicPem(FOOTBALL_KEY));
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private DataSource dataSource;

  @AfterEach
  void clearContext() {
    org.springframework.security.core.context.SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName(
      "slot-engine token to refunds is denied 403 FORBIDDEN pre-DB and audited as game_access_denied")
  void slotEngineRefundsDeniedPreDb() throws Exception {
    String token = slotToken();
    Logger auditLogger = (Logger) LoggerFactory.getLogger(InternalRefundAuditFilter.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(auditLogger.getLoggerContext());
    appender.start();
    auditLogger.addAppender(appender);
    try {
      assertNoDbEffect(() ->
          mockMvc
              .perform(
                  post(walletPath("/refunds"))
                      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                      .header("Idempotency-Key", "refund:slot-denied")
                      .header(HttpHeaders.ORIGIN, ORIGIN)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(refundBody("classic-3reel")))
              .andExpect(status().isForbidden())
              .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
              .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
              .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
              .andExpect(jsonPath("$.errorCode").value("FORBIDDEN")));
      List<JsonNode> audits = auditEvents(appender);
      assertThat(audits).hasSize(1);
      assertThat(audits.getFirst().get("outcome").asText()).isEqualTo("game_access_denied");
      assertThat(audits.getFirst().get("serviceId").asText()).isEqualTo("slot-engine");
      assertThat(audits.getFirst().get("gameId").asText()).isEqualTo("invalid");
    } finally {
      auditLogger.detachAppender(appender);
      appender.stop();
    }
  }

  @Test
  @DisplayName(
      "virtual-football token reaches allowed refunds endpoint (no DB mutation on unknown player)")
  void footballRefundsAllowed() throws Exception {
    String token = footballToken();
    assertNoDbEffect(() ->
        mockMvc
            .perform(
                post(walletPath("/refunds"))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", "refund:football-allowed")
                    .header(HttpHeaders.ORIGIN, ORIGIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(refundBody("virtual-football")))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND")));
  }

  @Test
  @DisplayName("Allowed routes reach controller game-id deny (403 GAME_ACCESS_DENIED), no DB")
  void allowedRoutesReachGameCheck() throws Exception {
    String slot = slotToken();
    String football = footballToken();
    assertNoDbEffect(() -> {
      mockMvc
          .perform(
              post(walletPath("/wagers"))
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + slot)
                  .header("Idempotency-Key", "wager:slot-wrong-game")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(wagerBody("virtual-football")))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      mockMvc
          .perform(
              post(walletPath("/wagers"))
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + football)
                  .header("Idempotency-Key", "wager:football-wrong-game")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(wagerBody("classic-3reel")))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      mockMvc
          .perform(
              get(walletPath("/ledger-entries"))
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + slot)
                  .queryParam("externalReferenceId", "round-001")
                  .queryParam("type", "WAGER")
                  .queryParam("gameId", "virtual-football"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      mockMvc
          .perform(
              get(walletPath("/ledger-entries"))
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + football)
                  .queryParam("externalReferenceId", "round-001")
                  .queryParam("type", "WAGER")
                  .queryParam("gameId", "classic-3reel"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
    });
  }

  @Test
  @DisplayName(
      "Unknown internal routes are 403 FORBIDDEN for explicit-op clients with no DB effect")
  void unknownInternalRouteForbidden() throws Exception {
    assertNoDbEffect(() -> {
      mockMvc
          .perform(
              post("/v1/internal/wallets/" + UUID.randomUUID() + "/unknown")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + slotToken())
                  .header(HttpHeaders.ORIGIN, ORIGIN))
          .andExpect(status().isForbidden())
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
          .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
      mockMvc
          .perform(
              get("/v1/internal/wallets/" + UUID.randomUUID() + "/unknown")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + footballToken()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
    });
  }

  @Test
  @DisplayName(
      "Per-client rate limits are isolated (slot 1/min vs football 2/min) and 429 has no DB effect")
  void perClientRateLimitIsolation() throws Exception {
    String slot = slotToken();
    String football = footballToken();
    String slotPayoutPath = walletPath("/payouts");
    String footballPayoutPath = walletPath("/payouts");
    assertNoDbEffect(() -> {
      mockMvc
          .perform(
              post(slotPayoutPath)
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + slot)
                  .header("Idempotency-Key", "payout:slot-1")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(wagerBody("virtual-football")))
          .andExpect(status().isForbidden())
          .andExpect(header().string("RateLimit-Limit", "1"))
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      mockMvc
          .perform(
              post(slotPayoutPath)
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + slot)
                  .header("Idempotency-Key", "payout:slot-2")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(wagerBody("virtual-football")))
          .andExpect(status().isTooManyRequests())
          .andExpect(header().string("RateLimit-Limit", "1"))
          .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));

      for (int i = 0; i < 2; i++) {
        mockMvc
            .perform(
                post(footballPayoutPath)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + football)
                    .header("Idempotency-Key", "payout:football-" + i)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(wagerBody("classic-3reel")))
            .andExpect(status().isForbidden())
            .andExpect(header().string("RateLimit-Limit", "2"))
            .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      }
      mockMvc
          .perform(
              post(footballPayoutPath)
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + football)
                  .header("Idempotency-Key", "payout:football-3")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(wagerBody("classic-3reel")))
          .andExpect(status().isTooManyRequests())
          .andExpect(header().string("RateLimit-Limit", "2"))
          .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));
    });
  }

  private static String slotToken() throws Exception {
    return ServiceJwtTestSupport.signServiceToken(
        InternalSecurityTestTokens.SERVICE_KEY,
        SLOT_KID,
        "slot-engine",
        Instant.now().getEpochSecond(),
        null);
  }

  private static String footballToken() throws Exception {
    return ServiceJwtTestSupport.signServiceToken(
        FOOTBALL_KEY, FOOTBALL_KID, "virtual-football", Instant.now().getEpochSecond(), null);
  }

  private static String walletPath(String suffix) {
    return "/v1/internal/wallets/" + UUID.randomUUID() + suffix;
  }

  private static String wagerBody(String gameId) {
    return "{\"amount\":2.50,\"gameId\":\"" + gameId + "\",\"externalReferenceId\":\"round-001\"}";
  }

  private static String refundBody(String gameId) {
    return "{\"amount\":2.50,\"gameId\":\""
        + gameId
        + "\",\"externalReferenceId\":\"round-001\",\"reason\":\"VOID\"}";
  }

  private static List<JsonNode> auditEvents(ListAppender<ILoggingEvent> appender) throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    List<JsonNode> audits = new ArrayList<>();
    for (ILoggingEvent event : appender.list) {
      String message = event.getFormattedMessage();
      if (message.startsWith("{")) {
        audits.add(mapper.readTree(message));
      }
    }
    return audits;
  }

  private long count(String table) {
    Long value =
        new JdbcTemplate(dataSource).queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    return value == null ? 0L : value;
  }

  @FunctionalInterface
  private interface MockAction {
    void run() throws Exception;
  }

  private void assertNoDbEffect(MockAction action) throws Exception {
    long players = count("players");
    long wallets = count("wallets");
    long ledger = count("ledger_entries");
    action.run();
    assertThat(count("players")).isEqualTo(players);
    assertThat(count("wallets")).isEqualTo(wallets);
    assertThat(count("ledger_entries")).isEqualTo(ledger);
  }
}
