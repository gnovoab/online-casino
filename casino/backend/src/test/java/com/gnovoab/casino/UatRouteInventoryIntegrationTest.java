package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gnovoab.casino.shared.security.InternalSecurityProperties;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs the real application under the {@code uat} profile (validator active, so this also proves a
 * valid configuration starts) with the reviewed deployment overrides enabling global internal
 * services and both shared UAT clients (boards #440, #451). The committed application-uat.yml stays
 * wallet-off; the DB URL below only satisfies the validator and is overridden by Testcontainers.
 * JWT and service keys are generated per run and passed as system properties.
 */
@SpringBootTest(
    properties = {
      "DB_URL=jdbc:postgresql://ep-uat-test.eu-west-2.aws.neon.tech/casino?sslmode=verify-full",
      "DB_USER=uat",
      "DB_PASSWORD=uat-test-only",
      "CASINO_ALLOWED_ORIGIN=https://uat.example.test",
      "CASINO_UAT_JWT_ISSUER=https://uat-issuer.example.test",
      "CASINO_UAT_JWT_AUDIENCE=casino-uat-api",
      // 32 zero bytes, base64: valid length for the validator, test-only.
      "IDENTITY_HASH_PEPPER=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
      "casino.security.internal-services.enabled=true",
      "casino.security.internal-services.clients.slot-engine.enabled=true",
      "casino.security.internal-services.clients.virtual-football.enabled=true"
    })
@AutoConfigureMockMvc
@ActiveProfiles("uat")
@Testcontainers
@DisplayName(
    "UAT route inventory and surface posture (boards #241, #440, #451, R-SURF-4, R-PROF-1..7)")
class UatRouteInventoryIntegrationTest {

  private static final Pattern SPEC_PATH = Pattern.compile("^  (/\\S+):\\s*$");
  private static final Pattern SPEC_METHOD =
      Pattern.compile("^    (get|post|put|delete|patch):\\s*$");
  private static final Set<String> NON_SPEC_ROUTES =
      Set.of("GET /.well-known/jwks.json", "* /error");
  private static final Set<String> INTERNAL_WALLET_ROUTES =
      Set.of(
          "POST /v1/internal/wallets/{playerId}/wagers",
          "POST /v1/internal/wallets/{playerId}/payouts",
          "POST /v1/internal/wallets/{playerId}/refunds",
          "GET /v1/internal/wallets/{playerId}/ledger-entries");
  private static final String ALLOWED_ORIGIN = "https://uat.example.test";
  private static final String SLOT_KID = "slot-engine-2026-01";
  private static final String SLOT_ISSUER = "slot-engine";
  private static final String FOOTBALL_KID = "virtual-football-2026-01";
  private static final String FOOTBALL_ISSUER = "virtual-football";
  private static final String INTERNAL_AUDIENCE = "casino-wallet-internal";

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static KeyPair slotKey;
  private static KeyPair footballKey;

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping handlerMapping;

  @Autowired private DataSource dataSource;
  @Autowired private InternalSecurityProperties internalSecurityProperties;

  @BeforeAll
  static void generateKeys() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair playerPair = generator.generateKeyPair();
    slotKey = generator.generateKeyPair();
    footballKey = generator.generateKeyPair();
    System.setProperty("JWT_PRIVATE_KEY_PEM", pem("PRIVATE", playerPair.getPrivate().getEncoded()));
    System.setProperty("JWT_PUBLIC_KEY_PEM", pem("PUBLIC", playerPair.getPublic().getEncoded()));
    System.setProperty(
        "SLOT_ENGINE_PUBLIC_KEY_PEM", pem("PUBLIC", slotKey.getPublic().getEncoded()));
    System.setProperty(
        "VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM", pem("PUBLIC", footballKey.getPublic().getEncoded()));
  }

  @AfterAll
  static void clearKeys() {
    System.clearProperty("JWT_PRIVATE_KEY_PEM");
    System.clearProperty("JWT_PUBLIC_KEY_PEM");
    System.clearProperty("SLOT_ENGINE_PUBLIC_KEY_PEM");
    System.clearProperty("VIRTUAL_FOOTBALL_PUBLIC_KEY_PEM");
  }

  private static String pem(String type, byte[] der) {
    return "-----BEGIN "
        + type
        + " KEY-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
        + "\n-----END "
        + type
        + " KEY-----";
  }

  private static Set<String> specRoutes() throws IOException {
    Set<String> routes = new TreeSet<>();
    String path = null;
    for (String line : Files.readAllLines(Path.of("../openapi-phase-1.yaml"))) {
      Matcher pathMatcher = SPEC_PATH.matcher(line);
      if (pathMatcher.matches()) {
        path = pathMatcher.group(1);
        continue;
      }
      Matcher methodMatcher = SPEC_METHOD.matcher(line);
      if (path != null && methodMatcher.matches()) {
        routes.add(methodMatcher.group(1).toUpperCase(java.util.Locale.ROOT) + " " + path);
      }
    }
    return routes;
  }

  private Set<String> mappedRoutes() {
    Set<String> routes = new TreeSet<>();
    for (RequestMappingInfo info : handlerMapping.getHandlerMethods().keySet()) {
      Set<String> patterns =
          info.getPathPatternsCondition() == null
              ? Set.of("<no-path-pattern>")
              : info.getPathPatternsCondition().getPatternValues();
      Set<String> methods =
          info.getMethodsCondition().getMethods().stream()
              .map(m -> m.asHttpMethod().name())
              .collect(java.util.stream.Collectors.toSet());
      for (String pattern : patterns) {
        if (methods.isEmpty()) {
          routes.add("* " + pattern);
        }
        methods.forEach(method -> routes.add(method + " " + pattern));
      }
    }
    return routes;
  }

  private Set<String> mappedInternalRoutes() {
    return mappedRoutes().stream()
        .filter(route -> route.contains(" /v1/internal/"))
        .collect(Collectors.toCollection(TreeSet::new));
  }

  @Test
  @DisplayName("every mapped route is known; /v1/internal/** is exactly the four wallet routes")
  void mappedRoutesMatchOpenApiContract() throws IOException {
    Set<String> expected = new TreeSet<>(specRoutes());
    assertThat(expected).as("spec routes parsed").hasSize(11);
    expected.addAll(NON_SPEC_ROUTES);
    expected.addAll(INTERNAL_WALLET_ROUTES);
    assertThat(mappedRoutes()).isSubsetOf(expected);
    assertThat(mappedInternalRoutes())
        .as("exact internal wallet route allow-list (wagers, payouts, refunds, ledger lookup)")
        .containsExactlyInAnyOrderElementsOf(INTERNAL_WALLET_ROUTES);
    assertThat(mappedRoutes())
        .as("no seed/reset/admin/debug route")
        .noneMatch(route -> route.matches("(?i).*(seed|reset|admin|debug).*"));
  }

  @Test
  @DisplayName("every OpenAPI route is actually mapped (contract is served)")
  void everySpecRouteIsMapped() throws IOException {
    assertThat(mappedRoutes()).containsAll(specRoutes());
  }

  @Test
  @DisplayName("uat internal-services properties bind the reviewed two-client enable overrides")
  void uatInternalServicesProperties() {
    assertThat(internalSecurityProperties.enabled()).isTrue();
    assertThat(internalSecurityProperties.audience()).isEqualTo(INTERNAL_AUDIENCE);
    assertThat(internalSecurityProperties.requireConfiguredClients()).isTrue();
    assertThat(internalSecurityProperties.maxTokenTtlSeconds()).isEqualTo(60);
    assertThat(internalSecurityProperties.clients())
        .containsOnlyKeys("slot-engine", "virtual-football");
    InternalSecurityProperties.ClientConfig slotEngine =
        Objects.requireNonNull(
            Objects.requireNonNull(internalSecurityProperties.clients()).get("slot-engine"));
    InternalSecurityProperties.ClientConfig football =
        Objects.requireNonNull(
            Objects.requireNonNull(internalSecurityProperties.clients()).get("virtual-football"));
    assertThat(slotEngine.enabled()).isTrue();
    assertThat(football.enabled()).isTrue();
    assertThat(slotEngine.allowedGameIds()).containsExactly("classic-3reel");
    assertThat(slotEngine.allowedOperations())
        .containsExactlyInAnyOrder("wagers", "payouts", "ledger-entries");
    assertThat(slotEngine.keys()).containsKey(SLOT_KID);
    assertThat(football.allowedGameIds()).containsExactly("virtual-football");
    assertThat(football.allowedOperations())
        .containsExactlyInAnyOrder("wagers", "payouts", "refunds", "ledger-entries");
    assertThat(football.keys()).containsKey(FOOTBALL_KID);
  }

  @Test
  @DisplayName("health is minimal; docs and metrics are not reachable; jwks remains public")
  void surfacePosture() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(jsonPath("$.components").doesNotExist())
        .andExpect(jsonPath("$.details").doesNotExist());
    for (String path :
        new String[] {
          "/v3/api-docs",
          "/swagger-ui/index.html",
          "/actuator/prometheus",
          "/actuator/metrics",
          "/actuator/env",
          "/actuator/info"
        }) {
      int code = mockMvc.perform(get(path)).andReturn().getResponse().getStatus();
      assertThat(code).as(path).isIn(401, 403, 404);
    }
    mockMvc.perform(get("/.well-known/jwks.json")).andExpect(status().isOk());
  }

  @Test
  @DisplayName(
      "unauthenticated internal request returns 401 with no-store, no CORS and no DB effect")
  void unauthenticatedInternalRequestIsRejectedWithoutDbEffect() throws Exception {
    assertNoDbEffect(() ->
        mockMvc
            .perform(
                post(internalWagerPath())
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .header("Idempotency-Key", "wager:unauth")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mutationBody("virtual-football")))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.status").value(401))
            .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED")));
  }

  @Test
  @DisplayName("wrong audience/issuer/key and bad TTL tokens are 401 without DB effect")
  void invalidServiceTokensAreRejectedWithoutDbEffect() throws Exception {
    long now = Instant.now().getEpochSecond();
    List<String> badTokens =
        List.of(
            token(FOOTBALL_KID, FOOTBALL_ISSUER, "casino-api", now - 1, now + 55, footballKey),
            token(
                FOOTBALL_KID, "unknown-issuer", INTERNAL_AUDIENCE, now - 1, now + 55, footballKey),
            token(SLOT_KID, SLOT_ISSUER, INTERNAL_AUDIENCE, now - 1, now + 55, footballKey),
            token(
                FOOTBALL_KID,
                FOOTBALL_ISSUER,
                INTERNAL_AUDIENCE,
                now - 240,
                now - 120,
                footballKey),
            token(
                FOOTBALL_KID, FOOTBALL_ISSUER, INTERNAL_AUDIENCE, now - 1, now + 60, footballKey));
    for (String token : badTokens) {
      assertNoDbEffect(() ->
          mockMvc
              .perform(
                  get(internalLedgerPath())
                      .queryParam("externalReferenceId", "round-001")
                      .queryParam("type", "WAGER")
                      .queryParam("gameId", "virtual-football")
                      .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                      .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN))
              .andExpect(status().isUnauthorized())
              .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
              .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
              .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
              .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED")));
    }
  }

  @Test
  @DisplayName("valid virtual-football token with wrong gameId is 403 GAME_ACCESS_DENIED, no DB")
  void validServiceTokenWrongGameIdIsRejectedWithoutDbEffect() throws Exception {
    String token = validServiceToken();
    assertNoDbEffect(() ->
        mockMvc
            .perform(
                post(internalWagerPath())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", "wager:wrong-game")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mutationBody("classic-3reel")))
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED")));
  }

  @Test
  @DisplayName("UAT 8 KB body cap rejects oversized internal payloads 413 without DB effect")
  void oversizedBodyIsRejectedWithoutDbEffect() throws Exception {
    String token = validServiceToken();
    String oversized =
        "{\"amount\":2.50,\"gameId\":\"virtual-football\",\"externalReferenceId\":\"round-001\","
            + "\"padding\":\""
            + "a".repeat(9000)
            + "\"}";
    assertNoDbEffect(() ->
        mockMvc
            .perform(
                post(internalWagerPath())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header("Idempotency-Key", "wager:too-large")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(oversized))
            .andExpect(status().isPayloadTooLarge())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.errorCode").value("PAYLOAD_TOO_LARGE")));
  }

  @Test
  @DisplayName("internal routes never emit CORS headers on preflight or actual requests")
  void internalRoutesHaveNoCors() throws Exception {
    mockMvc
        .perform(
            options(internalWagerPath())
                .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(
                    HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization,Idempotency-Key"))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS));
    mockMvc
        .perform(get(internalLedgerPath()).header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN))
        .andExpect(status().isUnauthorized())
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
        .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));
  }

  @Test
  @DisplayName("slot-engine token to refunds is 403 FORBIDDEN with no-store/no CORS/no DB")
  void slotEngineRefundsDeniedWithoutDbEffect() throws Exception {
    assertNoDbEffect(() ->
        mockMvc
            .perform(
                post(internalRefundPath())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + slotToken())
                    .header("Idempotency-Key", "refund:slot-denied")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(refundBody("classic-3reel")))
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.errorCode").value("FORBIDDEN")));
  }

  @Test
  @DisplayName("virtual-football token reaches allowed refunds endpoint (no DB mutation)")
  void footballRefundsAllowedWithoutDbEffect() throws Exception {
    assertNoDbEffect(() ->
        mockMvc
            .perform(
                post(internalRefundPath())
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + footballToken())
                    .header("Idempotency-Key", "refund:football-allowed")
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(refundBody("virtual-football")))
            .andExpect(status().isNotFound())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.errorCode").value("PLAYER_NOT_FOUND")));
  }

  @Test
  @DisplayName("both clients' allowed routes reach controller game-id guard with no DB")
  void bothClientsAllowedRoutesReachGameGuard() throws Exception {
    assertNoDbEffect(() -> {
      mockMvc
          .perform(
              post(internalWagerPath())
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + slotToken())
                  .header("Idempotency-Key", "wager:slot-wrong-game")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(mutationBody("virtual-football")))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      mockMvc
          .perform(
              post(internalWagerPath())
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + footballToken())
                  .header("Idempotency-Key", "wager:football-wrong-game")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(mutationBody("classic-3reel")))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      mockMvc
          .perform(
              get(internalLedgerPath())
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + slotToken())
                  .queryParam("externalReferenceId", "round-001")
                  .queryParam("type", "WAGER")
                  .queryParam("gameId", "virtual-football"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
      mockMvc
          .perform(
              get(internalLedgerPath())
                  .header(HttpHeaders.AUTHORIZATION, "Bearer " + footballToken())
                  .queryParam("externalReferenceId", "round-001")
                  .queryParam("type", "WAGER")
                  .queryParam("gameId", "classic-3reel"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.errorCode").value("GAME_ACCESS_DENIED"));
    });
  }

  @Test
  @DisplayName("unknown internal path returns 403 FORBIDDEN for explicit-op clients, no DB")
  void unknownInternalPathForbiddenWithoutDbEffect() throws Exception {
    assertNoDbEffect(() ->
        mockMvc
            .perform(
                post("/v1/internal/wallets/" + UUID.randomUUID() + "/unknown")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + footballToken())
                    .header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN))
            .andExpect(status().isForbidden())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN))
            .andExpect(jsonPath("$.errorCode").value("FORBIDDEN")));
  }

  @Test
  @DisplayName("Hikari uses the uat pool bounds (init-fail 90 s, checkout 30 s, max 5, min idle 0)")
  void hikariBounds() throws Exception {
    HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
    assertThat(hikari.getInitializationFailTimeout()).isEqualTo(90_000L);
    assertThat(hikari.getConnectionTimeout()).isEqualTo(30_000L);
    assertThat(hikari.getMaximumPoolSize()).isEqualTo(5);
    assertThat(hikari.getMinimumIdle()).isZero();
  }

  private static String internalWagerPath() {
    return "/v1/internal/wallets/" + UUID.randomUUID() + "/wagers";
  }

  private static String internalLedgerPath() {
    return "/v1/internal/wallets/" + UUID.randomUUID() + "/ledger-entries";
  }

  private static String mutationBody(String gameId) {
    return "{\"amount\":2.50,\"gameId\":\"" + gameId + "\",\"externalReferenceId\":\"round-001\"}";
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
    long ledgerEntries = count("ledger_entries");
    action.run();
    assertThat(count("players")).as("players unchanged").isEqualTo(players);
    assertThat(count("wallets")).as("wallets unchanged").isEqualTo(wallets);
    assertThat(count("ledger_entries")).as("ledger_entries unchanged").isEqualTo(ledgerEntries);
  }

  private static String validServiceToken() throws Exception {
    return footballToken();
  }

  private static String footballToken() throws Exception {
    long now = Instant.now().getEpochSecond();
    return token(FOOTBALL_KID, FOOTBALL_ISSUER, INTERNAL_AUDIENCE, now - 1, now + 59, footballKey);
  }

  private static String slotToken() throws Exception {
    long now = Instant.now().getEpochSecond();
    return token(SLOT_KID, SLOT_ISSUER, INTERNAL_AUDIENCE, now - 1, now + 59, slotKey);
  }

  private static String internalRefundPath() {
    return "/v1/internal/wallets/" + UUID.randomUUID() + "/refunds";
  }

  private static String refundBody(String gameId) {
    return "{\"amount\":2.50,\"gameId\":\""
        + gameId
        + "\",\"externalReferenceId\":\"round-001\",\"reason\":\"VOID\"}";
  }

  private static String token(
      String kid, String issuer, String audience, long iat, long exp, KeyPair key)
      throws Exception {
    Map<String, Object> header = new LinkedHashMap<>();
    header.put("alg", "RS256");
    header.put("typ", "JWT");
    header.put("kid", kid);
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", issuer);
    claims.put("sub", issuer);
    claims.put("aud", audience);
    claims.put("iat", iat);
    claims.put("exp", exp);
    claims.put("jti", UUID.randomUUID().toString());
    String signingInput =
        URL_ENCODER.encodeToString(MAPPER.writeValueAsBytes(header))
            + "."
            + URL_ENCODER.encodeToString(MAPPER.writeValueAsBytes(claims));
    Signature signer = Signature.getInstance("SHA256withRSA");
    signer.initSign(key.getPrivate());
    signer.update(signingInput.getBytes(StandardCharsets.UTF_8));
    return signingInput + "." + URL_ENCODER.encodeToString(signer.sign());
  }
}
