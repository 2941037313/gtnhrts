package com.gtnhrts.rts.architect.hologram;

import java.util.List;
import java.util.Objects;

/** Player-operated guidance payload; it contains no input events, no executable callbacks and no world-write ability. */
public record HologramGuide(HologramMode mode, String planId, String planHash, long worldRevision,
        long observedAtTick, HologramProjection projection, List<HologramPlanMapping.MaterialLine> materials,
        List<String> steps, boolean requiresSecondConfirmation, boolean injectsInput, boolean writesWorld,
        boolean cancelled) {
    public HologramGuide {
        Objects.requireNonNull(mode, "mode");
        planId = planId == null ? "" : planId;
        planHash = planHash == null ? "" : planHash;
        Objects.requireNonNull(projection, "projection");
        materials = List.copyOf(Objects.requireNonNull(materials, "materials"));
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        if (injectsInput || writesWorld) throw new IllegalArgumentException("hologram guidance cannot inject input or write the world");
    }
    public static HologramGuide of(HologramMode mode, HologramPlanMapping mapping, long observedAtTick) {
        Objects.requireNonNull(mapping, "mapping");
        List<String> steps = new java.util.ArrayList<>();
        for (HologramPlanMapping.StepLine step : mapping.steps())
            steps.add("step " + step.stepIndex() + " " + step.kind() + " cells=" + step.cellCount() + " atomic=" + step.atomic());
        if (steps.isEmpty() && !mapping.projection().empty()) steps.add("native build: place planned cells exactly");
        return new HologramGuide(mode, mapping.planId(), mapping.planHash(), mapping.worldRevision(), observedAtTick,
                mapping.projection(), mapping.materials(), List.copyOf(steps), true, false, false, false);
    }
    /** Cancel stops guidance only. It never rolls back the world and claims no rollback. */
    public HologramGuide cancel() {
        return new HologramGuide(mode, planId, planHash, worldRevision, observedAtTick, projection, List.of(), List.of(),
                false, false, false, true);
    }
}
