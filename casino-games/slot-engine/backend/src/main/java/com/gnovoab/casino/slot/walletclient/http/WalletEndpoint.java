package com.gnovoab.casino.slot.walletclient.http;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Validated casino wallet base URL and the single HTTPS/loopback policy boundary. Plain HTTP is
 * accepted only for a loopback host while a {@code dev} or {@code test} profile is active.
 */
public final class WalletEndpoint {

  private static final Set<String> LOOPBACK_HOSTS =
      Set.of("localhost", "127.0.0.1", "::1", "[::1]");

  private final String baseUrl;

  private WalletEndpoint(String baseUrl) {
    this.baseUrl = baseUrl;
  }

  /** Validates {@code value} against the policy for the environment's active profiles. */
  public static WalletEndpoint of(String value, Environment environment) {
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException ex) {
      throw new IllegalStateException("slot.wallet.base-url must be a valid URI", ex);
    }
    String scheme = uri.getScheme();
    String host = uri.getHost();
    if (scheme == null
        || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
        || host == null) {
      throw new IllegalStateException("slot.wallet.base-url must be an absolute http(s) URL");
    }
    if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new IllegalStateException(
          "slot.wallet.base-url must not contain userinfo, query, or fragment");
    }
    if ("http".equalsIgnoreCase(scheme)
        && !(LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT))
            && environment.acceptsProfiles(Profiles.of("dev", "test")))) {
      throw new IllegalStateException(
          "slot.wallet.base-url must use https (plain http is allowed only for loopback in"
              + " non-prod dev/test profiles)");
    }
    String normalized = uri.toString();
    while (normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    return new WalletEndpoint(normalized);
  }

  String baseUrl() {
    return baseUrl;
  }
}
