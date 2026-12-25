package com.gtnhrts.rts.addons.crops.plan;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable read-only plan. READY still contains uncertainty/expected-not-guaranteed rounds. */
public record BreedingPlan(CropGoal goal, CropPlanStatus status, List<BreedingRound> rounds,
        List<CropPlanStep> steps, List<String> missing, Set<CropUncertainty> uncertainties,
        List<CropPlanDiagnostic> diagnostics, CropPlanBudget budget) {
    public BreedingPlan {
        Objects.requireNonNull(goal, "goal");
        Objects.requireNonNull(status, "status");
        rounds = List.copyOf(Objects.requireNonNull(rounds, "rounds"));
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        missing = List.copyOf(Objects.requireNonNull(missing, "missing"));
        uncertainties = Set.copyOf(Objects.requireNonNull(uncertainties, "uncertainties"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        Objects.requireNonNull(budget, "budget");
        if (status == CropPlanStatus.READY && !missing.isEmpty()) {
            throw new IllegalArgumentException("READY plan cannot carry missing requirements");
        }
    }

    public boolean ready() {
        return status == CropPlanStatus.READY;
    }
}
