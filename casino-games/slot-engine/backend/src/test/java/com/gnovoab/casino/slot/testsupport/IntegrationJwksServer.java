package com.gnovoab.casino.slot.testsupport;

import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared local casino JWKS HTTP server for {@code @SpringBootTest} auth tests. Uses a daemon
 * executor so it never keeps the test JVM alive.
 */
public final class IntegrationJwksServer {

  private static final KeyPair KEY_PAIR = RsaTestSupport.sharedKeyPair();
  private static final IntegrationJwksServer INSTANCE = new IntegrationJwksServer();

  private final HttpServer server;
  private final AtomicInteger requestCount = new AtomicInteger();
  private final AtomicLong etagCounter = new AtomicLong();
  private volatile String etag = "\"test-etag-1\"";
  private volatile boolean conditional304 = true;
  private volatile int statusOverride = 200;

  private IntegrationJwksServer() {
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setExecutor(
          Executors.newFixedThreadPool(
              4,
              runnable -> {
                Thread thread = new Thread(runnable, "test-jwks-server");
                thread.setDaemon(true);
                return thread;
              }));
      server.createContext(
          "/.well-known/jwks.json",
          exchange -> {
            requestCount.incrementAndGet();
            String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
            if (statusOverride != 200) {
              byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
              exchange.sendResponseHeaders(statusOverride, body.length);
              try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
              }
              return;
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("Cache-Control", "public, max-age=300");
            if (conditional304 && etag != null && etag.equals(ifNoneMatch)) {
              exchange.getResponseHeaders().add("ETag", etag);
              exchange.sendResponseHeaders(304, -1);
              exchange.close();
              return;
            }
            exchange.getResponseHeaders().add("ETag", etag);
            byte[] body =
                RsaTestSupport.jwksJson(KEY_PAIR, RsaTestSupport.DEFAULT_KID)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
              out.write(body);
            }
          });
      server.start();
    } catch (Exception ex) {
      throw new IllegalStateException("Unable to start test JWKS server", ex);
    }
  }

  public static IntegrationJwksServer get() {
    return INSTANCE;
  }

  public String url() {
    return "http://127.0.0.1:" + server.getAddress().getPort() + "/.well-known/jwks.json";
  }

  public KeyPair keyPair() {
    return KEY_PAIR;
  }

  public String signToken(
      String kid,
      String issuer,
      String audience,
      String subject,
      long expEpoch,
      @org.jspecify.annotations.Nullable Long nbfEpoch) {
    return RsaTestSupport.token(
        KEY_PAIR.getPrivate(), kid, issuer, audience, subject, expEpoch, nbfEpoch);
  }

  public String signValidToken(java.util.UUID playerId, long nowEpoch) {
    return signToken(
        RsaTestSupport.DEFAULT_KID,
        RsaTestSupport.DEFAULT_ISSUER,
        RsaTestSupport.DEFAULT_AUDIENCE,
        playerId.toString(),
        nowEpoch + 900L,
        null);
  }

  public int requestCount() {
    return requestCount.get();
  }

  public void resetCounters() {
    requestCount.set(0);
  }

  public void setStatusOverride(int status) {
    this.statusOverride = status;
  }

  public void setConditional304(boolean enabled) {
    this.conditional304 = enabled;
  }

  public void rotateEtag() {
    this.etag = "\"test-etag-" + etagCounter.incrementAndGet() + "\"";
  }

  public String etag() {
    return etag;
  }

  public String basicAuthHeader(String token) {
    return "Bearer " + token;
  }

  public static String base64(String value) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(value.getBytes(StandardCharsets.UTF_8));
  }
}
