package com.gnovoab.virtualsports.football.engine.league;

import java.time.Instant;
import java.util.UUID;

/** Single active Slice 1 virtual league. */
public record League(
    UUID id, String code, String name, String season, String status, Instant createdAt) {}
