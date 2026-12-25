package com.gtnhrts.rts.autocore.plan.budget;

import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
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
        if (!isCanonicalHash(livePolicyHash) || !livePolicyHash.equals(preview.policyHash())) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "policyHashMismatch");
        }
        if (!isCanonicalHash(preview.inputHash())) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "inputHashInvalid");
        }
        if (!preview.planHash().equals(PlanHashes.planHash(preview))) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, "planHashMismatch");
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
        String expectedPolicyHash = PlanHashes.policyHash(latest.policy(), latest.budget());
        String expectedInputHash = PlanHashes.inputHash(latest);
        if (!livePolicyHash.equals(expectedPolicyHash)) {
            precheck.add("latestPolicyStale");
        }
        if (!livePolicyHash.equals(recomputed.policyHash()) || !expectedPolicyHash.equals(recomputed.policyHash())) {
            precheck.add("recomputedPolicyStale");
        }
        if (!expectedPolicyHash.equals(preview.policyHash())) {
            precheck.add("previewPolicyHashMismatch");
        }
        if (!expectedInputHash.equals(preview.inputHash())) {
            precheck.add("previewInputHashMismatch");
        }
        if (!expectedInputHash.equals(recomputed.inputHash())) {
            precheck.add("recomputedInputHashMismatch");
        }
        if (!preview.planHash().equals(PlanHashes.planHash(preview))) {
            precheck.add("previewPlanHashMismatch");
        }
        if (!recomputed.planHash().equals(PlanHashes.planHash(recomputed))) {
            precheck.add("recomputedPlanHashMismatch");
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
        PlanHashes.Diff diff = PlanHashes.diff(preview, recomputed);
        return diff.changed() ? SubmitVerdict.ready(true, diff.differences())
                : SubmitVerdict.ready(false, List.of());
    }

    private static boolean isCanonicalHash(String hash) {
        return hash != null && hash.matches("[0-9a-f]{64}");
    }
}
