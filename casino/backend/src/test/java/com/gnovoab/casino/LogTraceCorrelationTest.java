package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
import com.gnovoab.casino.player.compliance.GamstopPort;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.LocalDate;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("[P1-NFR-OBS] Logs carry traceId/spanId, stay PII-free, and expected 4xx is not ERROR")
class LogTraceCorrelationTest {

  private static final Logger LOG = LoggerFactory.getLogger(LogTraceCorrelationTest.class);
  private static final String PII_EMAIL = "traced.person@example.com";

  @Container @ServiceConnection
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @Autowired private MockMvc mockMvc;
  @Autowired private GamstopPort gamstopPort;
  @Autowired private ObservationRegistry observationRegistry;
  @Autowired private Tracer tracer;
  @Autowired private Environment environment;

  /**
   * Asserts on the log event itself (its MDC), not on console text. Console output is formatted by
   * the JVM-global logging system, which Spring Boot initialises once, for whichever Spring context
   * starts first in the Gradle test JVM. Scanning the console therefore depended on test-class
   * order (see the dev console pattern check below for the format contract).
   */
  @Test
  @DisplayName("Log lines inside an observation carry non-empty traceId and spanId (no PII)")
  void logLinesInsideObservationCarryTraceAndSpanIds() {
    ch.qos.logback.classic.Logger root =
        (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.setContext(root.getLoggerContext());
    appender.start();
    root.addAppender(appender);
    String[] activeIds = new String[2];
    try {
      Observation.createNotStarted("test.log.correlation", observationRegistry)
          .observe(() -> {
            Span span = Objects.requireNonNull(tracer.currentSpan(), "active span");
            activeIds[0] = span.context().traceId();
            activeIds[1] = span.context().spanId();
            LOG.info("inside-observation-marker");
            gamstopPort.check(
                new GamstopCheckRequest(
                    "Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", PII_EMAIL));
          });
    } finally {
      root.detachAppender(appender);
      appender.stop();
    }

    ILoggingEvent marker =
        appender.list.stream()
            .filter(e -> e.getFormattedMessage().equals("inside-observation-marker"))
            .findFirst()
            .orElseThrow();
    assertThat(marker.getMDCPropertyMap())
        .containsEntry("traceId", activeIds[0])
        .containsEntry("spanId", activeIds[1]);
    assertThat(activeIds[0]).matches("[0-9a-f]{32}");
    assertThat(activeIds[1]).matches("[0-9a-f]{16}");
    assertThat(appender.list)
        .allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(PII_EMAIL));
  }

  @Test
  @DisplayName("The dev console pattern prints traceId and spanId from the MDC")
  void devConsolePatternReferencesTraceAndSpanIds() {
    assertThat(environment.getProperty("logging.pattern.console"))
        .contains("%X{traceId")
        .contains("%X{spanId");
  }

  @Test
  @DisplayName("An expected 4xx rejection is not logged at ERROR and does not log the identifier")
  void expectedClientErrorsAreNotLoggedAtError(CapturedOutput output) throws Exception {
    mockMvc
        .perform(
            post("/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"identifier\":\"" + PII_EMAIL + "\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isUnauthorized());

    assertThat(output.getAll()).doesNotContain("ERROR").doesNotContain(PII_EMAIL);
  }
}
