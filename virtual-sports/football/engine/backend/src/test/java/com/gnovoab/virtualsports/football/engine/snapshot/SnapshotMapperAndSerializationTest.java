package com.gnovoab.virtualsports.football.engine.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import com.gnovoab.virtualsports.football.engine.match.MarketStatus;
import com.gnovoab.virtualsports.football.engine.match.SelectionResultValue;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MarketRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.MatchRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.ResultRow;
import com.gnovoab.virtualsports.football.engine.snapshot.persistence.SnapshotQueryRepository.SelectionRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("SnapshotMapper and Snapshot wire serialization")
class SnapshotMapperAndSerializationTest {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  @Test
  @DisplayName("maps rows into snapshot DTOs with sorted markets/selections and formatted odds")
  void mapsRowsIntoSortedSnapshot() {
    UUID marketId = UUID.randomUUID();
    UUID homeId = UUID.randomUUID();
    UUID drawId = UUID.randomUUID();
    UUID awayId = UUID.randomUUID();
    MatchRow match =
        new MatchRow(
            "vf-20261217-010",
            "virtual-league-s1",
            "Virtual Soccer League — Slice 1",
            "Northbridge FC",
            "Riverside Athletic",
            Instant.parse("2026-12-17T13:30:00Z"),
            2L);
    MarketRow market =
        new MarketRow(
            marketId, "vf-20261217-010", "1X2", "Match Result (1X2)", MarketStatus.OPEN, 1);
    List<SelectionRow> selections =
        List.of(
            new SelectionRow(
                awayId,
                marketId,
                "AWAY",
                MarketStatus.OPEN,
                new BigDecimal("3.2500"),
                1L,
                Instant.parse("2026-12-17T12:06:00Z"),
                2),
            new SelectionRow(
                homeId,
                marketId,
                "HOME",
                MarketStatus.OPEN,
                new BigDecimal("2.1000"),
                1L,
                Instant.parse("2026-12-17T12:06:00Z"),
                0),
            new SelectionRow(
                drawId,
                marketId,
                "DRAW",
                MarketStatus.OPEN,
                new BigDecimal("3.4000"),
                1L,
                Instant.parse("2026-12-17T12:06:00Z"),
                1));
    Map<UUID, ResultRow> results =
        Map.of(
            homeId,
            new ResultRow(
                homeId,
                SelectionResultValue.WON,
                false,
                Instant.parse("2026-12-17T15:00:00Z"),
                3L));

    MatchSnapshot snapshot =
        new SnapshotMapper()
            .toSnapshot(match, List.of(market), Map.of(marketId, selections), results);

    assertThat(snapshot.seriesId()).isEqualTo("vf-20261217-010");
    assertThat(snapshot.lastSequenceNumber()).isEqualTo(2L);
    assertThat(snapshot.markets()).hasSize(1);
    SnapshotMarket snapshotMarket = snapshot.markets().get(0);
    assertThat(snapshotMarket.marketId()).isEqualTo("1X2");
    assertThat(snapshotMarket.status()).isEqualTo(MarketStatus.OPEN);
    assertThat(snapshotMarket.selections())
        .extracting(SnapshotSelection::selectionCode)
        .containsExactly("HOME", "DRAW", "AWAY");
    assertThat(snapshotMarket.selections())
        .extracting(SnapshotSelection::odds)
        .containsExactly("2.10", "3.40", "3.25");
    assertThat(snapshotMarket.selections().get(0).result())
        .isEqualTo(
            new SnapshotSelectionResult(
                SelectionResultValue.WON, false, Instant.parse("2026-12-17T15:00:00Z"), 3L));
    assertThat(snapshotMarket.selections().get(1).result()).isNull();
  }

  @Test
  @DisplayName("snapshot JSON matches the contract fields and omits absent results")
  void serializesSnapshotWireShape() {
    MatchSnapshot snapshot =
        new MatchSnapshot(
            "vf-20261217-010",
            "virtual-league-s1",
            "Virtual Soccer League — Slice 1",
            "Northbridge FC",
            "Riverside Athletic",
            Instant.parse("2026-12-17T13:30:00Z"),
            2L,
            List.of(
                new SnapshotMarket(
                    "1X2",
                    "Match Result (1X2)",
                    MarketStatus.OPEN,
                    List.of(
                        new SnapshotSelection(
                            "HOME",
                            MarketStatus.OPEN,
                            "2.10",
                            1L,
                            Instant.parse("2026-12-17T12:06:00Z"),
                            null)))));
    MatchSnapshotResponse response =
        new MatchSnapshotResponse(Instant.parse("2026-12-17T12:05:30Z"), snapshot);

    JsonNode json = MAPPER.readTree(MAPPER.writeValueAsString(response));

    assertThat(json.properties().stream().map(Map.Entry::getKey).toList())
        .containsExactlyInAnyOrder("generatedAt", "snapshot");
    JsonNode snapshotNode = json.get("snapshot");
    assertThat(snapshotNode.properties().stream().map(Map.Entry::getKey).toList())
        .containsExactlyInAnyOrder(
            "seriesId",
            "competitionId",
            "competitionName",
            "homeTeam",
            "awayTeam",
            "kickoffAt",
            "lastSequenceNumber",
            "markets");
    JsonNode selection = snapshotNode.get("markets").get(0).get("selections").get(0);
    assertThat(selection.properties().stream().map(Map.Entry::getKey).toList())
        .containsExactlyInAnyOrder("selectionCode", "status", "odds", "oddsVersion", "validUntil");
    assertThat(selection.get("odds").isString()).isTrue();
    assertThat(selection.get("status").stringValue()).isEqualTo("OPEN");
    assertThat(json.get("generatedAt").stringValue()).isEqualTo("2026-12-17T12:05:30Z");
  }

  @Test
  @DisplayName("active-matches response serializes pagination metadata and items")
  void serializesActiveMatchesResponse() {
    ActiveMatchesSnapshotResponse response =
        new ActiveMatchesSnapshotResponse(
            Instant.parse("2026-12-17T12:05:30Z"), List.of(), 0, 20, 0L, 0);

    JsonNode json = MAPPER.readTree(MAPPER.writeValueAsString(response));

    assertThat(json.properties().stream().map(Map.Entry::getKey).toList())
        .containsExactlyInAnyOrder(
            "generatedAt", "items", "page", "pageSize", "totalItems", "totalPages");
    assertThat(json.get("items").isArray()).isTrue();
    assertThat(json.get("page").intValue()).isZero();
    assertThat(json.get("pageSize").intValue()).isEqualTo(20);
  }
}
