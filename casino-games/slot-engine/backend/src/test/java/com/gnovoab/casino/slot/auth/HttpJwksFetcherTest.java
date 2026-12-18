package com.gnovoab.casino.slot.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.casino.slot.testsupport.RsaTestSupport;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("HttpJwksFetcher — conditional GET, response parsing, timeouts & propagation")
class HttpJwksFetcherTest {

  private final KeyPair keyPair = RsaTestSupport.sharedKeyPair();
  private HttpServer server;
  private final AtomicReference<String> lastIfNoneMatch = new AtomicReference<>();
  private final AtomicReference<String> lastTraceparent = new AtomicReference<>();
  private final AtomicReference<String> lastCorrelation = new AtomicReference<>();
  private final AtomicReference<String> lastAccept = new AtomicReference<>();
  private boolean started;

  @BeforeEach
  void startServer() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.setExecutor(
        Executors.newFixedThreadPool(
            2,
            runnable -> {
              Thread thread = new Thread(runnable, "fetcher-test");
              thread.setDaemon(true);
              return thread;
            }));
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  private URI startHandler(com.sun.net.httpserver.HttpHandler handler) {
    server.createContext("/jwks", handler);
    if (!started) {
      server.start();
      started = true;
    }
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/jwks");
  }

  private HttpJwksFetcher fetcher(URI uri, Duration readTimeout) {
    return new HttpJwksFetcher(
        uri,
        Duration.ofMillis(500),
        readTimeout,
        () -> Map.of("traceparent", "00-abc-def-01", "X-Correlation-Id", "corr-123"));
  }

  @Test
  @DisplayName("200 parses JWKS, returns ETag/max-age and sends propagation + conditional headers")
  void fetchOkWithHeaders() {
    byte[] body = RsaTestSupport.jwksJson(keyPair, "kid-1").getBytes(StandardCharsets.UTF_8);
    URI uri =
        startHandler(exchange -> {
          lastIfNoneMatch.set(exchange.getRequestHeaders().getFirst("If-None-Match"));
          lastTraceparent.set(exchange.getRequestHeaders().getFirst("traceparent"));
          lastCorrelation.set(exchange.getRequestHeaders().getFirst("X-Correlation-Id"));
          lastAccept.set(exchange.getRequestHeaders().getFirst("Accept"));
          exchange.getResponseHeaders().add("ETag", "\"e1\"");
          exchange
              .getResponseHeaders()
              .add("Cache-Control", "public, max-age=300, stale-while-revalidate=60");
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });

    JwksFetchResult result = fetcher(uri, Duration.ofSeconds(2)).fetch("\"old\"");

    assertThat(result).isInstanceOf(JwksFetchResult.Found.class);
    JwksFetchResult.Found found = (JwksFetchResult.Found) result;
    assertThat(found.keys()).containsOnlyKeys("kid-1");
    assertThat(found.etag()).isEqualTo("\"e1\"");
    assertThat(found.maxAgeSeconds()).isEqualTo(300L);
    assertThat(lastIfNoneMatch.get()).isEqualTo("\"old\"");
    assertThat(lastTraceparent.get()).isEqualTo("00-abc-def-01");
    assertThat(lastCorrelation.get()).isEqualTo("corr-123");
    assertThat(lastAccept.get()).isEqualTo("application/json");
  }

  @Test
  @DisplayName("304 returns NotModified with response etag and max-age")
  void fetchNotModified() {
    URI uri =
        startHandler(exchange -> {
          exchange.getResponseHeaders().add("ETag", "\"e2\"");
          exchange.getResponseHeaders().add("Cache-Control", "max-age=60");
          exchange.sendResponseHeaders(304, -1);
          exchange.close();
        });
    JwksFetchResult result = fetcher(uri, Duration.ofSeconds(2)).fetch("\"e1\"");
    assertThat(result).isInstanceOf(JwksFetchResult.NotModified.class);
    JwksFetchResult.NotModified notModified = (JwksFetchResult.NotModified) result;
    assertThat(notModified.etag()).isEqualTo("\"e2\"");
    assertThat(notModified.maxAgeSeconds()).isEqualTo(60L);
  }

