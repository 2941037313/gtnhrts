package com.gtnhrts.rts.autocore.plan.service;

import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import java.util.Objects;

/**
 * P064 facade only. P061/P062/P063 are the single hash authority: inputHash excludes
 * policy/budget, policyHash covers policy plus budget, planHash covers the recomputed plan
 * including diagnostics. No second canonical string/hash implementation exists here.
 */
public final class PlanHashCanonicalizer {
    private PlanHashCanonicalizer() { }

    public static String inputHash(PlanRequest request) {
        return PlanHashes.inputHash(Objects.requireNonNull(request, "request"));
    }

    public static String policyHash(PlanPolicy policy, PlanBudget budget) {
        return PlanHashes.policyHash(Objects.requireNonNull(policy, "policy"), Objects.requireNonNull(budget, "budget"));
    }

    public static String planHash(Plan plan) {
        return PlanHashes.planHash(Objects.requireNonNull(plan, "plan"));
    }

    public static PlanHashes.Diff diff(Plan preview, Plan recomputed) {
        return PlanHashes.diff(Objects.requireNonNull(preview, "preview"), Objects.requireNonNull(recomputed, "recomputed"));
    }
}
