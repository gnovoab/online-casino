package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.MatchSnapshot.MarketSnapshot;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.MatchSnapshot.SelectionSnapshot;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * RestClient adapter for the read-only Engine Snapshot API. Disabled by default; when enabled it
 * sends the configured read-only reader token and never runs inside the Kafka consumer poll path.
 */
public class HttpSnapshotRecoveryClient implements SnapshotRecoveryPort {

  private final RestClient restClient;
  private final FeedProperties properties;
  private final JsonMapper jsonMapper;
  private final String baseUrl;

  public HttpSnapshotRecoveryClient(
      RestClient restClient, FeedProperties properties, JsonMapper jsonMapper) {
    this.restClient = restClient;
    this.properties = properties;
    this.jsonMapper = jsonMapper;
    String base = properties.snapshotBaseUrl().toString();
    this.baseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
  }

  public static HttpSnapshotRecoveryClient create(
      FeedProperties properties, JsonMapper jsonMapper) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(Duration.ofSeconds(1));
    factory.setReadTimeout(Duration.ofSeconds(3));
    return new HttpSnapshotRecoveryClient(
        RestClient.builder().requestFactory(factory).build(), properties, jsonMapper);
  }

  @Override
  public List<MatchSnapshot> fetchActiveMatches() {
    if (!properties.snapshotEnabled()) {
      return List.of();
    }
    try {
      String body =
          restClient
              .get()
              .uri(URI.create(baseUrl + "/v1/matches/active?page=0&pageSize=100"))
              .accept(MediaType.APPLICATION_JSON)
              .headers(this::applyAuth)
              .retrieve()
              .body(String.class);
      JsonNode root = body == null ? null : jsonMapper.readTree(body);
      if (root == null || !root.isObject()) {
        return List.of();
      }
      JsonNode items = root.get("items");
      if (items == null || !items.isArray()) {
        return List.of();
      }
      List<MatchSnapshot> snapshots = new ArrayList<>();
      for (JsonNode item : items) {
        MatchSnapshot snapshot = parseMatch(item);
        if (snapshot != null) {
          snapshots.add(snapshot);
        }
      }
      return snapshots;
    } catch (RuntimeException ex) {
      return List.of();
    }
  }

  @Override
  public Optional<MatchSnapshot> fetchSnapshot(String seriesId) {
    if (!properties.snapshotEnabled()) {
      return Optional.empty();
    }
    try {
      String body =
          restClient
              .get()
              .uri(URI.create(baseUrl + "/v1/matches/" + seriesId + "/snapshot"))
              .accept(MediaType.APPLICATION_JSON)
              .headers(this::applyAuth)
              .retrieve()
              .body(String.class);
      JsonNode root = body == null ? null : jsonMapper.readTree(body);
      if (root == null || !root.isObject()) {
        return Optional.empty();
      }
      return Optional.ofNullable(parseMatch(root.get("snapshot")));
    } catch (RuntimeException ex) {
      return Optional.empty();
    }
  }

  private void applyAuth(HttpHeaders headers) {
    String token = properties.snapshotBearerToken();
    if (!token.isBlank()) {
      headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }
  }

  private @Nullable MatchSnapshot parseMatch(@Nullable JsonNode node) {
    if (node == null || !node.isObject()) {
      return null;
    }
    try {
      String seriesId = requiredText(node, "seriesId");
      String competitionId = requiredText(node, "competitionId");
      String competitionName = requiredText(node, "competitionName");
      String homeTeam = requiredText(node, "homeTeam");
      String awayTeam = requiredText(node, "awayTeam");
      Instant kickoffAt = Instant.parse(requiredText(node, "kickoffAt"));
      long lastSequenceNumber = requiredLong(node, "lastSequenceNumber");
      JsonNode marketsNode = node.get("markets");
      if (marketsNode == null || !marketsNode.isArray()) {
        return null;
      }
      List<MatchSnapshot.MarketSnapshot> markets = new ArrayList<>();
      for (JsonNode marketNode : marketsNode) {
        MatchSnapshot.MarketSnapshot market = parseMarket(marketNode);
        if (market != null) {
          markets.add(market);
        }
      }
      return new MatchSnapshot(
          seriesId,
          competitionId,
          competitionName,
          homeTeam,
          awayTeam,
          kickoffAt,
          lastSequenceNumber,
          markets);
    } catch (RuntimeException ex) {
      return null;
    }
  }

  private @Nullable MarketSnapshot parseMarket(JsonNode node) {
    if (node == null || !node.isObject()) {
      return null;
    }
    try {
      String marketId = requiredText(node, "marketId");
      String name = requiredText(node, "name");
      SelectionStatus status = SelectionStatus.valueOf(requiredText(node, "status"));
      JsonNode selectionsNode = node.get("selections");
      if (selectionsNode == null || !selectionsNode.isArray()) {
        return null;
      }
      List<MatchSnapshot.SelectionSnapshot> selections = new ArrayList<>();
      for (JsonNode selectionNode : selectionsNode) {
        MatchSnapshot.SelectionSnapshot selection = parseSelection(selectionNode);
        if (selection != null) {
          selections.add(selection);
        }
      }
      return new MatchSnapshot.MarketSnapshot(marketId, name, status, selections);
    } catch (RuntimeException ex) {
      return null;
    }
  }

  private @Nullable SelectionSnapshot parseSelection(JsonNode node) {
    if (node == null || !node.isObject()) {
      return null;
    }
    try {
      String selectionCode = requiredText(node, "selectionCode");
      SelectionStatus status = SelectionStatus.valueOf(requiredText(node, "status"));
      BigDecimal odds = new BigDecimal(requiredText(node, "odds"));
      long oddsVersion = requiredLong(node, "oddsVersion");
      Instant validUntil = Instant.parse(requiredText(node, "validUntil"));
      MatchSnapshot.ResultSnapshot result = null;
      JsonNode resultNode = node.get("result");
      if (resultNode != null && resultNode.isObject()) {
        String value = requiredText(resultNode, "result");
        JsonNode partialNode = resultNode.get("partial");
        boolean partial = partialNode != null && partialNode.isBoolean() && partialNode.asBoolean();
        result = new MatchSnapshot.ResultSnapshot(SelectionResultValue.valueOf(value), partial);
      }
      return new MatchSnapshot.SelectionSnapshot(
          selectionCode, status, odds, oddsVersion, validUntil, result);
    } catch (RuntimeException ex) {
      return null;
    }
  }

  private static String requiredText(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || !value.isString()) {
      throw new IllegalArgumentException("missing field " + field);
    }
    return value.asString();
  }

  private static long requiredLong(JsonNode node, String field) {
    JsonNode value = node.get(field);
    if (value == null || !value.isIntegralNumber()) {
      throw new IllegalArgumentException("missing field " + field);
    }
    return value.asLong();
  }
}
