package com.gnovoab.casino;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

@DisplayName("UAT validator is registered and fails real startup before any bean exists (R-PROF-1)")
class UatStartupWiringTest {

  @Test
  @DisplayName("uat + dev aborts SpringApplication.run through the spring.factories listener")
  void uatWithDevAbortsStartup() {
    assertThatThrownBy(
            () ->
                new SpringApplicationBuilder(CasinoApplication.class)
                    .web(WebApplicationType.NONE)
                    .profiles("uat", "dev")
                    .run())
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("dev profile");
  }

  @Test
  @DisplayName("uat with no environment variables supplied aborts startup")
  void uatWithoutEnvironmentAbortsStartup() {
    assertThatThrownBy(
            () ->
                new SpringApplicationBuilder(CasinoApplication.class)
                    .web(WebApplicationType.NONE)
                    .profiles("uat")
                    .properties("DB_URL=jdbc:postgresql://localhost/casino")
                    .run())
        .rootCause()
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("uat profile rejected (fail closed)")
        .hasMessageContaining("datasource.url");
  }
}
