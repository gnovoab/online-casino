package com.gnovoab.virtualsports.football.sportsbook.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer.StubResponse;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;

@SuppressWarnings("NullAway")
class OutboundHttpSecurityTest {

  @Test
  void requiresHttpsOutsideDevUnlessExplicitlyAllowed() {
    MockEnvironment prod = new MockEnvironment();
    assertThatThrownBy(() ->
            OutboundHttpSecurity.requireHttps(
                URI.create("http://casino:8080"), "football.wallet.base-url", prod))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("https");
    OutboundHttpSecurity.requireHttps(
        URI.create("https://casino:8443"), "football.wallet.base-url", prod);

    MockEnvironment dev = new MockEnvironment();
    dev.setActiveProfiles("dev");
    OutboundHttpSecurity.requireHttps(
        URI.create("http://localhost:8080"), "football.wallet.base-url", dev);

    MockEnvironment optedIn = new MockEnvironment();
    optedIn.setProperty("football.security.allow-insecure-http", "true");
    OutboundHttpSecurity.requireHttps(
        URI.create("http://localhost:8080"), "football.wallet.base-url", optedIn);
  }

  @Test
  void requestFactoryNeverFollowsRedirects() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      server.respondWith(
          "/start", request -> new StubResponse(302, Map.of("Location", "/target"), ""));
      server.respondWith("/target", request -> StubResponse.of(200, "redirected"));
      RestClient client =
          RestClient.builder()
              .requestFactory(
                  OutboundHttpSecurity.noRedirectRequestFactory(
                      Duration.ofSeconds(1), Duration.ofSeconds(1)))
              .build();
      int status =
          client
              .get()
              .uri(URI.create(server.baseUrl() + "/start"))
              .exchange((request, response) -> response.getStatusCode().value());
      assertThat(status).isEqualTo(302);
      assertThat(server.requests())
          .extracting(HttpStubServer.RecordedRequest::path)
          .containsExactly("/start");
    }
  }
}
