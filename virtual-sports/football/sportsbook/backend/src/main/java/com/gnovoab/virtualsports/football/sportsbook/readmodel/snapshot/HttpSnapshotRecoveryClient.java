package com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot;

import com.gnovoab.virtualsports.football.sportsbook.config.FeedProperties;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionResultValue;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.SelectionStatus;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.MatchSnapshot.MarketSnapshot;
import com.gnovoab.virtualsports.football.sportsbook.readmodel.snapshot.MatchSnapshot.SelectionSnapshot;
import com.gnovoab.virtualsports.football.sportsbook.shared.BoundedHttpBody;
import com.gnovoab.virtualsports.football.sportsbook.shared.OutboundHttpSecurity;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * RestClient adapter for the read-only Engine Snapshot API. Disabled by default; when enabled it
 * sends the configured read-only reader token and never runs inside the Kafka consumer poll path.
 * HTTP 401/403/429/5xx/transport and parse failures surface as {@link SnapshotRecoveryException}
 * for bounded retry/backoff instead of being swallowed into an empty success.
 */
public class HttpSnapshotRecoveryClient implements SnapshotRecoveryPort {

  private static final Pattern SERIES_ID_PATTERN =
      Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$");
  private static final int MAX_ACTIVE_ITEMS = 100;
  private static final int MAX_MARKETS_PER_MATCH = 100;
  private static final int MAX_SELECTIONS_PER_MARKET = 100;

  private final RestClient restClient;
  private final FeedProperties properties;
  private final JsonMapper jsonMapper = SnapshotJson.strictMapper();
  private final String baseUrl;

  public HttpSnapshotRecoveryClient(RestClient restClient, FeedProperties properties) {
    this.restClient = restClient;
    this.properties = properties;
    String base = properties.snapshotBaseUrl().toString();
    this.baseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
  }

  public static HttpSnapshotRecoveryClient create(FeedProperties properties) {
    return new HttpSnapshotRecoveryClient(
        RestClient.builder()
            .requestFactory(
                OutboundHttpSecurity.noRedirectRequestFactory(
                    Duration.ofSeconds(1), Duration.ofSeconds(3)))
            .build(),
        properties);
  }

  @Override
  public List<MatchSnapshot> fetchActiveMatches() {
    if (!properties.snapshotEnabled()) {
      return List.of();
    }
    HttpReply reply = get(URI.create(baseUrl + "/v1/matches/active?page=0&pageSize=100"));
    requireSuccess(reply, false);
    JsonNode root = parseJson(reply.body());
    if (!root.isObject()) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.INVALID_RESPONSE,
          200,
          "snapshot envelope is not an object");
    }
    JsonNode items = root.get("items");
    if (items == null || !items.isArray() || items.size() > MAX_ACTIVE_ITEMS) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.INVALID_RESPONSE, 200, "snapshot items invalid");
    }
    List<MatchSnapshot> snapshots = new ArrayList<>();
    for (JsonNode item : items) {
      MatchSnapshot snapshot = parseMatch(item);
      if (snapshot == null) {
        throw new SnapshotRecoveryException(
            SnapshotRecoveryException.Kind.INVALID_RESPONSE, 200, "invalid match snapshot item");
      }
      snapshots.add(snapshot);
    }
    return snapshots;
  }

  @Override
  public Optional<MatchSnapshot> fetchSnapshot(String seriesId) {
    if (seriesId == null || !SERIES_ID_PATTERN.matcher(seriesId).matches()) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.INVALID_RESPONSE, 0, "invalid snapshot series id");
    }
    if (!properties.snapshotEnabled()) {
      return Optional.empty();
    }
    String encoded = URLEncoder.encode(seriesId, StandardCharsets.UTF_8);
    HttpReply reply = get(URI.create(baseUrl + "/v1/matches/" + encoded + "/snapshot"));
    requireSuccess(reply, true);
    if (reply.status() == 404) {
      return Optional.empty();
    }
    JsonNode root = parseJson(reply.body());
    if (!root.isObject()) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.INVALID_RESPONSE,
          200,
          "snapshot envelope is not an object");
    }
    JsonNode snapshotNode = root.get("snapshot");
    if (snapshotNode == null || snapshotNode.isNull()) {
      return Optional.empty();
    }
    MatchSnapshot snapshot = parseMatch(snapshotNode);
    if (snapshot == null || !seriesId.equals(snapshot.seriesId())) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.INVALID_RESPONSE, 200, "invalid match snapshot");
    }
    return Optional.of(snapshot);
  }

  private HttpReply get(URI uri) {
    try {
      return restClient
          .get()
          .uri(uri)
          .accept(MediaType.APPLICATION_JSON)
          .headers(this::applyAuth)
          .exchange((request, response) -> {
            int status = response.getStatusCode().value();
            try {
              return new HttpReply(
                  status, BoundedHttpBody.readUtf8(response, SnapshotJson.MAX_RESPONSE_BYTES));
            } catch (BoundedHttpBody.BodyTooLargeException ex) {
              throw new SnapshotRecoveryException(
                  SnapshotRecoveryException.Kind.INVALID_RESPONSE,
                  status,
                  "snapshot response too large");
            } catch (IOException ex) {
              throw new SnapshotRecoveryException(
                  SnapshotRecoveryException.Kind.TRANSPORT, 0, "snapshot read failed");
            }
          });
    } catch (SnapshotRecoveryException ex) {
      throw ex;
    } catch (RuntimeException ex) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.TRANSPORT, 0, "snapshot request failed");
    }
  }

  private static void requireSuccess(HttpReply reply, boolean allowNotFound) {
    int status = reply.status();
    if (status == 200 || (allowNotFound && status == 404)) {
      return;
    }
    if (status == 401 || status == 403) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.UNAUTHORIZED, status, "snapshot authorization failed");
    }
    if (status == 429 || status == 503 || status >= 500) {
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.UNAVAILABLE, status, "snapshot service unavailable");
    }
    throw new SnapshotRecoveryException(
        SnapshotRecoveryException.Kind.INVALID_RESPONSE, status, "snapshot unexpected status");
  }

  private JsonNode parseJson(String body) {
    try {
      JsonNode node = body == null || body.isBlank() ? null : jsonMapper.readTree(body);
      if (node == null) {
        throw new SnapshotRecoveryException(
            SnapshotRecoveryException.Kind.INVALID_RESPONSE, 200, "snapshot body is empty");
      }
      return node;
    } catch (JacksonException | SnapshotRecoveryException ex) {
      if (ex instanceof SnapshotRecoveryException recovery) {
        throw recovery;
      }
      throw new SnapshotRecoveryException(
          SnapshotRecoveryException.Kind.INVALID_RESPONSE, 200, "snapshot body is not valid JSON");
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
      if (marketsNode == null
          || !marketsNode.isArray()
          || marketsNode.size() > MAX_MARKETS_PER_MATCH) {
        return null;
      }
      List<MatchSnapshot.MarketSnapshot> markets = new ArrayList<>();
      for (JsonNode marketNode : marketsNode) {
        JsonNode selectionsNode = marketNode == null ? null : marketNode.get("selections");
        if (selectionsNode != null
            && selectionsNode.isArray()
            && selectionsNode.size() > MAX_SELECTIONS_PER_MARKET) {
          return null;
        }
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

  private record HttpReply(int status, String body) {}
}
