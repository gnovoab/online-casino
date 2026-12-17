package com.gnovoab.casino.shared.config;

import com.gnovoab.casino.shared.security.RefreshCookieSupport;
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
  public static final String REFRESH_COOKIE_SCHEME = "refreshCookie";
  public static final String INTERNAL_SERVICE_BEARER_AUTH_SCHEME = "internalServiceBearerAuth";

  @Bean
  public OpenAPI casinoOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("Online Casino — Core Platform API")
                .version("1.0.0")
                .description(
                    "Play-money core platform API for online-casino (Player, Wallet, Lobby)."))
        .addSecurityItem(new SecurityRequirement().addList(BEARER_AUTH_SCHEME))
        .components(
            new Components()
                .addSecuritySchemes(
                    BEARER_AUTH_SCHEME,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT"))
                .addSecuritySchemes(
                    REFRESH_COOKIE_SCHEME,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.COOKIE)
                        .name(RefreshCookieSupport.COOKIE_NAME))
                .addSecuritySchemes(
                    INTERNAL_SERVICE_BEARER_AUTH_SCHEME,
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description(
                            "Per-service RS256 (SHA256withRSA) Service JWT for /v1/internal/** endpoints")));
  }
}
