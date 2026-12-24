package com.gnovoab.virtualsports.football.sportsbook.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer.StubResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class HttpStubServerTest {

  @Test
  void responseFactoryReceivesItsOwnRequestUnderConcurrency() throws Exception {
    try (HttpStubServer server = new HttpStubServer();
        HttpClient client = HttpClient.newHttpClient()) {
      server.respondWith("/echo", request -> StubResponse.of(200, request.body()));
      for (int round = 0; round < 50; round++) {
        List<String> sent = new ArrayList<>();
        List<CompletableFuture<HttpResponse<String>>> inFlight = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
          String body = "request-" + round + "-" + i;
          sent.add(body);
          inFlight.add(
              client.sendAsync(
                  HttpRequest.newBuilder(URI.create(server.baseUrl() + "/echo"))
                      .timeout(Duration.ofSeconds(10))
                      .POST(HttpRequest.BodyPublishers.ofString(body))
                      .build(),
                  HttpResponse.BodyHandlers.ofString()));
        }
        List<String> received = inFlight.stream().map(f -> f.join().body()).toList();
        assertThat(received).isEqualTo(sent);
      }
    }
  }
}
