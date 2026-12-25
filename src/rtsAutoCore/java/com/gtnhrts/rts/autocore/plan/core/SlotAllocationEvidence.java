package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Typed per-slot allocation trace. Chosen resources, stock held, plan produced and failed
 * production attempts are all projections of the actual AltAttempt outcomes/amounts.
 */
public record SlotAllocationEvidence(
        int slotOrdinal,
        int ingredientIndex,
        int required,
        int available,
        boolean satisfied,
        boolean quantumBlocked,
        int quantum,
        List<AltAttempt> attempts) {
    public SlotAllocationEvidence {
        if (slotOrdinal < 0 || ingredientIndex < 0 || required < 0 || available < 0 || quantum < 0) {
            throw new IllegalArgumentException("slot evidence counters");
        }
        attempts = List.copyOf(Objects.requireNonNull(attempts, "attempts"));
    }
    public List<AltAttempt> stockHeld() {
        return attempts.stream().filter(a -> a.outcome() == AlternativeOutcome.STOCK_HELD).toList();
    }
    public List<AltAttempt> planProduced() {
        return attempts.stream().filter(a -> a.outcome() == AlternativeOutcome.PLAN_PRODUCED
                || a.outcome() == AlternativeOutcome.PLAN_PRODUCTION_INSUFFICIENT).toList();
    }
    public List<AltAttempt> productionFailures() {
        return attempts.stream().filter(a -> a.outcome() == AlternativeOutcome.PLAN_PRODUCTION_FAILED
                || a.outcome() == AlternativeOutcome.PLAN_PRODUCTION_INSUFFICIENT).toList();
    }
    public List<ResourceKey> chosenResources() {
        ArrayList<ResourceKey> chosen = new ArrayList<>();
        for (AltAttempt attempt : attempts) {
            if (attempt.outcome() == AlternativeOutcome.STOCK_HELD
                    || attempt.outcome() == AlternativeOutcome.PLAN_PRODUCED
                    || attempt.outcome() == AlternativeOutcome.PLAN_PRODUCTION_INSUFFICIENT) {
                if (!chosen.contains(attempt.resource())) chosen.add(attempt.resource());
            }
        }
        return List.copyOf(chosen);
    }
}
