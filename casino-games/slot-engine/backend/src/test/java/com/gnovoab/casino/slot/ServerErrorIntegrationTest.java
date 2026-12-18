package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.slot.round.persistence.RoundPersistence;
import com.gnovoab.casino.slot.testsupport.IntegrationJwksServer;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@DisplayName("Server errors — non-leaking 503 catch-all and secure ERROR dispatch")
class ServerErrorIntegrationTest {

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
    registry.add("slot.auth.jwks-url", () -> IntegrationJwksServer.get().url());
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private Clock clock;

  @SuppressWarnings("NullAway.Init")
  @MockitoBean
  private RoundPersistence roundPersistence;

  @BeforeEach
  void setUp() {
    IntegrationJwksServer.get().setStatusOverride(200);
    IntegrationJwksServer.get().setConditional304(true);
    IntegrationJwksServer.get().resetCounters();
  }

  private String bearer(UUID player) {
    return "Bearer "
        + IntegrationJwksServer.get().signValidToken(player, clock.instant().getEpochSecond());
  }

  @Test
  @DisplayName(
      "Unexpected persistence RuntimeException returns static 503 ProblemDetail with headers")
  void unhandledPersistenceFailureReturnsNonLeaking503() throws Exception {
    when(roundPersistence.createOrLookup(
            any(),
            anyString(),
            anyString(),
            anyString(),
            anyLong(),
            anyLong(),
            any(),
            any(),
            anyString(),
            any()))
        .thenThrow(new DataAccessResourceFailureException("db down secret-jdbc-detail"));
    UUID player = UUID.randomUUID();
    mockMvc
        .perform(
            post("/v1/slots/classic-3reel/rounds")
                .header(HttpHeaders.AUTHORIZATION, bearer(player))
                .header("Idempotency-Key", "spin-error-0001")
                .header("X-Correlation-Id", "corr-500-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"coinValueMinorUnits\":20}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("X-Correlation-Id", "corr-500-1"))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
        .andExpect(jsonPath("$.status").value(503))
        .andExpect(
            jsonPath("$.type").value("https://casino.gnovoab.com/errors/service-unavailable"))
        .andExpect(
            content().string(org.hamcrest.Matchers.not(containsString("secret-jdbc-detail"))))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        containsString("DataAccessResourceFailureException"))));
  }

  @Test
  @DisplayName("Direct external /error remains protected with 401")
  void directErrorPathStaysProtected() throws Exception {
    mockMvc
        .perform(get("/error"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
  }

  @Test
  @DisplayName("Servlet ERROR dispatch is permitted and not masked as 401")
  void errorDispatchIsNotMaskedAs401() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                get("/error")
                    .with(request -> {
                      request.setDispatcherType(DispatcherType.ERROR);
                      request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500);
                      request.setAttribute(
                          RequestDispatcher.ERROR_REQUEST_URI, "/v1/slots/classic-3reel/config");
                      return request;
                    }))
            .andReturn();
    int status = result.getResponse().getStatus();
    assertThat(status).isNotEqualTo(401);
    assertThat(result.getResponse().getContentAsString())
        .doesNotContain("\"errorCode\":\"UNAUTHORIZED\"");
  }

  @Test
  @DisplayName("Malformed Bearer on permitted non-API path is ignored and health stays 200")
  void malformedBearerOnHealthIsIgnored() throws Exception {
    mockMvc
        .perform(get("/actuator/health").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }
}
