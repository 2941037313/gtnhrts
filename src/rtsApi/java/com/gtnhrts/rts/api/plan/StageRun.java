package com.gtnhrts.rts.api.plan;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** C05 execution state for one plan stage. */
public record StageRun(int stageIndex, String planStageId, int planGeneration, StageState state,
        Optional<String> assignedStation, Optional<PlanDeviation> deviation, Optional<MachineRun> machineRun,
        List<Receipt> receipts, int retryCount) {
    public StageRun {
        if (stageIndex < 0 || planGeneration < 0 || retryCount < 0) {
            throw new IllegalArgumentException("stageIndex, planGeneration and retryCount must be >= 0");
        }
        requireText(planStageId, "planStageId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(assignedStation, "assignedStation");
        Objects.requireNonNull(deviation, "deviation");
        Objects.requireNonNull(machineRun, "machineRun");
        receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
