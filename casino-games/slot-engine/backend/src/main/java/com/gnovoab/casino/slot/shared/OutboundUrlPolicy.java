package com.gnovoab.casino.slot.shared;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * The single HTTPS/loopback policy for configured outbound URLs. Plain HTTP is accepted only for a
 * loopback host while a {@code dev} or {@code test} profile is active.
 */
public final class OutboundUrlPolicy {

  private static final Set<String> LOOPBACK_HOSTS =
      Set.of("localhost", "127.0.0.1", "::1", "[::1]");

  private OutboundUrlPolicy() {}

  /**
   * Validates {@code value} against the policy for the environment's active profiles. Failure
   * messages name {@code property} and never echo the value.
   */
  public static URI require(String property, String value, Environment environment) {
    URI uri;
    try {
      uri = URI.create(value);
    } catch (IllegalArgumentException ex) {
      throw new IllegalStateException(property + " must be a valid URI", ex);
    }
    String scheme = uri.getScheme();
    String host = uri.getHost();
    if (scheme == null
        || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
        || host == null) {
      throw new IllegalStateException(property + " must be an absolute http(s) URL");
    }
    if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new IllegalStateException(property + " must not contain userinfo, query, or fragment");
    }
    if ("http".equalsIgnoreCase(scheme)
        && !(LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT))
            && environment.acceptsProfiles(Profiles.of("dev", "test")))) {
      throw new IllegalStateException(
          property
              + " must use https (plain http is allowed only for loopback in non-prod dev/test"
              + " profiles)");
    }
    return uri;
  }
}
