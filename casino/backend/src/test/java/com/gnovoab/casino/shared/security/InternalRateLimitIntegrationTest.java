package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.wallet.service.WalletTransactionService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
      "casino.security.internal-services.wager-rate-limit-per-minute=2",
      "casino.security.internal-services.payout-rate-limit-per-minute=2",
      "casino.security.internal-services.refund-rate-limit-per-minute=2",
      "casino.security.internal-services.lookup-rate-limit-per-minute=2"
    })
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Internal Per-Service Rate-Limit Integration Tests (TM-M1)")
class InternalRateLimitIntegrationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalSecurityTestTokens.registerTestKey(registry);
  }

  @Autowired private MockMvc mockMvc;

  @Test
  @DisplayName("WAGER budget exhaustion returns 429 + Retry-After while PAYOUT budget stays open")
  void wagerBudgetIsolatedFromPayoutBudget() throws Exception {
    String token = InternalSecurityTestTokens.validServiceToken();
    String playerId = UUID.randomUUID().toString();
    String body =
        "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"round-001\"}";

    for (int i = 0; i < 2; i++) {
      mockMvc
          .perform(
              post("/v1/internal/wallets/" + playerId + "/wagers")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header("Idempotency-Key", "wager:round-001")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isForbidden())
          .andExpect(header().string("RateLimit-Limit", "2"));
    }

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + playerId + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "wager:round-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
        .andExpect(header().string("RateLimit-Remaining", "0"))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + playerId + "/payouts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "payout:round-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isForbidden())
        .andExpect(header().string("RateLimit-Limit", "2"))
        .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));

    // REFUND budget is isolated: two requests allowed, third 429, PAYOUT remains open.
    String refundBody =
        "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"round-001\",\"reason\":\"VOID\"}";
    Logger serviceLogger = (Logger) LoggerFactory.getLogger(WalletTransactionService.class);
    Logger auditLogger = (Logger) LoggerFactory.getLogger(InternalRefundAuditFilter.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(serviceLogger.getLoggerContext());
    appender.start();
    serviceLogger.addAppender(appender);
    auditLogger.addAppender(appender);
    try {
      for (int i = 0; i < 2; i++) {
        mockMvc
            .perform(
                post("/v1/internal/wallets/" + playerId + "/refunds")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", "refund:round-001")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(refundBody))
            .andExpect(status().isForbidden())
            .andExpect(header().string("RateLimit-Limit", "2"))
            .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      }
      mockMvc
          .perform(
              post("/v1/internal/wallets/" + playerId + "/refunds")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header("Idempotency-Key", "refund:round-001")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(refundBody))
          .andExpect(status().isTooManyRequests())
          .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
          .andExpect(header().string("RateLimit-Remaining", "0"))
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(jsonPath("$.errorCode").value("RATE_LIMIT_EXCEEDED"));

      ObjectMapper mapper = new ObjectMapper();
      List<JsonNode> audits = new ArrayList<>();
      for (ILoggingEvent event : appender.list) {
        String message = event.getFormattedMessage();
        if (message.startsWith("{")) {
          JsonNode audit = mapper.readTree(message);
          audits.add(audit);
          assertThat(audit.get("transactionType").asText()).isEqualTo("REFUND");
          assertThat(audit.get("refundReason").asText()).isEqualTo("invalid");
          assertThat(audit.get("gameId").asText()).isEqualTo("invalid");
          assertThat(audit.get("externalReferenceId").isNull()).isTrue();
          assertThat(audit.get("transactionId").isNull()).isTrue();
          assertThat(message)
              .doesNotContain(token)
              .doesNotContain("Bearer")
              .doesNotContain(playerId)
              .doesNotContain("blackjack")
              .doesNotContain("round-001");
        }
      }
      assertThat(audits).hasSize(3);
      assertThat(audits.get(0).get("outcome").asText()).isEqualTo("game_access_denied");
      assertThat(audits.get(1).get("outcome").asText()).isEqualTo("game_access_denied");
      assertThat(audits.get(2).get("outcome").asText()).isEqualTo("rate_limit_exceeded");
    } finally {
      serviceLogger.detachAppender(appender);
      auditLogger.detachAppender(appender);
      appender.stop();
    }
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + playerId + "/payouts")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "payout:round-002")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isForbidden())
        .andExpect(header().string("RateLimit-Limit", "2"))
        .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
  }
}
