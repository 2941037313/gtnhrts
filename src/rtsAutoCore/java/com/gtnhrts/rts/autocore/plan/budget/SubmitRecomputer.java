package com.gtnhrts.rts.autocore.plan.budget;

import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanStatus;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Pure submit-time comparison: the caller must supply a freshly recomputed READY/stale plan.
 * This class never reruns the search, mutates a Plan, creates reservations or executes actions.
 * A changed result stays READY with RTS-PLAN-006; any non-READY, non-fresh or stale input is
 * RTS-PLAN-018 and non-executable while preserving underlying diagnostic codes as reasons.
 */
public final class SubmitRecomputer {

    private SubmitRecomputer() {
    }

    public static GenerationVerdict previewCurrent(Plan preview, long liveGeneration, long liveWorldRevision,
            String livePolicyHash) {
        if (preview == null) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "previewMissing");
        }
        if (preview.generation() != liveGeneration) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "generationMismatch");
        }
        if (preview.worldRevision() != liveWorldRevision) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "worldRevisionMismatch");
        }
        if (livePolicyHash == null || !livePolicyHash.equals(preview.policyHash())) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "policyHashMismatch");
        }
        return GenerationVerdict.live();
    }

    public static SubmitVerdict evaluate(Plan preview, Plan recomputed, PlanRequest latest, long liveGeneration,
            long liveWorldRevision, String livePolicyHash) {
        if (preview == null || recomputed == null || latest == null || livePolicyHash == null
                || liveGeneration < 0 || liveWorldRevision < 0) {
            throw new IllegalArgumentException("preview, recomputed, latest and live values are required");
        }
        LinkedHashSet<String> precheck = new LinkedHashSet<>();
        if (recomputed.id().equals(preview.id())) {
            precheck.add("recomputedIdNotNew");
        }
        if (recomputed.previewOf() == null || !recomputed.previewOf().equals(preview.id())) {
            precheck.add("previewOfMismatch");
        }
        if (recomputed.generation() != latest.generation() || recomputed.generation() != liveGeneration) {
            precheck.add("recomputedGenerationMismatch");
        }
        if (recomputed.worldRevision() != latest.worldRevision()
                || recomputed.worldRevision() != liveWorldRevision) {
            precheck.add("recomputedWorldRevisionMismatch");
        }
        if (latest.generation() != liveGeneration) {
            precheck.add("latestGenerationStale");
        }
        if (latest.worldRevision() != liveWorldRevision) {
            precheck.add("latestWorldRevisionStale");
        }
        String localPolicyHash = PlanAttempt.policyHash(latest.policy(), latest.budget());
        boolean latestPolicyLive = livePolicyHash.equals(localPolicyHash)
                || livePolicyHash.equals(recomputed.policyHash());
        if (!latestPolicyLive) {
            precheck.add("latestPolicyStale");
        }
        if (!livePolicyHash.equals(recomputed.policyHash())) {
            precheck.add("recomputedPolicyStale");
        }
        if (!precheck.isEmpty()) {
            return SubmitVerdict.stale(new ArrayList<>(precheck));
        }
        if (recomputed.status() != PlanStatus.READY) {
            LinkedHashSet<String> reasons = new LinkedHashSet<>();
            reasons.add("recomputedStatus:" + recomputed.status().name());
            for (PlanDiagnostic diagnostic : recomputed.diagnostics()) {
                if (diagnostic.code() != null && !diagnostic.code().isEmpty()) {
                    reasons.add(diagnostic.code());
                }
            }
            String mapped = BudgetCodes.codeForAbort(recomputed.status());
            if (!mapped.isEmpty()) {
                reasons.add(mapped);
            }
            return SubmitVerdict.stale(new ArrayList<>(reasons));
        }
        List<String> changes = new ArrayList<>();
        if (!preview.goal().equals(recomputed.goal())) {
            changes.add("goal");
        }
        if (!preview.stages().equals(recomputed.stages())) {
            changes.add("stages");
        }
        if (!preview.edges().equals(recomputed.edges())) {
            changes.add("edges");
        }
        if (!preview.baseResourcesUsed().equals(recomputed.baseResourcesUsed())) {
            changes.add("baseResourcesUsed");
        }
        return changes.isEmpty() ? SubmitVerdict.ready(false, List.of())
                : SubmitVerdict.ready(true, changes);
    }
}
