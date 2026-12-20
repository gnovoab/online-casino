package com.gnovoab.casino.shared.security;

import jakarta.annotation.PostConstruct;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** Fail-closed startup guard for the local-only preview profile (board #199). */
@Component
public class PreviewStartupValidator {
  private static final Set<String> LOOPBACK_ADDRESSES =
      Set.of("127.0.0.1", "localhost", "::1", "[::1]");
  private static final Pattern LOOPBACK_JDBC_URL =
      Pattern.compile(
          "^jdbc:postgresql://(127\\.0\\.0\\.1|localhost|\\[::1\\])(:[0-9]+)?/[^\\s?#]*(\\?\\S*)?$");
  private static final Pattern LOOPBACK_ORIGIN =
      Pattern.compile("^https?://(127\\.0\\.0\\.1|localhost|\\[::1\\])(:[0-9]+)?$");
  private final PreviewProperties previewProperties;
  private final Environment environment;
  private final CorsProperties corsProperties;
  private final JwtProperties jwtProperties;

  public PreviewStartupValidator(
      PreviewProperties previewProperties,
      Environment environment,
      CorsProperties corsProperties,
      JwtProperties jwtProperties) {
    this.previewProperties = previewProperties;
    this.environment = environment;
    this.corsProperties = corsProperties;
    this.jwtProperties = jwtProperties;
  }

  @PostConstruct
  public void validate() {
    if (!environment.acceptsProfiles(Profiles.of("preview"))) {
      check(!previewProperties.localOnly(), "local-only requires preview profile");
      check(!corsProperties.allowLoopbackHttp(), "allow-loopback-http is preview-only");
      return;
    }
    check(
        !environment.acceptsProfiles(Profiles.of("dev")),
        "preview profile cannot be combined with dev profile (fail closed)");
    check(previewProperties.enabled(), "CASINO_PREVIEW_ENABLED must be true");
    check(previewProperties.localOnly(), "preview local-only must be true");
    check(!corsProperties.allowDevDefault(), "allow-dev-default=false required");
    check(
        corsProperties.effectiveAllowedOrigins().stream()
            .allMatch(origin -> LOOPBACK_ORIGIN.matcher(origin).matches()),
        "preview requires loopback CORS origins only");
    check(
        !present(jwtProperties.privateKeyPem()) && !present(jwtProperties.publicKeyPem()),
        "preview requires ephemeral JWT keys; unset ambient PEM env");
    String serverAddress = environment.getProperty("server.address", "");
    check(
        LOOPBACK_ADDRESSES.contains(serverAddress.trim().toLowerCase(Locale.ROOT)),
        "preview requires loopback server.address (127.0.0.1/::1/localhost)");
    String datasourceUrl = environment.getProperty("spring.datasource.url", "");
    check(
        LOOPBACK_JDBC_URL.matcher(datasourceUrl.trim()).matches(),
        "preview requires loopback PostgreSQL datasource URL");
  }

  private static void check(boolean condition, String message) {
    if (!condition) {
      throw new IllegalStateException(message);
    }
  }

  private static boolean present(@Nullable String value) {
    return value != null && !value.isBlank();
  }
}
