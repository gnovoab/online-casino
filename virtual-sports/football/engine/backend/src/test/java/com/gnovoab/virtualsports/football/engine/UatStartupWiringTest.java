package com.gnovoab.virtualsports.football.engine;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

@DisplayName("Engine UAT guard is registered and fails real startup before beans")
class UatStartupWiringTest {

  @Test
  @DisplayName("uat + dev aborts SpringApplication.run through spring.factories")
  void uatWithDevAbortsStartup() {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(EngineApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("uat", "dev")
                .run())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.profiles.active");
  }

  @Test
  @DisplayName("uat with no environment variables supplied aborts startup")
  void uatWithoutEnvironmentAbortsStartup() {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(EngineApplication.class)
                .web(WebApplicationType.NONE)
                .profiles("uat")
                .properties("DB_URL=jdbc:postgresql://localhost/football_engine")
                .run())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("spring.datasource.url");
  }
}
