package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.gnovoab.casino.player.compliance.GamstopCheckRequest;
import com.gnovoab.casino.player.compliance.GamstopPort;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.LocalDate;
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

  @Test
  @DisplayName("Log lines inside an observation carry non-empty traceId and spanId (no PII)")
  void logLinesInsideObservationCarryTraceAndSpanIds(CapturedOutput output) {
    Observation.createNotStarted("test.log.correlation", observationRegistry)
        .observe(() -> {
          LOG.info("inside-observation-marker");
          gamstopPort.check(
              new GamstopCheckRequest(
                  "Jane", "Doe", LocalDate.of(1992, 5, 14), "SW1A 2AA", PII_EMAIL));
        });

    assertThat(output.getOut())
        .contains("inside-observation-marker")
        .containsPattern("\\[[0-9a-f]{32},[0-9a-f]{16}\\]")
        .doesNotContain(PII_EMAIL);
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
