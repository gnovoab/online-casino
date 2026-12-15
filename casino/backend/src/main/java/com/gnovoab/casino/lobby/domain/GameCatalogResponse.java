package com.gnovoab.casino.lobby.domain;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(description = "Public lobby game catalog")
public record GameCatalogResponse(
    @Schema(description = "Catalog items, optionally filtered by category")
        List<GameCatalogItem> games) {}
