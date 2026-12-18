package com.gnovoab.virtualsports.football.engine.outbox;

/** Ordered single-owner transactional outbox relay lifecycle port. */
@FunctionalInterface
public interface OutboxRelay {

  /** Publishes pending outbox rows in commit order or returns without progress when not leader. */
  RelayResult relayPending();
}
