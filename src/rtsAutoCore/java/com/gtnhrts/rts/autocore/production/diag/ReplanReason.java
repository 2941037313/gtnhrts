package com.gtnhrts.rts.autocore.production.diag;

import com.gtnhrts.rts.api.plan.PlanDeviation;
import java.util.List;
import java.util.Objects;

/** Read-only replan explanation; never calls PlanService or invents a shortage proof. */
public record ReplanReason(Trigger trigger, int oldGeneration, int newGeneration, String oldPlanId, String newPlanId,
        boolean routeChanged, boolean quantityChanged, List<PlanDeviation> deviations, String shortageProofRef,
        List<String> retainedReceiptIds, int localTopUps, int orderReplans, int materialReplans,
        String nextAction, String code) {
    public enum Trigger { START, STAGE_COMPLETED, STAGE_FAILED, RECOVERY, INVENTORY_CHANGED, STATION_CHANGED,
        PIN_CHANGED, RECIPE_INDEX_CHANGED, PROBABILITY_UNDERPRODUCTION, MATERIAL_GAP }
    public static final int MAX_LOCAL_TOP_UPS = 8, MAX_ORDER_REPLANS = 10, MAX_MATERIAL_REPLANS = 12;
    public ReplanReason {
        Objects.requireNonNull(trigger, "trigger");
        if (oldGeneration < 0 || newGeneration < 0 || localTopUps < 0 || orderReplans < 0 || materialReplans < 0)
            throw new IllegalArgumentException("generation/counters");
        deviations = List.copyOf(Objects.requireNonNull(deviations, "deviations"));
        retainedReceiptIds = List.copyOf(Objects.requireNonNull(retainedReceiptIds, "retainedReceiptIds"));
        oldPlanId = oldPlanId == null ? "" : oldPlanId;
        newPlanId = newPlanId == null ? "" : newPlanId;
        shortageProofRef = shortageProofRef == null ? "" : shortageProofRef;
        nextAction = nextAction == null ? "" : nextAction;
        code = code == null ? "" : code;
    }
    public static boolean localTopUpAllowed(int used) { return used >= 0 && used < MAX_LOCAL_TOP_UPS; }
    public static boolean orderReplanAllowed(int used) { return used >= 0 && used < MAX_ORDER_REPLANS; }
    public static boolean materialReplanAllowed(int used) { return used >= 0 && used < MAX_MATERIAL_REPLANS; }
    public static String nextAction(boolean newPlanReady, boolean budgetExhausted, boolean playerSelectionNeeded) {
        if (budgetExhausted || playerSelectionNeeded) return "WAIT_PLAYER";
        return newPlanReady ? "EXECUTE_NEW_PLAN" : "FAILED";
    }
    public ReplanReason withBudget(int local, int order, int material) {
        return new ReplanReason(trigger, oldGeneration, newGeneration, oldPlanId, newPlanId, routeChanged,
                quantityChanged, deviations, shortageProofRef, retainedReceiptIds, local, order, material, nextAction, code);
    }
    public boolean budgetExhausted(Trigger t) {
        return switch (t) {
            case PROBABILITY_UNDERPRODUCTION -> localTopUps >= MAX_LOCAL_TOP_UPS;
            case MATERIAL_GAP -> materialReplans >= MAX_MATERIAL_REPLANS;
            default -> orderReplans >= MAX_ORDER_REPLANS;
        };
    }
}
