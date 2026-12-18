package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.slot.testsupport.ControllableWalletPort;
import com.gnovoab.casino.slot.testsupport.IntegrationJwksServer;
import com.gnovoab.casino.slot.testsupport.MutableClock;
import com.gnovoab.casino.slot.testsupport.SlotApiTestConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Import(SlotApiTestConfig.class)
@DisplayName("Auth JWKS outage — fail-closed 503 with zero DB/wallet side effects")
class AuthJwksOutageIntegrationTest {

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
    registry.add("slot.auth.jwks-url", () -> "http://127.0.0.1:1/.well-known/jwks.json");
    registry.add("slot.auth.connect-timeout-ms", () -> "100");
    registry.add("slot.auth.read-timeout-ms", () -> "100");
    registry.add("slot.auth.startup-prefetch-enabled", () -> "false");
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private MutableClock clock;
  @Autowired private ControllableWalletPort wallet;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private MeterRegistry meterRegistry;

  @BeforeEach
  void setUp() {
    jdbc.update("DELETE FROM game_rounds");
    wallet.reset();
  }

  private String validToken(UUID player) {
    return IntegrationJwksServer.get().signValidToken(player, clock.instant().getEpochSecond());
  }

  @Test
  @DisplayName("Valid token fails closed with 503 SERVICE_UNAVAILABLE when JWKS is unreachable")
  void jwksOutageFailsClosed503() throws Exception {
    UUID player = UUID.randomUUID();
    String token = validToken(player);
    mockMvc
        .perform(
            get("/v1/slots/classic-3reel/config")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("X-Correlation-Id", "corr-outage-1"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("X-Correlation-Id", "corr-outage-1"))
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
        .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
        .andExpect(jsonPath("$.status").value(503))
        .andExpect(
            content()
                .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(token))));

    mockMvc
        .perform(
            post("/v1/slots/classic-3reel/rounds")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "spin-outage-0001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"coinValueMinorUnits\":20}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"));

    assertThat(wallet.wagerCalls()).isZero();
    assertThat(wallet.payoutCalls()).isZero();
    Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM game_rounds", Integer.class);
    assertThat(rows).isZero();
    assertThat(
            meterRegistry.get("slot.jwks.requests").tag("outcome", "unavailable").counter().count())
        .isGreaterThanOrEqualTo(1.0);
  }

  @Test
  @DisplayName("Missing token still returns 401 UNAUTHORIZED during a JWKS outage")
  void missingTokenStill401() throws Exception {
    mockMvc
        .perform(get("/v1/slots/classic-3reel/config"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    mockMvc
        .perform(
            get("/v1/slots/classic-3reel/config")
                .header(HttpHeaders.AUTHORIZATION, "Bearer malformed"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    assertThat(wallet.wagerCalls()).isZero();
  }

  @Test
  @DisplayName("Correlation id fallback is a UUID and echoed on outage responses")
  void invalidCorrelationFallsBackToUuid() throws Exception {
    UUID player = UUID.randomUUID();
    mockMvc
        .perform(
            get("/v1/slots/classic-3reel/config")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken(player))
                .header("X-Correlation-Id", "invalid value!"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("X-Correlation-Id", matchesPattern("^[0-9a-f-]{36}$")));
  }
}
