package com.gnovoab.casino.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@DisplayName("Internal Security Dual-Chain Isolation Tests (AC-WG-9, AC-WG-14, TM-H1..H5, TM-M5)")
class InternalSecurityChainWebMvcTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @DynamicPropertySource
  static void registerProperties(DynamicPropertyRegistry registry) {
    InternalSecurityTestTokens.registerTestKey(registry);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtService jwtService;

  @Test
  @DisplayName("Unauthenticated /v1/internal/** fails 401 ProblemDetail with no-store and no CORS")
  void unauthenticatedInternalRequestReturns401() throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                get("/v1/internal/wallets/" + UUID.randomUUID() + "/ledger-entries")
                    .queryParam("externalReferenceId", "round-001")
                    .queryParam("type", "WAGER")
                    .queryParam("gameId", "classic-3reel")
                    .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
            .andExpect(jsonPath("$.status").value(401))
            .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"))
            .andReturn();
    assertThat(result.getResponse().getContentAsString()).doesNotContain("Token");
  }

  @Test
  @DisplayName("Player RS256 JWT (aud=casino-api) is rejected 401 on /v1/internal/**")
  void playerJwtRejectedOnInternalChain() throws Exception {
    String playerToken = jwtService.issueAccessToken(UUID.randomUUID(), "player_user");

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + playerToken)
                .header("Idempotency-Key", "wager:round-001")
                .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("Known disabled client returns 503 SERVICE_UNAVAILABLE with no-store and no CORS")
  void disabledClientTokenReturns503() throws Exception {
    String token =
        InternalSecurityTestTokens.tokenFor(
            InternalSecurityTestTokens.SERVICE_KEY, "virtual-football-2026-01", "virtual-football");
    mockMvc
        .perform(
            post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "wager:disabled-client")
                .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"round-001\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
        .andExpect(jsonPath("$.status").value(503))
        .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"));
  }

  @Test
  @DisplayName("Service JWT is rejected on player route /v1/wallets/me with 401")
  void serviceJwtRejectedOnPlayerChain() throws Exception {
    mockMvc
        .perform(
            get("/v1/wallets/me")
                .header(
                    HttpHeaders.AUTHORIZATION,
                    "Bearer " + InternalSecurityTestTokens.validServiceToken()))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName("Valid service JWT reaches internal chain; unknown route returns 404 with no-store")
  void validServiceJwtPassesInternalChain() throws Exception {
    mockMvc
        .perform(
            get("/v1/internal/wallets/" + UUID.randomUUID() + "/unknown")
                .header(
                    HttpHeaders.AUTHORIZATION,
                    "Bearer " + InternalSecurityTestTokens.validServiceToken()))
        .andExpect(status().isNotFound())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
  }

  @Test
  @DisplayName("CORS preflight OPTIONS on internal route emits zero Access-Control-Allow-* headers")
  void corsPreflightInternalHasNoCorsHeaders() throws Exception {
    mockMvc
        .perform(
            options("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(
                    HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization,Idempotency-Key"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS));
  }

  @Test
  @DisplayName("Direct external GET /error is denied 401 (ERROR dispatch permit is not external)")
  void directExternalErrorRouteRequiresAuthentication() throws Exception {
    mockMvc
        .perform(get("/error"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @Test
  @DisplayName(
      "Pre-DB allowedGameIds guard returns identical 403 for existing and non-existent players")
  void unauthorizedGameIdReturns403BeforeDb() throws Exception {
    String token = InternalSecurityTestTokens.validServiceToken();
    String body =
        "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"round-001\"}";

    for (String playerId :
        new String[] {UUID.randomUUID().toString(), "00000000-0000-0000-0000-000000000001"}) {
      mockMvc
          .perform(
              post("/v1/internal/wallets/" + playerId + "/wagers")
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                  .header("Idempotency-Key", "wager:round-001")
                  .header(HttpHeaders.ORIGIN, CorsProperties.DEFAULT_ALLOWED_ORIGIN)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(body))
          .andExpect(status().isForbidden())
          .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
          .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
          .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
          .andExpect(header().exists("RateLimit-Limit"))
          .andExpect(jsonPath("$.status").value(403))
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
    }
  }

  @Test
  @DisplayName("Malformed X-Correlation-Id is replaced with a fresh UUID, never 400")
  void malformedCorrelationIdIsReplacedAndNeverRejected() throws Exception {
    String token = InternalSecurityTestTokens.validServiceToken();
    MvcResult result =
        mockMvc
            .perform(
                post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", "wager:round-001")
                    .header("X-Correlation-Id", "bad correlation value")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"amount\":2.50,\"gameId\":\"blackjack\",\"externalReferenceId\":\"round-001\"}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"))
            .andReturn();
    String correlationId = result.getResponse().getHeader("X-Correlation-Id");
    assertThat(correlationId).isNotNull().isNotEqualTo("bad correlation value");
    assertThat(UUID.fromString(correlationId)).isNotNull();
  }

  @Test
  @DisplayName("Request body above 8 KB returns 413 PAYLOAD_TOO_LARGE with no-store before binding")
  void oversizedBodyReturns413() throws Exception {
    MockHttpServletRequestBuilder request =
        post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
            .header(
                HttpHeaders.AUTHORIZATION,
                "Bearer " + InternalSecurityTestTokens.validServiceToken())
            .header("Idempotency-Key", "wager:round-001")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"pad\":\"" + "a".repeat(8190) + "\"}");

    mockMvc
        .perform(request)
        .andExpect(status().isPayloadTooLarge())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("PAYLOAD_TOO_LARGE"))
        .andExpect(
            jsonPath("$.detail").value("Request body exceeds maximum allowed size of 8192 bytes."));
  }

  @Test
  @DisplayName("Malformed UUID, missing headers/params, and malformed JSON map to leak-free 400")
  void validationErrorsAreLeakFree400() throws Exception {
    String token = InternalSecurityTestTokens.validServiceToken();
    String validBody =
        "{\"amount\":2.50,\"gameId\":\"classic-3reel\",\"externalReferenceId\":\"round-001\"}";

    mockMvc
        .perform(
            post("/v1/internal/wallets/not-a-uuid/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "wager:round-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody))
        .andExpect(status().isBadRequest())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("not-a-uuid"))))
        .andExpect(
            content()
                .string(
                    org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString(
                            "MethodArgumentTypeMismatchException"))));

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(validBody))
        .andExpect(status().isBadRequest())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.detail").value("A required request header is missing."));

    mockMvc
        .perform(
            get("/v1/internal/wallets/" + UUID.randomUUID() + "/ledger-entries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .queryParam("externalReferenceId", "round-001")
                .queryParam("gameId", "classic-3reel"))
        .andExpect(status().isBadRequest())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.detail").value("A required query parameter is missing."));

    mockMvc
        .perform(
            post("/v1/internal/wallets/" + UUID.randomUUID() + "/wagers")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("Idempotency-Key", "wager:round-001")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":"))
        .andExpect(status().isBadRequest())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
        .andExpect(jsonPath("$.detail").value("Request body is missing or malformed."));

    mockMvc
        .perform(
            get("/v1/internal/wallets/" + UUID.randomUUID() + "/ledger-entries")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .queryParam("externalReferenceId", "round-001")
                .queryParam("type", "DEPOSIT")
                .queryParam("gameId", "classic-3reel"))
        .andExpect(status().isBadRequest())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
  }
}
