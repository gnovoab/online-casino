package com.gnovoab.virtualsports.football.sportsbook.support;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JDK HTTP stub with queued responses and recorded requests for adapter tests. */
public class HttpStubServer implements AutoCloseable {

  public record StubResponse(int status, Map<String, String> headers, String body) {
    public static StubResponse of(int status, String body) {
      return new StubResponse(status, Map.of(), body);
    }
  }

  public record RecordedRequest(
      String method, String path, String query, Map<String, String> headers, String body) {
    public @org.jspecify.annotations.Nullable String header(String name) {
      return headers.get(name.toLowerCase(java.util.Locale.ROOT));
    }
  }

  private final HttpServer server;
  private final java.util.concurrent.ExecutorService executor =
      java.util.concurrent.Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "http-stub-server");
        thread.setDaemon(true);
        return thread;
      });
  private final Deque<StubResponse> responses = new ArrayDeque<>();
  private final List<RecordedRequest> requests = new ArrayList<>();
  private final Map<String, StubResponse> staticResponses =
      new java.util.concurrent.ConcurrentHashMap<>();
  private final Map<String, ResponseFactory> dynamicResponses =
      new java.util.concurrent.ConcurrentHashMap<>();

  @FunctionalInterface
  public interface ResponseFactory {
    StubResponse respond(RecordedRequest request);
  }

  public HttpStubServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          Map<String, String> headers = new LinkedHashMap<>();
          exchange
              .getRequestHeaders()
              .forEach((key, values) ->
                  headers.put(key.toLowerCase(java.util.Locale.ROOT), values.get(0)));
          String body =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          synchronized (this) {
            requests.add(
                new RecordedRequest(
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getQuery(),
                    headers,
                    body));
          }
          String path = exchange.getRequestURI().getPath();
          StubResponse response = staticResponses.get(path);
          if (response == null) {
            synchronized (this) {
              response = responses.isEmpty() ? null : responses.poll();
            }
          }
          if (response == null) {
            ResponseFactory factory = dynamicResponses.get(path);
            RecordedRequest recorded;
            synchronized (this) {
              recorded = requests.get(requests.size() - 1);
            }
            if (factory != null) {
              response = factory.respond(recorded);
            }
          }
          if (response == null) {
            response = StubResponse.of(500, "");
          }
          response.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
          byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
          if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
          }
          exchange.close();
        });
    server.setExecutor(executor);
    server.start();
  }

  public synchronized HttpStubServer enqueue(StubResponse response) {
    responses.add(response);
    return this;
  }

  public synchronized List<RecordedRequest> requests() {
    return List.copyOf(requests);
  }

  public void respondAlways(String path, StubResponse response) {
    staticResponses.put(path, response);
  }

  public void respondWith(String path, ResponseFactory factory) {
    dynamicResponses.put(path, factory);
  }

  public synchronized void clear() {
    responses.clear();
    requests.clear();
    staticResponses.clear();
    dynamicResponses.clear();
  }

  public synchronized void clearRequests() {
    requests.clear();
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
