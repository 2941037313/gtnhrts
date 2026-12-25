package com.gtnhrts.rts.archcore.structure;

import java.util.*;

/** Frozen Tinkers variable rules: rectangular 3x3..7x7 cavity, at least two wall layers (total height >=3), required roles. */
public record StructureRuleSet(String ruleSetId, int minInnerSide, int maxInnerSide, int minWallLayers,
        int minTotalHeight, Set<String> controllerBlocks, Set<String> fuelBlocks, Set<String> drainBlocks,
        Set<String> casingBlocks, Set<String> hatchBlocks, boolean mirrorAllowed) {
    public StructureRuleSet {
        if (ruleSetId == null || ruleSetId.isBlank()) throw new IllegalArgumentException("ruleSetId required");
        if (minInnerSide < 1 || maxInnerSide < minInnerSide || minWallLayers < 1 || minTotalHeight < minWallLayers + 1)
            throw new IllegalArgumentException("invalid variable rule bounds");
        controllerBlocks = Set.copyOf(Objects.requireNonNull(controllerBlocks, "controllerBlocks"));
        fuelBlocks = Set.copyOf(Objects.requireNonNull(fuelBlocks, "fuelBlocks"));
        drainBlocks = Set.copyOf(Objects.requireNonNull(drainBlocks, "drainBlocks"));
        casingBlocks = Set.copyOf(Objects.requireNonNull(casingBlocks, "casingBlocks"));
        hatchBlocks = Set.copyOf(Objects.requireNonNull(hatchBlocks, "hatchBlocks"));
    }
}
