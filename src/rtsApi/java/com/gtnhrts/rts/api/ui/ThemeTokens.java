package com.gtnhrts.rts.api.ui;

import java.util.Map;
import java.util.Objects;

public record ThemeTokens(
        String id,
        boolean dark,
        Map<String, Integer> colors,
        Map<String, Double> metrics,
        boolean glass,
        boolean animation) {

    public ThemeTokens {
        Objects.requireNonNull(id, "id");
        colors = Map.copyOf(Objects.requireNonNull(colors, "colors"));
        metrics = Map.copyOf(Objects.requireNonNull(metrics, "metrics"));
    }
}
