package com.gnovoab.casino.slot.testsupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;

/** Minimal JDK HTTP stub with queued responses, per-path responders, and request recording. */
public final class HttpStubServer implements AutoCloseable {

  public record StubResponse(int status, Map<String, String> headers, String body) {
    public static StubResponse of(int status, String body) {
      return new StubResponse(status, Map.of(), body);
    }

    public static StubResponse json(int status, String body) {
      return new StubResponse(status, Map.of("Content-Type", "application/json"), body);
    }

    public static StubResponse problem(int status, String body) {
      return new StubResponse(
          status, Map.of("Content-Type", "application/problem+json; charset=utf-8"), body);
    }

    public static StubResponse withRetryAfter(int status, String body, String retryAfter) {
      return new StubResponse(
          status,
          Map.of(
              "Content-Type", "application/problem+json; charset=utf-8", "Retry-After", retryAfter),
          body);
    }
  }

  public record RecordedRequest(
      String method, String path, String query, Map<String, String> headers, String body) {
    public @Nullable String header(String name) {
      return headers.get(name.toLowerCase(Locale.ROOT));
    }
  }

  @FunctionalInterface
  public interface ResponseFactory {
    StubResponse respond(RecordedRequest request);
  }

  private final HttpServer server;
  private final ExecutorService executor =
      Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "slot-http-stub");
        thread.setDaemon(true);
        return thread;
      });
  private final Deque<StubResponse> responses = new ArrayDeque<>();
  private final List<RecordedRequest> requests = new ArrayList<>();
  private final Map<String, ResponseFactory> responders = new ConcurrentHashMap<>();

  public HttpStubServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", this::handle);
    server.setExecutor(executor);
    server.start();
  }

  private void handle(HttpExchange exchange) throws IOException {
    try {
      Map<String, String> headers = new LinkedHashMap<>();
      exchange
          .getRequestHeaders()
          .forEach((key, values) -> headers.put(key.toLowerCase(Locale.ROOT), values.get(0)));
      String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      RecordedRequest recorded =
          new RecordedRequest(
              exchange.getRequestMethod(),
              exchange.getRequestURI().getPath(),
              exchange.getRequestURI().getQuery(),
              headers,
              body);
      synchronized (this) {
        requests.add(recorded);
      }
      ResponseFactory responder = responders.get(recorded.path());
      StubResponse response;
      if (responder != null) {
        response = responder.respond(recorded);
      } else {
        synchronized (this) {
          response = responses.isEmpty() ? null : responses.poll();
        }
      }
      if (response == null) {
        response = StubResponse.of(500, "");
      }
      response.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
      byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
      try {
        exchange.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
          exchange.getResponseBody().write(bytes);
        }
      } catch (IOException ignored) {
        // Client timeout/cancel/oversized-body abort may close the connection early.
      }
    } finally {
      exchange.close();
    }
  }

  public synchronized HttpStubServer enqueue(StubResponse response) {
    responses.add(response);
    return this;
  }

  public void respondWith(String path, ResponseFactory factory) {
    responders.put(path, factory);
  }

  public synchronized List<RecordedRequest> requests() {
    return List.copyOf(requests);
  }

  public synchronized void clearRequests() {
    requests.clear();
  }

  public synchronized void reset() {
    responses.clear();
    requests.clear();
    responders.clear();
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  @Override
  public void close() {
    server.stop(0);
    executor.shutdownNow();
  }
}
