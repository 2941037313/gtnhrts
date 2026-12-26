package com.gtnhrts.rts.autocore.plan.service;

import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PlanStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Route/quantity signature comparison delegated to P061 value diff. Only a concrete
 * recomputed READY plan can differ from a preview; failed recomputations never produce 006.
 */
public record PlanDiff(boolean changed, boolean routeChanged, boolean quantityChanged, List<String> differences) {
    public PlanDiff {
        differences = List.copyOf(Objects.requireNonNull(differences, "differences"));
        if (changed != (routeChanged || quantityChanged)) throw new IllegalArgumentException("inconsistent diff flags");
        if (!changed && !differences.isEmpty()) throw new IllegalArgumentException("unchanged diff has no differences");
    }

    public static PlanDiff compare(Plan preview, Plan recomputed) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(recomputed, "recomputed");
        if (recomputed.status() != PlanStatus.READY) return new PlanDiff(false, false, false, List.of());
        if (preview.status() != PlanStatus.READY) return new PlanDiff(true, true, false, List.of("previewNotReady"));
        List<String> differences = new ArrayList<>();
        boolean route = false, quantity = false;
        if (!preview.goal().equals(recomputed.goal())) {
            route = true;
            differences.add("goal");
        }
        List<PlanStage> before = preview.stages(), after = recomputed.stages();
        if (before.size() != after.size()) {
            route = true;
            differences.add("stages.count");
        }
        int common = Math.min(before.size(), after.size());
        for (int i = 0; i < common; i++) {
            PlanStage left = before.get(i), right = after.get(i);
            boolean stageRoute = left.index() != right.index()
                    || !left.stageId().equals(right.stageId())
                    || !left.recipeId().equals(right.recipeId())
                    || !left.tools().equals(right.tools())
                    || !left.preferredStation().equals(right.preferredStation())
                    || !left.requiredPorts().equals(right.requiredPorts())
                    || !left.flags().equals(right.flags());
            boolean stageQuantity = left.batches() != right.batches()
                    || !left.consumed().equals(right.consumed())
                    || !left.guaranteedOutputs().equals(right.guaranteedOutputs())
                    || !left.chancedOutputs().equals(right.chancedOutputs())
                    || left.toolUses() != right.toolUses();
            if (stageRoute) {
                route = true;
                differences.add("stages." + i + ".route");
            }
            if (stageQuantity) {
                quantity = true;
                differences.add("stages." + i + ".quantity");
            }
        }
        if (!preview.edges().equals(recomputed.edges())) {
            route = true;
            differences.add("edges");
        }
        if (!preview.baseResourcesUsed().equals(recomputed.baseResourcesUsed())) {
            quantity = true;
            differences.add("baseResourcesUsed");
        }
        boolean changed = route || quantity;
        return new PlanDiff(changed, route, quantity, changed ? List.copyOf(differences) : List.of());
    }

    /** Stable diagnostic argument token for RTS-PLAN-006. */
    public String changedArgument() {
        if (!changed) return "";
        if (differences().contains("previewNotReady")) return "routes";
        if (routeChanged && quantityChanged) return "route|quantity";
        return routeChanged ? "route" : "quantity";
    }
}
