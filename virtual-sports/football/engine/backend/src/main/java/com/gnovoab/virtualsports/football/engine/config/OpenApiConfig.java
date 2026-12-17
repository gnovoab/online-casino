package com.gnovoab.virtualsports.football.engine.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

  public static final String BEARER_AUTH_SCHEME = "bearerAuth";

  @Bean
  public OpenAPI engineOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Virtual Football Engine — Read-Only Snapshot API")
                .version("1.0.0")
                .description(
                    "Read-only Snapshot REST API for the operator-agnostic virtual sports football"
                        + " Feed Engine. No mutation route exists."))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME))
        .components(
            new Components()
                .addSecuritySchemes(
                    BEARER_AUTH_SCHEME,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")));
  }
}
