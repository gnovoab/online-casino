package com.gnovoab.casino.slot;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
@ActiveProfiles("dev")
@DisplayName("Observability — Logs carry traceId/spanId and dev console pattern")
class LogTraceCorrelationTest {

  private static final Logger LOG = LoggerFactory.getLogger(LogTraceCorrelationTest.class);

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    SlotEnginePostgres.register(registry);
  }

  @Autowired private ObservationRegistry observationRegistry;
  @Autowired private Tracer tracer;
  @Autowired private Environment environment;

  @Test
  @DisplayName("Log lines inside an observation carry non-empty traceId and spanId")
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
  }

  @Test
  @DisplayName("The dev console pattern prints traceId and spanId from the MDC")
  void devConsolePatternReferencesTraceAndSpanIds() {
    assertThat(environment.getProperty("logging.pattern.console"))
        .contains("%X{traceId")
        .contains("%X{spanId");
  }
}
