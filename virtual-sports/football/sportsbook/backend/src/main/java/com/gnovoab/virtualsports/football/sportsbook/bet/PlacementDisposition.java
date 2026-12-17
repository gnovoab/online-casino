package com.gnovoab.virtualsports.football.sportsbook.bet;

/** HTTP disposition mapping: 201 Created (OPEN), 200 replay, 202 durable non-confirmed state. */
public enum PlacementDisposition {
  CREATED,
  REPLAYED,
  PENDING
}
