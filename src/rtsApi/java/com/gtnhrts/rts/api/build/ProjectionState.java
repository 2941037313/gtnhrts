package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable read-only projection derived for a plan. Amount maps hold non-negative values and are
 * copied defensively; blocked cells are listed explicitly. {@code stale=true} means the projection
 * must not be treated as executable. The required/available/missing relation is computed by
 * P081/P087; this API value object deliberately does not guess that policy.
 */
public record ProjectionState(
        String planId,
        Map<GridPos, ProjectionStatus> cells,
        Map<ItemKey, Integer> required,
        Map<ItemKey, Integer> available,
        Map<ItemKey, Integer> missing,
        List<GridPos> blocked,
        boolean stale) {

    public ProjectionState {
        Objects.requireNonNull(planId, "planId");
        cells = Map.copyOf(Objects.requireNonNull(cells, "cells"));
        required = Map.copyOf(Objects.requireNonNull(required, "required"));
        available = Map.copyOf(Objects.requireNonNull(available, "available"));
        missing = Map.copyOf(Objects.requireNonNull(missing, "missing"));
        requireNonNegative(required, "required");
        requireNonNegative(available, "available");
        requireNonNegative(missing, "missing");
        blocked = List.copyOf(Objects.requireNonNull(blocked, "blocked"));
    }

    private static void requireNonNegative(Map<ItemKey, Integer> amounts, String name) {
        for (Map.Entry<ItemKey, Integer> entry : amounts.entrySet()) {
            if (entry.getValue() < 0) {
                throw new IllegalArgumentException(name + " amounts must be >= 0");
            }
        }
    }
}
