package com.gnovoab.casino.shared.security;

import jakarta.annotation.PostConstruct;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * Fail-closed startup guard for the local-only preview profile (board #199). Preview must never be
 * activated accidentally with non-loopback binding or without the explicit preview opt-in.
 */
@Component
public class PreviewStartupValidator {

  private static final Set<String> LOOPBACK_ADDRESSES =
      Set.of("127.0.0.1", "localhost", "::1", "[::1]");

  private final PreviewProperties previewProperties;
  private final Environment environment;
  private final String serverAddress;

  public PreviewStartupValidator(
      PreviewProperties previewProperties,
      Environment environment,
      @Value("${server.address:}") String serverAddress) {
    this.previewProperties = previewProperties;
    this.environment = environment;
    this.serverAddress = serverAddress;
  }

  @PostConstruct
  public void validate() {
    boolean previewProfile = environment.acceptsProfiles(Profiles.of("preview"));
    if (!previewProfile) {
      if (previewProperties.localOnly()) {
        throw new IllegalStateException(
            "casino.preview.local-only=true requires the preview profile to be active");
      }
      return;
    }
    if (!previewProperties.enabled()) {
      throw new IllegalStateException(
          "preview profile requires casino.preview.enabled=true (CASINO_PREVIEW_ENABLED)");
    }
    if (!previewProperties.localOnly()) {
      throw new IllegalStateException(
          "preview profile requires casino.preview.local-only=true (fail closed)");
    }
    String normalizedAddress = serverAddress.trim().toLowerCase(Locale.ROOT);
    if (!LOOPBACK_ADDRESSES.contains(normalizedAddress)) {
      throw new IllegalStateException(
          "casino.preview.local-only requires a loopback server.address"
              + " (127.0.0.1/::1/localhost), got: "
              + serverAddress);
    }
  }
}
