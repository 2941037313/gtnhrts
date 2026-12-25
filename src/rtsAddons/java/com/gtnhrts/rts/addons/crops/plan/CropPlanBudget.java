package com.gtnhrts.rts.addons.crops.plan;

/** Limits and actual deterministic usage of a completed planning pass. */
public record CropPlanBudget(int maxRounds, int maxNodes, int maxFields, int usedRounds, int usedNodes,
        int usedFields, boolean exhausted) {
    public CropPlanBudget {
        if (maxRounds < 0 || maxNodes < 0 || maxFields < 0 || usedRounds < 0 || usedNodes < 0 || usedFields < 0
                || usedRounds > maxRounds || usedNodes > maxNodes || usedFields > maxFields) {
            throw new IllegalArgumentException("invalid plan budget usage");
        }
    }
}
