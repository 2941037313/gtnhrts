package com.gtnhrts.rts.autocore.production.dispatch;

import java.util.Objects;

/**
 * Dispatch preferences. allowSubstituteStations=false restricts to preferredStation;
 * BOUND_STATION always restricts to it. Unverified stations need explicit opt-in and still
 * require a pre-execution recheck by the driver. maxParallel is capped at C05/P068's 32.
 */
public record DispatchPolicy(boolean allowSubstituteStations, boolean preferDistance, boolean preferSpeed,
        int maxParallel, boolean protectSharedOutputs, DispatchBudget budgets, boolean allowUnverifiedStations,
        int maxBatchesPerStation) {
    public DispatchPolicy {
        Objects.requireNonNull(budgets, "budgets");
        if (maxParallel < 1 || maxParallel > 32) {
            throw new IllegalArgumentException("maxParallel must be within 1..32");
        }
        if (maxBatchesPerStation < 1) {
            throw new IllegalArgumentException("maxBatchesPerStation must be > 0");
        }
    }

    public DispatchPolicy(boolean allowSubstituteStations, boolean preferDistance, boolean preferSpeed, int maxParallel,
            boolean protectSharedOutputs, DispatchBudget budgets) {
        this(allowSubstituteStations, preferDistance, preferSpeed, maxParallel, protectSharedOutputs, budgets, false,
                Integer.MAX_VALUE);
    }

    public static DispatchPolicy defaults() {
        return new DispatchPolicy(true, true, true, 1, true, DispatchBudget.standard(), false, Integer.MAX_VALUE);
    }
}
