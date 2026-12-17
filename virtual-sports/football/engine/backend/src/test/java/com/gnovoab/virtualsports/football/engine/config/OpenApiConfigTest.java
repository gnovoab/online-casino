package com.gnovoab.virtualsports.football.engine.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.security.SecurityScheme;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Engine OpenApiConfig")
class OpenApiConfigTest {

  @Test
  @DisplayName("defines engine snapshot API metadata and bearerAuth scheme")
  void definesEngineOpenApiMetadata() {
    OpenAPI openApi = new OpenApiConfig().engineOpenApi();

    assertThat(openApi.getInfo().getTitle())
        .isEqualTo("Virtual Football Engine — Read-Only Snapshot API");
    assertThat(openApi.getInfo().getVersion()).isEqualTo("1.0.0");
    SecurityScheme scheme =
        Objects.requireNonNull(
            openApi.getComponents().getSecuritySchemes().get(OpenApiConfig.BEARER_AUTH_SCHEME));
    assertThat(scheme.getType()).isEqualTo(SecurityScheme.Type.HTTP);
    assertThat(scheme.getScheme()).isEqualTo("bearer");
    assertThat(scheme.getBearerFormat()).isEqualTo("JWT");
  }
}
