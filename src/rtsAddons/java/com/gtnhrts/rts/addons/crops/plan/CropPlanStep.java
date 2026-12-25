package com.gtnhrts.rts.addons.crops.plan;

/** Flat ordered human/executor-facing step derived from a round. */
public record CropPlanStep(int order, int round, CropPlanAction action, String fieldId, String summary) {
    public CropPlanStep {
        if (order < 1 || round < 1 || action == null || fieldId == null || fieldId.isBlank()
                || summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("invalid plan step");
        }
    }
}
