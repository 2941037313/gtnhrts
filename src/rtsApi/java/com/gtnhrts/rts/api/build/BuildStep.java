package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable build step. {@code index} is non-negative; {@code dependsOn} may only reference
 * strictly smaller indices (topological order); {@code materialCost} has non-negative amounts per
 * item. Collections are immutable copies and reject null entries.
 */
public record BuildStep(
        int index,
        BuildStepKind kind,
        List<PlacementCell> cells,
        Set<Integer> dependsOn,
        boolean atomic,
        Map<ItemKey, Integer> materialCost) {

    public BuildStep {
        if (index < 0) {
            throw new IllegalArgumentException("index must be >= 0");
        }
        Objects.requireNonNull(kind, "kind");
        cells = List.copyOf(Objects.requireNonNull(cells, "cells"));
        dependsOn = Set.copyOf(Objects.requireNonNull(dependsOn, "dependsOn"));
        for (Integer dependency : dependsOn) {
            if (dependency < 0 || dependency >= index) {
                throw new IllegalArgumentException(
                        "dependsOn must reference only strictly smaller step indices");
            }
        }
        materialCost = Map.copyOf(Objects.requireNonNull(materialCost, "materialCost"));
        for (Map.Entry<ItemKey, Integer> entry : materialCost.entrySet()) {
            if (entry.getValue() < 0) {
                throw new IllegalArgumentException("materialCost amounts must be >= 0");
            }
        }
    }
}
