package com.gnovoab.virtualsports.football.sportsbook.auth.jwks;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.sportsbook.config.AuthProperties;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer.StubResponse;
import com.gnovoab.virtualsports.football.sportsbook.support.TestKeys;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

@SuppressWarnings("NullAway")
class HttpJwksFetcherTest {

  private HttpServer server;
  private final AtomicReference<String> body = new AtomicReference<>("");
  private final AtomicReference<Integer> status = new AtomicReference<>(200);
  private final AtomicReference<String> etag = new AtomicReference<>("\"etag-1\"");
  private final AtomicReference<String> cacheControl = new AtomicReference<>("public, max-age=120");
  private final AtomicReference<String> requestIfNoneMatch = new AtomicReference<>();

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/.well-known/jwks.json",
        exchange -> {
          requestIfNoneMatch.set(exchange.getRequestHeaders().getFirst("If-None-Match"));
          int code = java.util.Objects.requireNonNull(status.get());
          if (code == 304) {
            exchange.sendResponseHeaders(304, -1);
            exchange.close();
            return;
          }
          byte[] bytes =
              java.util.Objects.requireNonNull(body.get()).getBytes(StandardCharsets.UTF_8);
          if (etag.get() != null) {
            exchange.getResponseHeaders().add("ETag", etag.get());
          }
          if (cacheControl.get() != null) {
            exchange.getResponseHeaders().add("Cache-Control", cacheControl.get());
          }
          exchange.sendResponseHeaders(code, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  private HttpJwksFetcher fetcher() {
    return new HttpJwksFetcher(
        RestClient.builder().build(),
        URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/.well-known/jwks.json"));
  }

  @Test
  void fetchesKeysEtagAndMaxAge() {
    var pair = TestKeys.rsa();
    body.set(TestKeys.jwksJson(TestKeys.jwk(pair, "kid-1")));
    var fetched = fetcher().fetch(null);
    assertThat(fetched).isPresent();
    assertThat(fetched.get().keys()).containsKey("kid-1");
    assertThat(fetched.get().etag()).isEqualTo("\"etag-1\"");
    assertThat(fetched.get().maxAge()).isEqualTo(Duration.ofSeconds(120));
    assertThat(fetched.get().notModified()).isFalse();
    assertThat(requestIfNoneMatch.get()).isNull();
  }

  @Test
  void sendsIfNoneMatchAndHandles304() {
    var pair = TestKeys.rsa();
    body.set(TestKeys.jwksJson(TestKeys.jwk(pair, "kid-1")));
    assertThat(fetcher().fetch("\"etag-1\"")).isPresent();
    assertThat(requestIfNoneMatch.get()).isEqualTo("\"etag-1\"");
    status.set(304);
    var fetched = fetcher().fetch("\"etag-1\"");
    assertThat(fetched).isPresent();
    assertThat(fetched.get().notModified()).isTrue();
  }

  @Test
  void returnsEmptyForErrorsInvalidBodiesAndEmptyKeys() {
    status.set(500);
    assertThat(fetcher().fetch(null)).isEmpty();
    status.set(200);
    body.set("not-json");
    assertThat(fetcher().fetch(null)).isEmpty();
    body.set("{\"keys\":[]}");
    assertThat(fetcher().fetch(null)).isEmpty();
    body.set("{\"keys\":\"no\"}");
    assertThat(fetcher().fetch(null)).isEmpty();
    body.set("[]");
    assertThat(fetcher().fetch(null)).isEmpty();
    var pair = TestKeys.rsa();
    body.set("{\"keys\":[{\"kty\":\"EC\"}]}");
    assertThat(fetcher().fetch(null)).isEmpty();
    body.set(TestKeys.jwksJson(TestKeys.jwk(pair, "kid-1")));
    cacheControl.set(null);
    etag.set(null);
    Map<String, Object> map = Map.of();
    assertThat(map).isEmpty();
    var fetched = fetcher().fetch(null);
    assertThat(fetched).isPresent();
    assertThat(fetched.get().maxAge()).isNull();
    assertThat(fetched.get().etag()).isNull();
  }

  @Test
  void networkErrorReturnsEmpty() {
    HttpJwksFetcher bad =
        new HttpJwksFetcher(
            RestClient.builder().build(), URI.create("http://127.0.0.1:1/jwks.json"));
    assertThat(bad.fetch(null)).isEmpty();
  }

  @Test
  void parseMaxAgeHandlesVariants() {
    assertThat(HttpJwksFetcher.parseMaxAge(null)).isNull();
    assertThat(HttpJwksFetcher.parseMaxAge("no-cache")).isNull();
    assertThat(HttpJwksFetcher.parseMaxAge("max-age=0")).isEqualTo(Duration.ZERO);
    assertThat(HttpJwksFetcher.parseMaxAge("max-age=-5")).isNull();
    assertThat(HttpJwksFetcher.parseMaxAge("max-age=abc")).isNull();
  }

  @Test
  void oversizedJwksBodyReturnsEmptyInsteadOfBufferingUnbounded() {
    body.set("{\"keys\":[],\"padding\":\"" + "a".repeat(70000) + "\"}");
    assertThat(fetcher().fetch(null)).isEmpty();
  }

  @Test
  void duplicateKeysDeepNestingAndOversizedStringsAreRejectedByStrictMapper() {
    var pair = TestKeys.rsa();
    String valid = TestKeys.jwksJson(TestKeys.jwk(pair, "kid-1"));
    // Duplicate top-level key: last value is a valid JWKS, so an unconstrained parser succeeds.
    body.set(valid.replaceFirst("\\{", "{\"keys\":[],"));
    assertThat(fetcher().fetch(null)).isEmpty();
    // 3000-char unknown extra property exceeds maxStringLength=2048 on an otherwise valid JWKS.
    body.set(valid.replaceFirst("\\}$", ",\"extra\":\"" + "a".repeat(3000) + "\"}"));
    assertThat(fetcher().fetch(null)).isEmpty();
    // Deep unknown extra property exceeds maxNestingDepth=10 on an otherwise valid JWKS.
    body.set(
        valid.replaceFirst(
            "\\}$", ",\"extra\":" + "{\"a\":".repeat(12) + "1" + "}".repeat(12) + "}"));
    assertThat(fetcher().fetch(null)).isEmpty();
    body.set(valid);
    assertThat(fetcher().fetch(null)).isPresent();
  }

  @Test
  void productionClientDoesNotFollowRedirects() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      var pair = TestKeys.rsa();
      server.respondWith(
          "/.well-known/jwks.json",
          request -> new StubResponse(302, Map.of("Location", "/redirected"), ""));
      server.respondWith(
          "/redirected",
          request -> StubResponse.of(200, TestKeys.jwksJson(TestKeys.jwk(pair, "kid-1"))));
      AuthProperties properties =
          new AuthProperties(
              URI.create(server.baseUrl() + "/.well-known/jwks.json"),
              "https://casino.gnovoab.com",
              "casino-api",
              Duration.ofSeconds(1),
              Duration.ofSeconds(1),
              Duration.ofSeconds(300),
              Duration.ofSeconds(30),
              4096,
              Duration.ZERO);
      HttpJwksFetcher client = HttpJwksFetcher.create(properties);
      assertThat(client.fetch(null)).isEmpty();
      assertThat(server.requests())
          .extracting(HttpStubServer.RecordedRequest::path)
          .containsExactly("/.well-known/jwks.json");
    }
  }
}
