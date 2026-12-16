package com.gnovoab.casino.wallet.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("IdempotencyRecord Unit Tests")
class IdempotencyRecordTest {

  private static final Instant NOW = Instant.parse("2026-12-11T10:20:00Z");

  @Test
  @DisplayName(
      "Id equality covers reflexive, equal-distinct, differing-field, null, and foreign-type cases")
  void idEqualsAndHashCodeBranches() {
    UUID walletId = UUID.randomUUID();
    IdempotencyRecord.Id id = new IdempotencyRecord.Id(walletId, "key-12345678");
    IdempotencyRecord.Id sameValues = new IdempotencyRecord.Id(walletId, "key-12345678");

    assertThat(id.equals(id)).isTrue();
    assertThat(id).isEqualTo(sameValues);
    assertThat(id.hashCode()).isEqualTo(sameValues.hashCode());

    assertThat(id).isNotEqualTo(new IdempotencyRecord.Id(UUID.randomUUID(), "key-12345678"));
    assertThat(id).isNotEqualTo(new IdempotencyRecord.Id(walletId, "key-other-9999"));
    assertThat(id).isNotEqualTo(null);
    assertThat(id).isNotEqualTo("not-an-id");
  }

  @Test
  @DisplayName("renew replaces hash/body/timestamps in place for expired-key reuse")
  void renewReplacesStoredPayload() {
    IdempotencyRecord record =
        new IdempotencyRecord(
            UUID.randomUUID(),
            "key-12345678",
            "old-hash",
            200,
            "{\"old\":true}",
            NOW,
            NOW.plusSeconds(60));

    record.renew("new-hash", "{\"new\":true}", NOW.plusSeconds(3600), NOW.plusSeconds(7200));

    assertThat(record.getRequestHash()).isEqualTo("new-hash");
    assertThat(record.getResponseBody()).isEqualTo("{\"new\":true}");
    assertThat(record.getCreatedAt()).isEqualTo(NOW.plusSeconds(3600));
    assertThat(record.getExpiresAt()).isEqualTo(NOW.plusSeconds(7200));
  }
}
