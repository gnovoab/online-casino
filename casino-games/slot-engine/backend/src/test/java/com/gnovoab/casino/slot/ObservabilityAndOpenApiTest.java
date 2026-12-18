package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gnovoab.casino.slot.config.WalletProperties;
import com.gnovoab.casino.slot.math.RngPort;
import com.gnovoab.casino.slot.math.SecureRandomRngAdapter;
import com.gnovoab.casino.slot.shared.SensitiveHeaderObservationFilter;
import com.gnovoab.casino.slot.walletclient.UnconfiguredWalletPort;
import com.gnovoab.casino.slot.walletclient.WalletPort;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationRegistry;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Collection;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@DisplayName("Walking Skeleton — Actuator Health, Service Info, Correlation ID & OpenAPI 3.1")
class ObservabilityAndOpenApiTest {

  // Attached before the Spring context is refreshed so startup logs can be asserted
  // PII/secret-free.
  private static final ListAppender<ILoggingEvent> STARTUP_LOG_APPENDER = new ListAppender<>();

  static {
    ch.qos.logback.classic.Logger root =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    STARTUP_LOG_APPENDER.setContext(root.getLoggerContext());
    STARTUP_LOG_APPENDER.start();
    root.addAppender(STARTUP_LOG_APPENDER);
  }

  @AfterAll
  static void detachStartupLogAppender() {
    ch.qos.logback.classic.Logger root =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    root.detachAppender(STARTUP_LOG_APPENDER);
    STARTUP_LOG_APPENDER.stop();
  }

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private Clock clock;
  @Autowired private RngPort rngPort;
  @Autowired private ApplicationContext applicationContext;
  @Autowired private ObservationRegistry observationRegistry;

  @Test
  @DisplayName("GET /actuator/health returns 200 UP")
  void actuatorHealthReturnsUp() throws Exception {
    mockMvc
        .perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }

  @Test
  @DisplayName("GET /actuator/health/liveness and readiness return 200 UP")
  void probesReturnUp() throws Exception {
    mockMvc
        .perform(get("/actuator/health/liveness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
    mockMvc
        .perform(get("/actuator/health/readiness"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"));
  }

  @Test
  @DisplayName("GET /v1/slots/info returns the service identity")
  void serviceInfoReturnsIdentity() throws Exception {
    mockMvc
        .perform(get("/v1/slots/info"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.service").value("slot-engine"))
        .andExpect(jsonPath("$.apiVersion").value("v1"));
  }

  @Test
  @DisplayName("Echoes a valid X-Correlation-Id and falls back to UUID for invalid values")
  void correlationIdIsValidatedAndEchoed() throws Exception {
    mockMvc
        .perform(get("/v1/slots/info").header("X-Correlation-Id", "corr-valid-123"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Correlation-Id", "corr-valid-123"));

    String fallback =
        mockMvc
            .perform(get("/v1/slots/info").header("X-Correlation-Id", "invalid value!"))
            .andExpect(status().isOk())
            .andExpect(
                header()
                    .string(
                        "X-Correlation-Id",
                        org.hamcrest.Matchers.matchesPattern(
                            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")))
            .andReturn()
            .getResponse()
            .getHeader("X-Correlation-Id");
    assertThat(fallback).isNotEqualTo("invalid value!");
  }

  @Test
  @DisplayName("GET /v3/api-docs returns OpenAPI 3.1 JSON under dev profile")
  void openApiJsonIsServedInDev() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.info.title").value("Slot Engine API"))
        .andExpect(jsonPath("$.openapi", startsWith("3.1")));
  }

  @Test
  @DisplayName("GET /v3/api-docs.yaml and Swagger UI are served under dev profile")
  void openApiYamlAndSwaggerUiAreServedInDev() throws Exception {
    mockMvc
        .perform(get("/v3/api-docs.yaml"))
        .andExpect(status().isOk())
        .andExpect(content().string(org.hamcrest.Matchers.containsString("openapi:")));
    mockMvc
        .perform(get("/swagger-ui/index.html"))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
  }

  @Test
  @DisplayName("/actuator/prometheus exposes HTTP and HikariCP metrics in dev")
  void prometheusExposesHttpAndDatasourceMetrics() throws Exception {
    mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());

    String body =
        mockMvc
            .perform(get("/actuator/prometheus"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(body)
        .contains("http_server_requests_seconds_count")
        .contains("http_server_requests_seconds_sum")
        .contains("hikaricp_connections_active")
        .contains("hikaricp_connections_max");
  }

  @Test
  @DisplayName("Clock bean is UTC and RngPort is the production SecureRandom adapter")
  void deterministicClockAndProductionRngAreWired() {
    assertThat(clock).isNotNull();
    assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    assertThat(rngPort).isInstanceOf(SecureRandomRngAdapter.class);
  }

  @Test
  @DisplayName("No default in-memory user/password is created or logged")
  void defaultInMemoryUserIsNotConfigured() {
    assertThat(SlotEngineApplication.class.getAnnotation(SpringBootApplication.class).exclude())
        .contains(UserDetailsServiceAutoConfiguration.class);
    assertThat(applicationContext.getBeansOfType(UserDetailsService.class)).isEmpty();
    assertThat(applicationContext.getBeansOfType(InMemoryUserDetailsManager.class)).isEmpty();
    assertThat(applicationContext.containsBean("inMemoryUserDetailsManager")).isFalse();
    assertThat(STARTUP_LOG_APPENDER.list)
        .allSatisfy(event ->
            assertThat(event.getFormattedMessage())
                .doesNotContain("Using generated security password"));
  }

  @Test
  @DisplayName("Default disabled wallet wiring returns fail-closed UnconfiguredWalletPort")
  void defaultWalletConfigurationIsFailClosed() {
    assertThat(applicationContext.getBean(WalletProperties.class).isEnabled()).isFalse();
    assertThat(applicationContext.getBean(WalletPort.class))
        .isInstanceOf(UnconfiguredWalletPort.class);
  }

  @Test
  @DisplayName("Sensitive-header observation filter is live in the ObservationRegistry")
  void sensitiveHeaderObservationFilterIsWiredIntoRegistry() throws Exception {
    Method getObservationFilters =
        ObservationRegistry.ObservationConfig.class.getDeclaredMethod("getObservationFilters");
    getObservationFilters.setAccessible(true);
    @SuppressWarnings("unchecked")
    Collection<ObservationFilter> filters =
        (Collection<ObservationFilter>)
            getObservationFilters.invoke(observationRegistry.observationConfig());

    assertThat(filters).hasAtLeastOneElementOfType(SensitiveHeaderObservationFilter.class);
  }
}
