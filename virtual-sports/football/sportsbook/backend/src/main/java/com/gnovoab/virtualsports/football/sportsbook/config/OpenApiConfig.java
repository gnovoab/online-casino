package com.gnovoab.virtualsports.football.sportsbook.config;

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
  public OpenAPI sportsbookOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Virtual Football Sportsbook — Player API (Slice 1)")
                .version("1.0.0")
                .description(
                    "Player-facing REST API for the play-money virtual football Sportsbook:"
                        + " fixtures and honest pre-match odds, single-bet placement, and honest"
                        + " bet status/history."))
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
