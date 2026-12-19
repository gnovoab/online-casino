package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer;
import com.gnovoab.virtualsports.football.sportsbook.support.HttpStubServer.StubResponse;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

@SuppressWarnings("NullAway")
class HttpSnapshotRecoveryClientTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private FeedProperties props(String baseUrl, boolean enabled, String token) {
    return new FeedProperties(
        "vs.soccer.match-events.v1",
        "vs.soccer.sportsbook.dlq.v1",
        true,
        10,
        1000,
        1000,
        10,
        Duration.ofSeconds(60),
        URI.create(baseUrl),
        enabled,
        token);
  }

  private String snapshotJson() {
    return """
    {"seriesId":"vf-1","competitionId":"league","competitionName":"Virtual League",
     "homeTeam":"Home","awayTeam":"Away","kickoffAt":"2026-12-17T13:30:00Z",
     "lastSequenceNumber":2,
     "markets":[{"marketId":"1X2","name":"Match Result","status":"OPEN","selections":[
       {"selectionCode":"HOME","status":"OPEN","odds":"2.10","oddsVersion":1,
        "validUntil":"2026-12-17T12:06:00Z",
        "result":{"result":"WON","partial":false}},
       {"selectionCode":"AWAY","status":"SUSPENDED","odds":"3.00","oddsVersion":2,
        "validUntil":"2026-12-17T12:07:00Z"},
       {"selectionCode":"BAD","status":"OPEN","odds":"x","oddsVersion":1,
        "validUntil":"2026-12-17T12:07:00Z"}
     ]},
     {"marketId":"bad","status":"OPEN","selections":[]}]}
    """;
  }

  private SnapshotRecoveryException.Kind failureKind(Throwable thrown) {
    return ((SnapshotRecoveryException) thrown).kind();
  }

  @Test
  void disabledClientReturnsEmptyWithoutHttp() {
    HttpSnapshotRecoveryClient client =
        HttpSnapshotRecoveryClient.create(props("http://127.0.0.1:1", false, ""));
    assertThat(client.fetchActiveMatches()).isEmpty();
    assertThat(client.fetchSnapshot("vf-1")).isEmpty();
  }

  @Test
  void fetchesActiveMatchesAndSingleSnapshotWithAuthHeader() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      server.enqueue(StubResponse.of(200, "{\"items\":[" + snapshotJson() + "]}"));
      server.enqueue(StubResponse.of(200, "{\"snapshot\":" + snapshotJson() + "}"));
      server.enqueue(StubResponse.of(404, ""));
      server.enqueue(StubResponse.of(200, "{\"snapshot\":null}"));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, "reader-token"));
      var active = client.fetchActiveMatches();
      assertThat(active).hasSize(1);
      var match = active.get(0);
      assertThat(match.seriesId()).isEqualTo("vf-1");
      assertThat(match.lastSequenceNumber()).isEqualTo(2);
      assertThat(match.markets()).hasSize(1);
      assertThat(match.markets().get(0).selections()).hasSize(2);
      var first = match.markets().get(0).selections().get(0);
      var firstResult = java.util.Objects.requireNonNull(first.result());
      assertThat(firstResult.result()).isEqualTo(SelectionResultValue.WON);
      assertThat(first.status()).isEqualTo(SelectionStatus.OPEN);
      assertThat(server.requests().get(0).header("authorization")).isEqualTo("Bearer reader-token");
      assertThat(server.requests().get(0).path()).isEqualTo("/v1/matches/active");
      assertThat(server.requests().get(0).query()).isEqualTo("page=0&pageSize=100");

      assertThat(client.fetchSnapshot("vf-1")).isPresent();
      assertThat(server.requests().get(1).path()).isEqualTo("/v1/matches/vf-1/snapshot");
      assertThat(client.fetchSnapshot("vf-1")).isEmpty();
      assertThat(client.fetchSnapshot("vf-1")).isEmpty();
    }
  }

  @Test
  void surfacesRetryableHttpAndParseFailuresAsErrors() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      server.enqueue(StubResponse.of(503, ""));
      server.enqueue(StubResponse.of(401, ""));
      server.enqueue(StubResponse.of(500, ""));
      server.enqueue(StubResponse.of(200, "not-json"));
      server.enqueue(StubResponse.of(200, "{\"items\":\"no\"}"));
      server.enqueue(StubResponse.of(200, "{\"items\":[{\"seriesId\":1}]}"));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, ""));
      assertThatThrownBy(client::fetchActiveMatches)
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.UNAVAILABLE));
      assertThatThrownBy(client::fetchActiveMatches)
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.UNAUTHORIZED));
      assertThatThrownBy(client::fetchActiveMatches)
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.UNAVAILABLE));
      assertThatThrownBy(client::fetchActiveMatches)
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      assertThatThrownBy(client::fetchActiveMatches)
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      assertThatThrownBy(client::fetchActiveMatches)
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      assertThat(server.requests().get(0).header("authorization")).isNull();
    }
  }

  @Test
  void fetchSnapshotSurfacesMalformedEnvelopeAndUnexpectedStatus() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      server.enqueue(StubResponse.of(200, "not-json"));
      server.enqueue(StubResponse.of(200, "{\"snapshot\":{\"seriesId\":\"x\"}}"));
      server.enqueue(StubResponse.of(400, ""));
      server.enqueue(StubResponse.of(503, ""));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, ""));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(
              ex -> assertThat(((SnapshotRecoveryException) ex).httpStatus()).isEqualTo(400));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.UNAVAILABLE));
    }
  }

  @Test
  void transportFailureIsSurfacedAsRetryableTransportError() throws Exception {
    HttpStubServer dead = new HttpStubServer();
    String baseUrl = dead.baseUrl();
    dead.close();
    HttpSnapshotRecoveryClient client = HttpSnapshotRecoveryClient.create(props(baseUrl, true, ""));
    assertThatThrownBy(client::fetchActiveMatches)
        .isInstanceOf(SnapshotRecoveryException.class)
        .satisfies(
            ex -> assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.TRANSPORT));
    assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
        .isInstanceOf(SnapshotRecoveryException.class)
        .satisfies(
            ex -> assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.TRANSPORT));
  }

  @Test
  void coversTrailingSlashBaseUrlAndNonObjectEnvelopes() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      server.enqueue(StubResponse.of(200, "[]"));
      server.enqueue(StubResponse.of(403, ""));
      server.enqueue(StubResponse.of(429, ""));
      server.enqueue(StubResponse.of(200, "[]"));
      server.enqueue(StubResponse.of(200, "{}"));
      server.enqueue(StubResponse.of(200, ""));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl() + "/", true, ""));
      assertThatThrownBy(client::fetchActiveMatches)
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.UNAUTHORIZED));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex)).isEqualTo(SnapshotRecoveryException.Kind.UNAVAILABLE));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      assertThat(client.fetchSnapshot("vf-1")).isEmpty();
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
    }
  }

  @Test
  void toleratesNullMarketAndSelectionNodesAndMissingPartial() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      String body =
          """
          {"snapshot":{"seriesId":"vf-1","competitionId":"league","competitionName":"Virtual League",
           "homeTeam":"Home","awayTeam":"Away","kickoffAt":"2026-12-17T13:30:00Z",
           "lastSequenceNumber":2,
           "markets":[null,{"marketId":"1X2","name":"Match Result","status":"OPEN","selections":[
             null,
             {"selectionCode":"HOME","status":"OPEN","odds":"2.10","oddsVersion":1,
              "validUntil":"2026-12-17T12:06:00Z",
              "result":{"result":"WON"}}
           ]}]}}
          """;
      server.enqueue(StubResponse.of(200, body));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, ""));
      var snapshot = client.fetchSnapshot("vf-1").orElseThrow();
      assertThat(snapshot.markets()).hasSize(1);
      assertThat(snapshot.markets().get(0).selections()).hasSize(1);
      assertThat(snapshot.markets().get(0).selections().get(0).result().partial()).isFalse();
    }
  }

  @Test
  void rejectsInvalidSeriesIdsAndEncodedPathIsBuiltSafely() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      server.enqueue(StubResponse.of(200, "{\"snapshot\":" + snapshotJson() + "}"));
      server.enqueue(
          StubResponse.of(
              200, "{\"snapshot\":" + snapshotJson().replace("\"vf-1\"", "\"other\"") + "}"));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, ""));
      for (String bad : List.of("../admin", "vf 1", "vf/1", "a".repeat(65))) {
        assertThatThrownBy(() -> client.fetchSnapshot(bad))
            .isInstanceOf(SnapshotRecoveryException.class)
            .satisfies(ex ->
                assertThat(failureKind(ex))
                    .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
      }
      assertThat(server.requests()).isEmpty();
      assertThat(client.fetchSnapshot("vf-1")).isPresent();
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class)
          .satisfies(ex ->
              assertThat(failureKind(ex))
                  .isEqualTo(SnapshotRecoveryException.Kind.INVALID_RESPONSE));
    }
  }

  @Test
  void rejectsOversizedEnvelopesDuplicateKeysAndExcessiveCollections() throws Exception {
    String match = snapshotJson();
    String tooManyItems =
        "{\"items\":["
            + java.util.stream.IntStream.range(0, 101)
                .mapToObj(i -> match.replace("vf-1", "vf-" + i))
                .collect(java.util.stream.Collectors.joining(","))
            + "]}";
    String tooManyMarkets =
        "{\"snapshot\":{\"seriesId\":\"vf-1\",\"competitionId\":\"l\",\"competitionName\":\"L\","
            + "\"homeTeam\":\"H\",\"awayTeam\":\"A\",\"kickoffAt\":\"2026-12-17T13:30:00Z\","
            + "\"lastSequenceNumber\":2,\"markets\":["
            + java.util.stream.IntStream.range(0, 101)
                .mapToObj(i ->
                    "{\"marketId\":\"m"
                        + i
                        + "\",\"name\":\"M\",\"status\":\"OPEN\",\"selections\":[]}")
                .collect(java.util.stream.Collectors.joining(","))
            + "]}}";
    String market =
        "{\"marketId\":\"m\",\"name\":\"M\",\"status\":\"OPEN\",\"selections\":["
            + java.util.stream.IntStream.range(0, 101)
                .mapToObj(i ->
                    "{\"selectionCode\":\"s"
                        + i
                        + "\",\"status\":\"OPEN\",\"odds\":\"2.10\",\"oddsVersion\":1,\"validUntil\":\"2026-12-17T12:06:00Z\"}")
                .collect(java.util.stream.Collectors.joining(","))
            + "]}";
    String tooManySelections =
        "{\"snapshot\":{\"seriesId\":\"vf-1\",\"competitionId\":\"l\",\"competitionName\":\"L\","
            + "\"homeTeam\":\"H\",\"awayTeam\":\"A\",\"kickoffAt\":\"2026-12-17T13:30:00Z\","
            + "\"lastSequenceNumber\":2,\"markets\":["
            + market
            + "]}}";
    String duplicateKeys = "{\"snapshot\":{\"seriesId\":\"vf-1\",\"seriesId\":\"vf-1\"}}";
    String oversized =
        "{\"snapshot\":{\"padding\":\"" + "a".repeat(SnapshotJson.MAX_RESPONSE_BYTES) + "\"}}";
    try (HttpStubServer server = new HttpStubServer()) {
      server.enqueue(StubResponse.of(200, tooManyItems));
      server.enqueue(StubResponse.of(200, tooManyMarkets));
      server.enqueue(StubResponse.of(200, tooManySelections));
      server.enqueue(StubResponse.of(200, duplicateKeys));
      server.enqueue(StubResponse.of(200, oversized));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, ""));
      assertThatThrownBy(client::fetchActiveMatches).isInstanceOf(SnapshotRecoveryException.class);
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class);
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class);
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class);
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class);
    }
  }

  @Test
  void rejectsDeeplyNestedAndOversizedStringJsonBodies() throws Exception {
    String valid = snapshotJson();
    String deep =
        "{\"snapshot\":"
            + valid.replaceFirst(
                "\\}$", ",\"extra\":" + "{\"a\":".repeat(20) + "1" + "}".repeat(20) + "}")
            + "}";
    String longString =
        "{\"snapshot\":"
            + valid.replaceFirst("\\}$", ",\"extra\":\"" + "a".repeat(9000) + "\"")
            + "}";
    try (HttpStubServer server = new HttpStubServer()) {
      server.enqueue(StubResponse.of(200, deep));
      server.enqueue(StubResponse.of(200, longString));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, ""));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class);
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class);
    }
  }

  @Test
  void productionClientDoesNotFollowRedirects() throws Exception {
    try (HttpStubServer server = new HttpStubServer()) {
      server.respondWith(
          "/v1/matches/vf-1/snapshot",
          request -> new StubResponse(302, java.util.Map.of("Location", "/redirected"), ""));
      server.respondWith("/redirected", request -> StubResponse.of(200, "{\"snapshot\":null}"));
      HttpSnapshotRecoveryClient client =
          HttpSnapshotRecoveryClient.create(props(server.baseUrl(), true, ""));
      assertThatThrownBy(() -> client.fetchSnapshot("vf-1"))
          .isInstanceOf(SnapshotRecoveryException.class);
      assertThat(server.requests())
          .extracting(HttpStubServer.RecordedRequest::path)
          .containsExactly("/v1/matches/vf-1/snapshot");
    }
  }
}
