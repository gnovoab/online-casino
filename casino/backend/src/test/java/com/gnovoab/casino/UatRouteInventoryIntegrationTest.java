package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Runs the real application under the {@code uat} profile (validator active, so this also proves a
 * valid configuration starts). The DB URL below only satisfies the validator; the connection is
 * overridden by the Testcontainers service connection. JWT keys are generated per run and passed as
 * system properties so no key material is committed.
 */
@SpringBootTest(
    properties = {
      "DB_URL=jdbc:postgresql://uat-db.example.test/casino?sslmode=verify-full",
      "DB_USER=uat",
      "DB_PASSWORD=uat-test-only",
      "CASINO_ALLOWED_ORIGIN=https://uat.example.test",
      "CASINO_UAT_JWT_ISSUER=https://uat-issuer.example.test",
      "CASINO_UAT_JWT_AUDIENCE=casino-uat-api",
      // 32 zero bytes, base64: valid length for the validator, test-only.
      "IDENTITY_HASH_PEPPER=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    })
@AutoConfigureMockMvc
@ActiveProfiles("uat")
@Testcontainers
@DisplayName("UAT route inventory and surface posture (board #241, R-SURF-4, R-PROF-1..7)")
class UatRouteInventoryIntegrationTest {

  private static final Pattern SPEC_PATH = Pattern.compile("^  (/\\S+):\\s*$");
  private static final Pattern SPEC_METHOD =
      Pattern.compile("^    (get|post|put|delete|patch):\\s*$");
  private static final Set<String> NON_SPEC_ROUTES =
      Set.of("GET /.well-known/jwks.json", "* /error");

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping handlerMapping;

  @Autowired private DataSource dataSource;

  @BeforeAll
  static void generateKeys() throws Exception {
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    KeyPair pair = generator.generateKeyPair();
    System.setProperty("JWT_PRIVATE_KEY_PEM", pem("PRIVATE", pair.getPrivate().getEncoded()));
    System.setProperty("JWT_PUBLIC_KEY_PEM", pem("PUBLIC", pair.getPublic().getEncoded()));
  }

  @AfterAll
  static void clearKeys() {
    System.clearProperty("JWT_PRIVATE_KEY_PEM");
    System.clearProperty("JWT_PUBLIC_KEY_PEM");
  }

  private static String pem(String type, byte[] der) {
    return "-----BEGIN "
        + type
        + " KEY-----\n"
        + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der)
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

  @Test
  @DisplayName("every mapped route is in casino/openapi-phase-1.yaml, JWKS or /error; none unknown")
  void mappedRoutesMatchOpenApiContract() throws IOException {
    Set<String> expected = specRoutes();
    assertThat(expected).as("spec routes parsed").hasSizeGreaterThanOrEqualTo(12);
    expected.addAll(NON_SPEC_ROUTES);
    assertThat(mappedRoutes()).isSubsetOf(expected);
    assertThat(mappedRoutes())
        .as("no seed/reset/admin/debug/internal route")
        .noneMatch(route -> route.matches("(?i).*(seed|reset|admin|debug|internal).*"));
  }

  @Test
  @DisplayName("every OpenAPI route is actually mapped (contract is served)")
  void everySpecRouteIsMapped() throws IOException {
    assertThat(mappedRoutes()).containsAll(specRoutes());
  }

  @Test
  @DisplayName("health is minimal; docs, metrics and internal API are not reachable")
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
    mockMvc
        .perform(post("/v1/internal/wallets/00000000-0000-0000-0000-000000000000/wagers"))
        .andExpect(status().isForbidden());
    mockMvc.perform(get("/.well-known/jwks.json")).andExpect(status().isOk());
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
}
