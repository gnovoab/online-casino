package com.gnovoab.virtualsports.football.sportsbook.feed;

import org.jspecify.annotations.Nullable;

/** Raw Kafka record metadata + payload passed to ingestion (no HTTP/Kafka producer usage). */
public record FeedRecordContext(
    String topic,
    int partition,
    long offset,
    @Nullable String key,
    byte[] payload,
    String headersJson,
    @Nullable String traceParent,
    @Nullable String traceState,
    @Nullable String correlationId) {

  public FeedRecordContext {
    payload = payload == null ? new byte[0] : payload.clone();
  }
}
