package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("OpenAPI Contract & Springdoc Group Exclusion Tests (TM-M5, AC-WG-10)")
class OpenApiContractTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Test
  @DisplayName("Public /v3/api-docs excludes /v1/internal/** and exposes history fields")
  void publicDocsExcludeInternalAndExposeHistory() throws Exception {
    MvcResult result =
        mockMvc
            .perform(get("/v3/api-docs"))
            .andExpect(status().isOk())
            .andExpect(
                jsonPath("$.paths['/v1/wallets/me/transactions'].get.operationId")
                    .value("listMyTransactions"))
            .andReturn();
    String body = result.getResponse().getContentAsString();
    assertThat(body).doesNotContain("/v1/internal/");
    assertThat(body).contains("WAGER");
    assertThat(body).contains("PAYOUT");
    assertThat(body).contains("REFUND");
    assertThat(body).contains("gameId");
    assertThat(body).contains("externalReferenceId");

    mockMvc
        .perform(get("/v3/api-docs/public"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.paths['/v1/wallets/me/transactions'].get.operationId")
                .value("listMyTransactions"));
  }

  @Test
  @DisplayName(
      "Internal spec file documents WAGER/PAYOUT/lookup/JWKS and public spec stays player-only")
  void openApiSpecFilesMatchSplitContract() throws Exception {
    Path internal = Path.of("../openapi-internal-wallet.yaml");
    Path publicSpec = Path.of("../openapi-phase-1.yaml");
    assertThat(Files.exists(internal)).as("internal OpenAPI spec %s must exist", internal).isTrue();
    assertThat(Files.exists(publicSpec))
        .as("public OpenAPI spec %s must exist", publicSpec)
        .isTrue();
    String internalYaml = Files.readString(internal);
    String publicYaml = Files.readString(publicSpec);
    assertThat(internalYaml)
        .contains("/v1/internal/wallets/{playerId}/wagers")
        .contains("/v1/internal/wallets/{playerId}/payouts")
        .contains("/v1/internal/wallets/{playerId}/refunds")
        .contains("/v1/internal/wallets/{playerId}/ledger-entries")
        .contains("/.well-known/jwks.json")
        .contains("InternalRefundRequest")
        .contains("refundGameWager")
        .contains("SETTLEMENT_CONFLICT")
        .contains("REFUND_EXCEEDS_WAGER")
        .contains("REFUND_WINDOW_EXPIRED");
    assertThat(publicYaml)
        .doesNotContain("/v1/internal/")
        .doesNotContain("/.well-known/jwks.json")
        .contains("enum: [DEPOSIT, WITHDRAWAL, WAGER, PAYOUT, REFUND]")
        .contains("externalReferenceId:");
  }
}