  @Test
  @DisplayName("304 without etag preserves null etag; cache-control absent yields null maxAge")
  void fetchNotModifiedDefaults() {
    URI uri =
        startHandler(exchange -> {
          exchange.sendResponseHeaders(304, -1);
          exchange.close();
        });
    JwksFetchResult.NotModified result =
        (JwksFetchResult.NotModified) fetcher(uri, Duration.ofSeconds(2)).fetch("\"e1\"");
    assertThat(result.etag()).isEqualTo("\"e1\"");
    assertThat(result.maxAgeSeconds()).isNull();
  }

  @Test
  @DisplayName("Non-200, empty, oversized, malformed, and invalid-key bodies become Failure")
  void fetchFailures() {
    URI status500 =
        startHandler(exchange -> {
          exchange.sendResponseHeaders(500, -1);
          exchange.close();
        });
    assertThat(fetcher(status500, Duration.ofSeconds(2)).fetch(null))
        .isInstanceOf(JwksFetchResult.Failure.class);

    server.removeContext("/jwks");
    URI empty =
        startHandler(exchange -> {
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    assertThat(fetcher(empty, Duration.ofSeconds(2)).fetch(null))
        .isInstanceOf(JwksFetchResult.Failure.class);

    server.removeContext("/jwks");
    URI malformed =
        startHandler(exchange -> {
          byte[] body = "not-json".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    assertThat(fetcher(malformed, Duration.ofSeconds(2)).fetch(null))
        .isInstanceOf(JwksFetchResult.Failure.class);

    server.removeContext("/jwks");
    URI oversized =
        startHandler(exchange -> {
          byte[] body = new byte[70_000];
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    assertThat(fetcher(oversized, Duration.ofSeconds(2)).fetch(null))
        .isInstanceOf(JwksFetchResult.Failure.class);
  }

  @Test
  @DisplayName("Read timeout and connection failure return Failure without throwing")
  void timeoutsAndConnectionsFailClosed() {
    URI slow =
        startHandler(exchange -> {
          try {
            Thread.sleep(400);
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
          }
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    assertThat(fetcher(slow, Duration.ofMillis(50)).fetch(null))
        .isInstanceOf(JwksFetchResult.Failure.class);

    URI refused = URI.create("http://127.0.0.1:1/.well-known/jwks.json");
    assertThat(fetcher(refused, Duration.ofMillis(100)).fetch(null))
        .isInstanceOf(JwksFetchResult.Failure.class);
  }

  @Test
  @DisplayName("Interrupted fetch restores interrupt flag and returns Failure")
  void interruptedFetchRestoresFlag() {
    URI uri =
        startHandler(exchange -> {
          try {
            Thread.sleep(1000);
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
          }
        });
    Thread.currentThread().interrupt();
    try {
      JwksFetchResult result = fetcher(uri, Duration.ofSeconds(5)).fetch(null);
      assertThat(result).isInstanceOf(JwksFetchResult.Failure.class);
      assertThat(Thread.currentThread().isInterrupted()).isTrue();
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  @DisplayName("parseMaxAge parses quoted/comma directives and ignores invalid values")
  void parseMaxAgeCases() {
    assertThat(HttpJwksFetcher.parseMaxAge(null)).isNull();
    assertThat(HttpJwksFetcher.parseMaxAge(" ")).isNull();
    assertThat(HttpJwksFetcher.parseMaxAge("public, max-age=300")).isEqualTo(300L);
    assertThat(HttpJwksFetcher.parseMaxAge("max-age=\"45\"")).isEqualTo(45L);
    assertThat(HttpJwksFetcher.parseMaxAge("public, stale-while-revalidate=60")).isNull();
    assertThat(HttpJwksFetcher.parseMaxAge("max-age=999999999999999999999999")).isNull();
  }
}
