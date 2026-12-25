package com.gtnhrts.rts.autocore.plan.budget;

import com.gtnhrts.rts.api.plan.PlanStatus;

/** Existing C04/P012/P027 codes only; P062 never introduces a new protocol code. */
public final class BudgetCodes {

    public static final String PLAN_INPUT_UNKNOWN = "RTS-PLAN-001";
    public static final String PLAN_UNSUPPORTED = "RTS-PLAN-002";
    public static final String PLAN_RECOMPUTED_CHANGED = "RTS-PLAN-006";
    public static final String PLAN_BUDGET_EXHAUSTED = "RTS-PLAN-016";
    public static final String PLAN_CANCELLED = "RTS-PLAN-017";
    public static final String PLAN_STALE = "RTS-PLAN-018";
    public static final String RUN_BUDGET_EXHAUSTED = "RTS-RUN-002";
    public static final String RUN_STALE_RESULT = "RTS-RUN-005";
    public static final String ASYNC_CANCELLED = "RTS-ASYNC-002";
    public static final String ASYNC_OVERWRITTEN = "RTS-ASYNC-004";

    private BudgetCodes() {
    }

    /** Primary abort diagnostic; READY/NO_SOLUTION/WAITING carry no abort code here. */
    public static String codeForAbort(PlanStatus status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case BUDGET_EXHAUSTED -> PLAN_BUDGET_EXHAUSTED;
            case CANCELLED -> PLAN_CANCELLED;
            case STALE -> PLAN_STALE;
            case UNSUPPORTED -> PLAN_UNSUPPORTED;
            default -> "";
        };
    }
}
