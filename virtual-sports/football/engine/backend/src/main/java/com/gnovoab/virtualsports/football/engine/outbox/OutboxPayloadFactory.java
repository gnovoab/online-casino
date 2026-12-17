package com.gnovoab.virtualsports.football.engine.outbox;

import java.util.UUID;

/** Builds the contract payload object once the sequence number and messageId are allocated. */
@FunctionalInterface
public interface OutboxPayloadFactory {

  Object build(long sequenceNumber, UUID messageId);
}
