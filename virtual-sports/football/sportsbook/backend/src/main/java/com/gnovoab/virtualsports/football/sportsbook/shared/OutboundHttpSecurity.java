package com.gnovoab.virtualsports.football.sportsbook.shared;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;

/**
 * HTTPS-or-explicit-opt-in policy and redirect-free request factory for credential-bearing clients.
 */
public final class OutboundHttpSecurity {

  public static final String ALLOW_INSECURE_HTTP = "football.security.allow-insecure-http";

  private OutboundHttpSecurity() {}

  public static void requireHttps(URI uri, String propertyName, Environment environment) {
    if ("https".equalsIgnoreCase(uri.getScheme())) {
      return;
    }
    if (environment.acceptsProfiles(Profiles.of("dev"))
        || Boolean.parseBoolean(environment.getProperty(ALLOW_INSECURE_HTTP, "false"))) {
      return;
    }
    throw new IllegalStateException(
        propertyName + " must use https outside dev unless " + ALLOW_INSECURE_HTTP + "=true");
  }

  public static ClientHttpRequestFactory noRedirectRequestFactory(Duration connect, Duration read) {
    HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(connect)
            .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
    factory.setReadTimeout(read);
    return factory;
  }
}
