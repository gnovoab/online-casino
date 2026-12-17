package com.gnovoab.casino.shared.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

// Runs without the dev profile so the production deny-by-default security baseline is verified.
@SpringBootTest(
    properties = {
      "casino.security.jwt.allow-ephemeral-keys=true",
      "casino.security.identity-hash.allow-dev-default=true",
      "casino.security.cors.allow-dev-default=true",
      "casino.security.internal-services.clients.slot-engine.keys.slot-engine-2026-01="
          + com.gnovoab.casino.shared.security.TestServiceKey.PUBLIC_PEM
    })
@AutoConfigureMockMvc
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Security Baseline — Deny-by-Default Route Coverage (AC-SITE-2)")
class RouteDenyByDefaultSecurityTest {

  private static final Pattern PATH_VARIABLE_PATTERN = Pattern.compile("\\{[^/]+}");
  private static final String SAMPLE_PATH_VARIABLE = "00000000-0000-0000-0000-000000000000";

  /**
   * Documented non-Bearer API routes from {@link SecurityConfig} (public routes plus ADR-005
   * cookie-authenticated refresh/logout endpoints protected by Origin + X-Casino-Client CSRF
   * checks). Every other mapped Spring MVC route must reject unauthenticated requests with 401
   * Unauthorized.
   */
  private static final Set<RouteKey> DOCUMENTED_PUBLIC_ROUTES =
      Set.of(
          new RouteKey(HttpMethod.POST, "/v1/auth/register"),
          new RouteKey(HttpMethod.POST, "/v1/auth/login"),
          new RouteKey(HttpMethod.POST, "/v1/auth/refresh"),
          new RouteKey(HttpMethod.POST, "/v1/auth/logout"),
          new RouteKey(HttpMethod.GET, "/v1/lobby/games"),
          new RouteKey(HttpMethod.GET, "/.well-known/jwks.json"));

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping handlerMapping;

  record RouteKey(HttpMethod method, String pattern) {}

  Stream<Arguments> protectedMappedRoutes() {
    return handlerMapping.getHandlerMethods().keySet().stream()
        .flatMap(this::expandRouteKeys)
        .filter(route -> !DOCUMENTED_PUBLIC_ROUTES.contains(route))
        .distinct()
        .sorted(
            Comparator.comparing(RouteKey::pattern).thenComparing(route -> route.method().name()))
        .map(route -> Arguments.of(route.method(), resolvePathVariables(route.pattern())));
  }

  private Stream<RouteKey> expandRouteKeys(RequestMappingInfo info) {
    Set<String> patterns = info.getPatternValues();
    Set<RequestMethod> requestMethods = info.getMethodsCondition().getMethods();
    List<HttpMethod> methods =
        requestMethods.isEmpty()
            ? List.of(HttpMethod.GET)
            : requestMethods.stream().map(RequestMethod::asHttpMethod).toList();
    return patterns.stream()
        .flatMap(pattern -> methods.stream().map(method -> new RouteKey(method, pattern)));
  }

  private static String resolvePathVariables(String pattern) {
    return PATH_VARIABLE_PATTERN.matcher(pattern).replaceAll(SAMPLE_PATH_VARIABLE);
  }

  @ParameterizedTest(name = "{0} {1} -> 401 Unauthorized")
  @MethodSource("protectedMappedRoutes")
  @DisplayName("Every non-public mapped route denies unauthenticated requests with 401")
  void mappedNonPublicRouteRequiresAuthentication(HttpMethod method, String path) throws Exception {
    mockMvc
        .perform(request(method, path))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @ParameterizedTest(name = "GET {0} -> 401 Unauthorized")
  @ValueSource(strings = {"/v1/wallets/me", "/v1/players/me", "/v1/unmapped-route"})
  @DisplayName("Unmapped and protected routes fail closed with 401 when unauthenticated")
  void unmappedAndProtectedRoutesFailClosedWith401(String path) throws Exception {
    mockMvc
        .perform(request(HttpMethod.GET, path))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
  }

  @ParameterizedTest(name = "POST {0} without Origin/X-Casino-Client -> 403 Forbidden")
  @ValueSource(strings = {"/v1/auth/refresh", "/v1/auth/logout"})
  @DisplayName(
      "ADR-005: Cookie-authenticated auth routes fail closed with 403 without CSRF headers")
  void cookieAuthRoutesFailClosedWithoutCsrfHeaders(String path) throws Exception {
    mockMvc
        .perform(request(HttpMethod.POST, path))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.errorCode").value("CSRF_ORIGIN_REJECTED"));
  }
}
